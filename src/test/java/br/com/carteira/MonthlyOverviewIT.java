package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.annotation.Import;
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
@Import(ControlledClock.Config.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MonthlyOverviewIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @LocalServerPort
    int port;

    @Autowired
    ControlledClock clock;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwords;

    @Test
    void monthlyCashPlanSeparatesFullExpenseFromOpenBalance() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transactions";
        owner.csrf();
        assertThat(owner.post(route, "{\"description\":\"Salário\",\"type\":\"INCOME\","
                + "\"amount\":\"500.00\",\"plannedDate\":\"2027-11-01\"}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route, "{\"description\":\"Aluguel\",\"type\":\"EXPENSE\","
                + "\"amount\":\"120.00\",\"plannedDate\":\"2027-11-15\","
                + "\"goalCode\":\"FIXED_COSTS\",\"initialSettlement\":{"
                + "\"accountId\":\"" + account + "\",\"amount\":\"50.00\","
                + "\"effectiveDate\":\""
                + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}}")
                .statusCode()).isEqualTo(201);
        var overview = owner.get("wallets/" + wallet + "/monthly-overview?month=2027-11");
        assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
        assertThat(overview.body()).contains("\"plannedIncome\":\"500.00\"",
                "\"plannedCashExpense\":\"120.00\"",
                "\"openCashExpense\":\"70.00\"");
    }

    @Test
    void invoiceDueMonthSeparatesConfirmedOpenAndProjectedAmounts() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases",
                "{\"description\":\"Livro\",\"amount\":\"100.00\","
                        + "\"purchaseDate\":\"2027-02-03\","
                        + "\"goalCode\":\"KNOWLEDGE\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":2,\"goalCode\":\"COMFORT\"}").statusCode())
                .isEqualTo(201);
        var overview = owner.get("wallets/" + wallet + "/monthly-overview?month=2027-02");
        assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
        assertThat(overview.body()).contains("\"plannedInvoicesConfirmed\":\"100.00\"",
                "\"plannedInvoicesProjected\":\"30.00\"",
                "\"openInvoices\":\"60.00\"",
                "\"plannedExpenseConfirmed\":\"100.00\"",
                "\"plannedExpenseWithProjections\":\"130.00\"");
    }

    @Test
    void bankReconciliationSeparatesCashTransfersOpeningAndFutureAsOfDate()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")));
        String month = YearMonth.from(today).toString();
        owner.csrf();
        String first = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"A\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        String second = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"B\",\"openingBalance\":\"0.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        assertThat(owner.post("wallets/" + wallet + "/transfers",
                "{\"sourceAccountId\":\"" + first + "\","
                        + "\"destinationAccountId\":\"" + second + "\","
                        + "\"amount\":\"100.00\",\"effectiveDate\":\"" + today + "\"}")
                .statusCode()).isEqualTo(201);
        String route = "wallets/" + wallet + "/transactions";
        owner.csrf();
        assertThat(owner.post(route, "{\"description\":\"Salário\",\"type\":\"INCOME\","
                + "\"amount\":\"100.00\",\"plannedDate\":\"" + today + "\","
                + "\"initialSettlement\":{\"accountId\":\"" + first + "\","
                + "\"amount\":\"100.00\",\"effectiveDate\":\"" + today + "\"}}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route, "{\"description\":\"Conta\",\"type\":\"EXPENSE\","
                + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\","
                + "\"goalCode\":\"FIXED_COSTS\",\"initialSettlement\":{"
                + "\"accountId\":\"" + first + "\",\"amount\":\"30.00\","
                + "\"effectiveDate\":\"" + today + "\"}}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String cardRoute = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var purchase = owner.post(cardRoute + "/purchases",
                "{\"description\":\"Livro\",\"amount\":\"100.00\","
                        + "\"purchaseDate\":\"" + today + "\","
                        + "\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        String closingMonth = Pattern.compile("\"closingMonth\":\"([^\"]+)\"")
                .matcher(purchase.body()).results().findFirst().orElseThrow().group(1);
        owner.csrf();
        assertThat(owner.post(cardRoute + "/invoices/" + closingMonth + "/payments",
                "{\"accountId\":\"" + first + "\",\"amount\":\"20.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").statusCode())
                .isEqualTo(201);
        var overview = owner.get("wallets/" + wallet + "/monthly-overview?month=" + month);
        assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
        assertThat(overview.body()).contains("\"cashReceived\":\"100.00\"",
                "\"cashPaid\":\"50.00\"", "\"transfersIn\":\"100.00\"",
                "\"transfersOut\":\"100.00\"", "\"openingFlows\":\"500.00\"",
                "\"balanceTotal\":\"550.00\"", "\"asOfDate\":\"" + today + "\"",
                first, second);
        var future = owner.get("wallets/" + wallet + "/monthly-overview?month="
                + YearMonth.from(today).plusMonths(1));
        assertThat(future.body()).contains("\"asOfDate\":\"" + today + "\"",
                "\"balanceTotal\":\"550.00\"");
    }

    @Test
    void monthlyGoalsAllocateCentsAndAllowOverspendingWithForecastSeparate()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        var targets = owner.put("wallets/" + wallet + "/budget/targets",
                "{\"targets\":[{\"code\":\"FIXED_COSTS\",\"percentage\":\"16.67\"},"
                        + "{\"code\":\"COMFORT\",\"percentage\":\"16.67\"},"
                        + "{\"code\":\"GOALS\",\"percentage\":\"16.67\"},"
                        + "{\"code\":\"PLEASURES\",\"percentage\":\"16.67\"},"
                        + "{\"code\":\"KNOWLEDGE\",\"percentage\":\"16.67\"},"
                        + "{\"code\":\"FINANCIAL_FREEDOM\","
                        + "\"percentage\":\"16.65\"}]}", "\"0\"");
        assertThat(targets.statusCode()).as(targets.body()).isEqualTo(200);
        String transactions = "wallets/" + wallet + "/transactions";
        owner.csrf();
        assertThat(owner.post(transactions, "{\"description\":\"Centavos\","
                + "\"type\":\"INCOME\",\"amount\":\"0.03\","
                + "\"plannedDate\":\"2027-02-01\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(transactions, "{\"description\":\"Fixo\","
                + "\"type\":\"EXPENSE\",\"amount\":\"0.02\","
                + "\"plannedDate\":\"2027-02-01\","
                + "\"goalCode\":\"FIXED_COSTS\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases", "{\"description\":\"Café\","
                + "\"amount\":\"0.02\",\"purchaseDate\":\"2027-02-02\","
                + "\"goalCode\":\"COMFORT\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Meta\","
                        + "\"amount\":\"0.01\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":1,\"goalCode\":\"GOALS\"}").statusCode())
                .isEqualTo(201);
        var overview = owner.get("wallets/" + wallet + "/monthly-overview?month=2027-02");
        assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
        assertThat(overview.body()).contains("\"targetVersion\":1",
                "\"code\":\"FIXED_COSTS\",\"percentage\":\"16.67\","
                        + "\"budgeted\":\"0.01\",\"confirmedSpending\":\"0.02\","
                        + "\"projectedAdditional\":\"0.00\",\"difference\":\"-0.01\"",
                "\"code\":\"COMFORT\",\"percentage\":\"16.67\","
                        + "\"budgeted\":\"0.01\",\"confirmedSpending\":\"0.02\"",
                "\"code\":\"GOALS\",\"percentage\":\"16.67\","
                        + "\"budgeted\":\"0.01\",\"confirmedSpending\":\"0.00\","
                        + "\"projectedAdditional\":\"0.01\",\"difference\":\"0.00\"");
    }

    @Test
    void monthlyItemsPageCashAndOneAggregatedInvoiceLine() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String transactions = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String income = id(owner.post(transactions, "{\"description\":\"Salário\","
                + "\"type\":\"INCOME\",\"amount\":\"500.00\","
                + "\"plannedDate\":\"2027-02-01\"}").body());
        owner.csrf();
        String expense = id(owner.post(transactions, "{\"description\":\"Fixo\","
                + "\"type\":\"EXPENSE\",\"amount\":\"20.00\","
                + "\"plannedDate\":\"2027-02-02\","
                + "\"goalCode\":\"FIXED_COSTS\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases", "{\"description\":\"Livro\","
                + "\"amount\":\"40.00\",\"purchaseDate\":\"2027-02-03\","
                + "\"goalCode\":\"KNOWLEDGE\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"10.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":1,\"goalCode\":\"COMFORT\"}").statusCode())
                .isEqualTo(201);
        String itemsRoute = "wallets/" + wallet
                + "/monthly-overview/items?month=2027-02&size=2&page=";
        var first = owner.get(itemsRoute + "0");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).contains("\"total\":3", income, expense,
                "\"page\":0", "\"size\":2");
        assertThat(first.body()).doesNotContain("CARD_INVOICE");
        var second = owner.get(itemsRoute + "1");
        assertThat(second.statusCode()).as(second.body()).isEqualTo(200);
        assertThat(second.body()).contains("\"total\":3", "\"kind\":\"CARD_INVOICE\"",
                "\"confirmedAmount\":\"40.00\"",
                "\"projectedAdditional\":\"10.00\"",
                "/cards/" + card + "/invoices/2027-02");
        assertThat(Pattern.compile("\"kind\":\"CARD_INVOICE\"")
                .matcher(second.body()).results().count()).isEqualTo(1);
    }

    @Test
    void recurringCashForecastsAppearOnceInMonthlyPlanAndItems() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        assertThat(owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Mensal\","
                + "\"amount\":\"300.00\",\"firstDate\":\"2027-04-10\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1}"
                ).statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Assinatura\","
                + "\"amount\":\"30.00\",\"firstDate\":\"2027-04-15\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\"}"
                ).statusCode()).isEqualTo(201);
        String overview = owner.get("wallets/" + wallet
                + "/monthly-overview?month=2027-05").body();
        assertThat(overview).contains("\"plannedIncome\":\"300.00\"",
                "\"plannedCashExpense\":\"30.00\"",
                "\"openCashExpense\":\"30.00\"",
                "\"code\":\"COMFORT\",\"percentage\":\"0\","
                        + "\"budgeted\":\"0.00\",\"confirmedSpending\":\"30.00\"");
        String items = owner.get("wallets/" + wallet
                + "/monthly-overview/items?month=2027-05").body();
        assertThat(items).contains("\"total\":2", "Mensal", "Assinatura");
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
        return Pattern.compile("\"id\":\"([^\"]+)\"").matcher(json).results()
                .findFirst().orElseThrow().group(1);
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

        HttpResponse<String> put(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
