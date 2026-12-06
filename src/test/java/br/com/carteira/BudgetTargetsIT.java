package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
class BudgetTargetsIT {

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
    void defaultsAreIsolatedAndWritesAreValidatedAndVersioned() throws Exception {
        Browser owner = login(createUser());
        Browser other = login(createUser());
        var firstCreated = owner.post("wallets", "{\"name\":\"Primeira\"}");
        var secondCreated = other.post("wallets", "{\"name\":\"Segunda\"}");
        assertThat(firstCreated.statusCode()).as(firstCreated.body()).isEqualTo(201);
        assertThat(secondCreated.statusCode()).as(secondCreated.body()).isEqualTo(201);
        String first = id(firstCreated.body());
        String second = id(secondCreated.body());
        String route = "wallets/" + first + "/budget/targets";
        assertThat(owner.get(route).statusCode()).isEqualTo(200);
        assertThat(owner.get(route).body()).contains("FINANCIAL_FREEDOM", "100.00");
        assertThat(owner.get(route).headers().firstValue("ETag")).hasValue("\"0\"");
        assertThat(other.get(route).statusCode()).isEqualTo(404);

        owner.csrf();
        var invalid = owner.put(route, distribution("99.99", "0.00"), "\"0\"");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(owner.get(route).body()).contains("100.00");

        owner.csrf();
        var changed = owner.put(route, distribution("80.00", "20.00"), "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.headers().firstValue("ETag")).hasValue("\"1\"");
        assertThat(changed.body()).contains("20.00", "80.00");
        owner.csrf();
        assertThat(owner.put(route, distribution("70.00", "30.00"), "\"0\"")
                .statusCode()).isEqualTo(409);
        assertThat(other.get("wallets/" + second + "/budget/targets").body())
                .contains("100.00");

        owner.csrf();
        assertThat(owner.put(route, distribution("100.01", "0.00"), "\"1\"")
                .statusCode()).isEqualTo(400);
        owner.csrf();
        assertThat(owner.put(route, distribution("100.00", "0.00")
                .replace("\"GOALS\"", "\"COMFORT\""), "\"1\"")
                .statusCode()).isEqualTo(400);

        owner.csrf();
        var firstWrite = CompletableFuture.supplyAsync(() -> {
            try {
                return owner.put(route, distribution("60.00", "40.00"), "\"1\"")
                        .statusCode();
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        });
        var secondWrite = CompletableFuture.supplyAsync(() -> {
            try {
                return owner.put(route, distribution("50.00", "50.00"), "\"1\"")
                        .statusCode();
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        });
        assertThat(firstWrite.join() + secondWrite.join()).isEqualTo(609);
        assertThat(owner.get(route).headers().firstValue("ETag")).hasValue("\"2\"");
    }

    private static String distribution(String freedom, String comfort) {
        return "{\"targets\":[{\"code\":\"FIXED_COSTS\",\"percentage\":\"0.00\"},"
                + "{\"code\":\"COMFORT\",\"percentage\":\"" + comfort + "\"},"
                + "{\"code\":\"GOALS\",\"percentage\":\"0.00\"},"
                + "{\"code\":\"PLEASURES\",\"percentage\":\"0.00\"},"
                + "{\"code\":\"KNOWLEDGE\",\"percentage\":\"0.00\"},"
                + "{\"code\":\"FINANCIAL_FREEDOM\",\"percentage\":\"" + freedom + "\"}]}";
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                id, id + "@example.test", passwords.encode("very-long-password"));
        return id;
    }

    private Browser login(UUID id) throws Exception {
        Browser browser = new Browser(port);
        browser.csrf();
        assertThat(browser.post("auth/login", "{\"email\":\"" + id
                + "@example.test\",\"password\":\"very-long-password\"}").statusCode())
                .isEqualTo(200);
        browser.csrf();
        return browser;
    }

    private static String id(String json) {
        return json.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
    }

    private static class Browser {
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();
        private final URI base;
        private String csrf;

        Browser(int port) {
            base = URI.create("http://localhost:" + port + "/api/v1/");
        }

        void csrf() throws Exception {
            assertThat(get("auth/csrf").statusCode()).isEqualTo(204);
            csrf = cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().orElseThrow().getValue();
        }

        HttpResponse<String> get(String path) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String json) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> put(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
