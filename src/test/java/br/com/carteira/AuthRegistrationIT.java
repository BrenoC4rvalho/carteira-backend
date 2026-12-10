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
class AuthRegistrationIT {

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
    void registrationRequiresCsrfAndStoresBcryptHash() throws Exception {
        var cookieManager = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var client = HttpClient.newBuilder().cookieHandler(cookieManager).build();
        URI base = URI.create("http://localhost:" + port + "/api/v1/auth/");
        var csrf = client.send(HttpRequest.newBuilder(base.resolve("csrf")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(csrf.statusCode()).isEqualTo(204);
        assertThat(csrf.body()).isEmpty();
        assertThat(csrf.headers().firstValue("Cache-Control")).hasValueSatisfying(
                value -> assertThat(value).contains("no-store"));
        String token = cookieManager.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .findFirst().orElseThrow().getValue();

        String email = UUID.randomUUID() + "@example.test";
        String json = "{\"name\":\" Ada Lovelace \",\"email\":\"  " + email.toUpperCase()
                + "  \",\"password\":\"very-long-password\"}";
        var withoutCsrf = client.send(HttpRequest.newBuilder(base.resolve("register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(withoutCsrf.statusCode()).isEqualTo(403);
        assertThat(withoutCsrf.body()).contains("CSRF_INVALID");

        var registered = client.send(HttpRequest.newBuilder(base.resolve("register"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(registered.statusCode()).isEqualTo(201);
        assertThat(registered.body()).contains(email).contains("Ada Lovelace");
        assertThat(jdbc.queryForObject("select name from app_user where email = ?", String.class, email))
                .isEqualTo("Ada Lovelace");
        String hash = jdbc.queryForObject("select password_hash from app_user where email = ?",
                String.class, email);
        assertThat(hash).startsWith("{bcrypt}");
        assertThat(passwords.matches("very-long-password", hash)).isTrue();

        var duplicate = client.send(HttpRequest.newBuilder(base.resolve("register"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("EMAIL_ALREADY_REGISTERED");

        var shortPassword = client.send(HttpRequest.newBuilder(base.resolve("register"))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"New User\",\"email\":\"new@example.test\","
                        + "\"password\":\"short\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(shortPassword.statusCode()).isEqualTo(400);
        assertThat(shortPassword.body()).contains("INVALID_PASSWORD");
    }
}
