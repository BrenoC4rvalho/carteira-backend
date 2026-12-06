package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthRefreshIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwords;

    @Test
    void refreshRotatesAndReuseRevokesFamily() throws Exception {
        String email = createUser();
        var browser = browser();
        URI base = base();
        String csrf = csrf(browser, base);
        var login = login(browser, base, csrf, email, "very-long-password");
        assertThat(login.statusCode()).isEqualTo(200);
        String originalRefresh = cookie(login, "REFRESH_TOKEN");
        csrf = csrf(browser, base);

        var renewed = postWithRefresh(base.resolve("refresh"), originalRefresh, csrf);
        assertThat(renewed.statusCode()).isEqualTo(200);
        String rotatedRefresh = cookie(renewed, "REFRESH_TOKEN");
        assertThat(rotatedRefresh).isNotEqualTo(originalRefresh);

        var reuse = postWithRefresh(base.resolve("refresh"), originalRefresh, csrf);
        assertThat(reuse.statusCode()).isEqualTo(401);
        assertThat(reuse.body()).contains("REFRESH_REUSED");
        var afterRevocation = postWithRefresh(base.resolve("refresh"), rotatedRefresh, csrf);
        assertThat(afterRevocation.statusCode()).isEqualTo(401);
    }

    @Test
    void logoutRevokesSessionEvenWhenAccessCookieIsMissing() throws Exception {
        String email = createUser();
        var browser = browser();
        URI base = base();
        var login = login(browser, base, csrf(browser, base), email, "very-long-password");
        assertThat(login.statusCode()).isEqualTo(200);
        String refresh = cookie(login, "REFRESH_TOKEN");
        String csrf = csrf(browser, base);

        var logout = postWithRefresh(base.resolve("logout"), refresh, csrf);
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(logout.body()).isEmpty();
        var me = browser.send(HttpRequest.newBuilder(base.resolve("me")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).isEqualTo(401);
    }

    @Test
    void repeatedWrongPasswordIsRateLimitedByAccountAndOrigin() throws Exception {
        String email = createUser();
        var browser = browser();
        URI base = base();
        String csrf = csrf(browser, base);
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(login(browser, base, csrf, email, "wrong-password").statusCode())
                    .isEqualTo(401);
        }
        var limited = login(browser, base, csrf, email, "wrong-password");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.body()).contains("LOGIN_RATE_LIMITED");
    }

    private String createUser() {
        String email = UUID.randomUUID() + "@example.test";
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                UUID.randomUUID(), email, passwords.encode("very-long-password"));
        return email;
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private URI base() {
        return URI.create("http://localhost:" + port + "/api/v1/auth/");
    }

    private static String csrf(HttpClient browser, URI base) throws Exception {
        var response = browser.send(HttpRequest.newBuilder(base.resolve("csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(204);
        var manager = (CookieManager) browser.cookieHandler().orElseThrow();
        return manager.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow().getValue();
    }

    private static HttpResponse<String> login(HttpClient browser, URI base, String csrf,
            String email, String password) throws Exception {
        return browser.send(HttpRequest.newBuilder(base.resolve("login"))
                        .header("Content-Type", "application/json")
                        .header("X-XSRF-TOKEN", csrf)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"" + email
                                + "\",\"password\":\"" + password + "\"}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postWithRefresh(URI uri, String refresh, String csrf)
            throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri)
                        .header("Cookie", "REFRESH_TOKEN=" + refresh + "; XSRF-TOKEN=" + csrf)
                        .header("X-XSRF-TOKEN", csrf)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String cookie(HttpResponse<?> response, String name) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .findFirst().orElseThrow().split(";", 2)[0].substring(name.length() + 1);
    }
}
