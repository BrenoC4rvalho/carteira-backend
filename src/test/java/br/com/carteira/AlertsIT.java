package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AlertsIT.FixedClock.class)
class AlertsIT {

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
    void decemberClockGeneratesOneActiveJanuaryIncreaseAlert() throws Exception {
        UUID user = UUID.randomUUID();
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                user, user + "@example.test", passwords.encode("very-long-password"));
        Browser browser = new Browser(port);
        browser.csrf();
        assertThat(browser.post("auth/login", "{\"email\":\"" + user
                + "@example.test\",\"password\":\"very-long-password\"}").statusCode())
                .isEqualTo(200);
        browser.csrf();
        String wallet = id(browser.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        browser.csrf();
        String series = id(browser.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2026-01-10\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\"}").body());
        browser.csrf();
        var changed = browser.patch(route + "/" + series + "/price-change",
                "{\"newAmount\":\"100.00\",\"fromOccurrenceIndex\":13}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        var alerts = browser.get("wallets/" + wallet + "/alerts");
        assertThat(alerts.statusCode()).as(alerts.body()).isEqualTo(200);
        assertThat(alerts.body()).contains("2027-01-10", "\"previousAmount\":\"20.00\"",
                "\"newAmount\":\"100.00\"", "\"difference\":\"80.00\"");
        assertThat(jdbc.queryForObject("select count(*) from series_alert where wallet_id = ? "
                + "and series_id = ?", Integer.class, UUID.fromString(wallet),
                UUID.fromString(series))).isEqualTo(1);
        browser.csrf();
        var replacement = browser.patch(route + "/" + series + "/price-change",
                "{\"newAmount\":\"110.00\",\"fromOccurrenceIndex\":13}", "\"1\"");
        assertThat(replacement.statusCode()).as(replacement.body()).isEqualTo(200);
        assertThat(browser.get("wallets/" + wallet + "/alerts").body())
                .contains("\"difference\":\"10.00\"")
                .doesNotContain("\"difference\":\"80.00\"");
        browser.csrf();
        var cancelled = browser.patch(route + "/" + series + "/occurrences/13",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}",
                "\"2\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);
        assertThat(browser.get("wallets/" + wallet + "/alerts").body()).isEqualTo("[]");
        assertThat(jdbc.queryForObject("select count(*) from series_alert "
                + "where wallet_id = ? and series_id = ? and withdrawn_at is not null",
                Integer.class, UUID.fromString(wallet), UUID.fromString(series)))
                .isEqualTo(2);
    }

    private static String id(String json) {
        return Pattern.compile("\"id\":\"([^\"]+)\"").matcher(json).results()
                .findFirst().orElseThrow().group(1);
    }

    @TestConfiguration
    static class FixedClock {

        @Bean
        @Primary
        Clock alertTestClock() {
            return Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);
        }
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
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
