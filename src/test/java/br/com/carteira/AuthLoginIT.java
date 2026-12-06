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
class AuthLoginIT {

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
    void loginIssuesHttpOnlyCookiesAndMeReadsCurrentIdentity() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                UUID.randomUUID(), email, passwords.encode("very-long-password"));
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var client = HttpClient.newBuilder().cookieHandler(cookies).build();
        URI base = URI.create("http://localhost:" + port + "/api/v1/auth/");
        client.send(HttpRequest.newBuilder(base.resolve("csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        String csrf = cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow().getValue();

        var login = client.send(HttpRequest.newBuilder(base.resolve("login"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", csrf)
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"" + email
                        + "\",\"password\":\"very-long-password\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(login.headers().allValues("Set-Cookie"))
                .anySatisfy(cookie -> assertThat(cookie).contains("ACCESS_TOKEN=", "HttpOnly",
                        "SameSite=Lax", "Path=/api/v1"))
                .anySatisfy(cookie -> assertThat(cookie).contains("REFRESH_TOKEN=", "HttpOnly",
                        "SameSite=Lax", "Path=/api/v1/auth"));
        assertThat(login.headers().firstValue("Cache-Control"))
                .hasValueSatisfying(value -> assertThat(value).contains("no-store"));

        var me = client.send(HttpRequest.newBuilder(base.resolve("me")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains(email);

        var anonymous = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(base.resolve("me")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        assertThat(anonymous.body()).contains("UNAUTHENTICATED");

        client.send(HttpRequest.newBuilder(base.resolve("csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        String nextCsrf = cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow().getValue();
        var badLogin = client.send(HttpRequest.newBuilder(base.resolve("login"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", nextCsrf)
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"" + email
                        + "\",\"password\":\"wrong-password\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(badLogin.statusCode()).isEqualTo(401);
        assertThat(badLogin.body()).contains("INVALID_CREDENTIALS");
    }
}
