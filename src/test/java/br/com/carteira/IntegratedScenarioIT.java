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
@Import(IntegratedScenarioIT.FixedClock.class)
class IntegratedScenarioIT {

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
    void novemberAndDecemberFlowPreservesWalletIsolationCashAndCardMath()
            throws Exception {
        Browser owner = login(user());
        UUID memberId = user();
        Browser member = login(memberId);
        String walletA = id(owner.post("wallets", "{\"name\":\"A\"}").body());
        owner.csrf();
        String walletB = id(owner.post("wallets", "{\"name\":\"B\"}").body());
        owner.csrf();
        assertThat(owner.postVersion("wallets/" + walletA + "/members",
                "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        assertThat(member.get("wallets/" + walletB).statusCode()).isEqualTo(404);

        owner.csrf();
        String category = id(owner.post("wallets/" + walletA + "/categories",
                "{\"name\":\"Mercado\"}").body());
        owner.csrf();
        String token = field(owner.post("wallets/" + walletA + "/category-exports",
                "{\"categoryIds\":[\"" + category + "\"]}").body(), "token");
        member.csrf();
        assertThat(member.post("wallets/" + walletA + "/category-imports",
                "{\"token\":\"" + token + "\"}").statusCode()).isEqualTo(403);
        owner.csrf();
        assertThat(owner.post("wallets/" + walletB + "/category-imports",
                "{\"token\":\"" + token + "\"}").statusCode()).isEqualTo(200);
        assertThat(owner.get("wallets/" + walletB + "/categories").body())
                .contains("Mercado").doesNotContain(category);

        owner.csrf();
        String account1 = id(owner.post("wallets/" + walletA + "/bank-accounts",
                "{\"name\":\"Conta 1\",\"openingBalance\":\"1000.00\","
                        + "\"openingDate\":\"2026-11-01\",\"confirmOpening\":true}")
                .body());
        owner.csrf();
        String account2 = id(owner.post("wallets/" + walletA + "/bank-accounts",
                "{\"name\":\"Conta 2\",\"openingBalance\":\"0.00\","
                        + "\"openingDate\":\"2026-11-01\",\"confirmOpening\":true}")
                .body());
        owner.csrf();
        assertThat(owner.post("wallets/" + walletA + "/transfers",
                "{\"sourceAccountId\":\"" + account1 + "\","
                        + "\"destinationAccountId\":\"" + account2 + "\","
                        + "\"amount\":\"200.00\",\"effectiveDate\":\"2026-11-05\"}")
                .statusCode()).isEqualTo(201);

        String transactions = "wallets/" + walletA + "/transactions";
        owner.csrf();
        assertThat(owner.post(transactions, "{\"description\":\"Salário\","
                + "\"type\":\"INCOME\",\"amount\":\"500.00\","
                + "\"plannedDate\":\"2026-11-10\"}").statusCode()).isEqualTo(201);
        String incomeBatch = "{\"type\":\"INCOME\",\"month\":\"2026-11\","
                + "\"accountId\":\"" + account1 + "\","
                + "\"effectiveDate\":\"2026-11-10\"}";
        String batchKey = UUID.randomUUID().toString();
        owner.csrf();
        var settled = owner.postKey(transactions + "/batch-settlements",
                incomeBatch, batchKey);
        assertThat(settled.statusCode()).as(settled.body()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.postKey(transactions + "/batch-settlements", incomeBatch,
                batchKey).body()).isEqualTo(settled.body());
        owner.csrf();
        String expense = id(owner.post(transactions, "{\"description\":\"Aluguel\","
                + "\"type\":\"EXPENSE\",\"amount\":\"120.00\","
                + "\"plannedDate\":\"2026-11-15\","
                + "\"goalCode\":\"FIXED_COSTS\"}").body());
        owner.csrf();
        assertThat(owner.post(transactions + "/" + expense + "/settlements",
                "{\"accountId\":\"" + account1 + "\",\"amount\":\"50.00\","
                        + "\"effectiveDate\":\"2026-11-15\"}").statusCode())
                .isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(transactions + "/" + expense + "/settlements",
                "{\"accountId\":\"" + account1 + "\",\"amount\":\"70.00\","
                        + "\"effectiveDate\":\"2026-12-05\"}").statusCode())
                .isEqualTo(201);

        owner.csrf();
        String card = id(owner.post("wallets/" + walletA + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String cardRoute = "wallets/" + walletA + "/cards/" + card;
        owner.csrf();
        String firstPart = id(owner.post(cardRoute + "/purchases",
                "{\"description\":\"Compra\",\"amount\":\"100.00\","
                        + "\"purchaseDate\":\"2026-11-02\","
                        + "\"goalCode\":\"COMFORT\",\"installments\":3}").body());
        owner.csrf();
        assertThat(owner.post(cardRoute + "/purchases/" + firstPart + "/move-invoice",
                "{\"targetClosingMonth\":\"2026-12\","
                        + "\"reason\":\"Operadora cobrou depois\",\"version\":0}")
                .statusCode()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.post(cardRoute + "/invoices/2026-12/payments",
                "{\"accountId\":\"" + account1 + "\",\"amount\":\"20.00\","
                        + "\"effectiveDate\":\"2026-12-05\"}").statusCode())
                .isEqualTo(201);

        String nov = owner.get("wallets/" + walletA
                + "/monthly-overview?month=2026-11").body();
        assertThat(nov).contains("\"plannedCashExpense\":\"120.00\"",
                "\"plannedInvoicesConfirmed\":\"0.00\"",
                "\"cashReceived\":\"500.00\"", "\"cashPaid\":\"50.00\"",
                "\"balanceTotal\":\"1450.00\"");
        String dec = owner.get("wallets/" + walletA
                + "/monthly-overview?month=2026-12").body();
        assertThat(dec).contains("\"plannedInvoicesConfirmed\":\"66.67\"",
                "\"openInvoices\":\"46.67\"", "\"cashPaid\":\"90.00\"",
                "\"balanceTotal\":\"1360.00\"");
        assertThat(owner.get(cardRoute).body()).contains("\"usedLimit\":\"80.00\"");

        String seriesRoute = "wallets/" + walletA + "/transaction-series";
        owner.csrf();
        String series = id(owner.post(seriesRoute,
                "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\","
                        + "\"description\":\"Plano\",\"amount\":\"20.00\","
                        + "\"firstDate\":\"2026-01-10\",\"intervalUnit\":\"MONTH\","
                        + "\"intervalCount\":1,\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        assertThat(owner.patch(seriesRoute + "/" + series + "/price-change",
                "{\"newAmount\":\"100.00\",\"fromOccurrenceIndex\":13}",
                "\"0\"").statusCode()).isEqualTo(200);
        String alerts = owner.get("wallets/" + walletA + "/alerts").body();
        assertThat(alerts).contains("2027-01-10", "\"difference\":\"80.00\"");
        assertThat(owner.get("wallets/" + walletA + "/alerts").body())
                .isEqualTo(alerts);
        assertThat(jdbc.queryForObject("select count(*) from series_alert "
                + "where wallet_id = ? and series_id = ?", Integer.class,
                UUID.fromString(walletA), UUID.fromString(series))).isEqualTo(1);

        owner.csrf();
        String pendingA = id(owner.post(transactions,
                "{\"description\":\"Pendente\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"2026-12-10\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        String foreignB = id(owner.post("wallets/" + walletB + "/transactions",
                "{\"description\":\"Alheia\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"2026-12-10\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        var invalidBatch = owner.post(transactions + "/batch-settlements",
                "{\"type\":\"EXPENSE\",\"ids\":[\"" + pendingA + "\",\""
                        + foreignB + "\"],\"accountId\":\"" + account1 + "\","
                        + "\"effectiveDate\":\"2026-12-15\"}");
        assertThat(invalidBatch.statusCode()).isEqualTo(422);
        assertThat(owner.get(transactions + "/" + pendingA).body())
                .contains("\"status\":\"PENDING\"");
        assertThat(owner.get("wallets/" + walletA + "/bank-accounts").body())
                .contains("1360.00");
        assertThat(owner.get("wallets/" + walletB + "/transactions/" + foreignB)
                .body()).contains("\"status\":\"PENDING\"");
    }

    private UUID user() {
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
        return field(json, "id");
    }

    private static String field(String json, String name) {
        return Pattern.compile("\"" + name + "\":\"([^\"]+)\"").matcher(json)
                .results().findFirst().orElseThrow().group(1);
    }

    @TestConfiguration
    static class FixedClock {

        @Bean
        @Primary
        Clock integratedClock() {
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
            return postKey(path, json, UUID.randomUUID().toString());
        }

        HttpResponse<String> postKey(String path, String json, String key) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> postVersion(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
