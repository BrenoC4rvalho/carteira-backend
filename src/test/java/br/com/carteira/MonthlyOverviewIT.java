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
    void monthlyBudgetCommitmentsAreIndependentFromCashResult() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String tx = "wallets/" + wallet + "/transactions";
        String budget = "wallets/" + wallet + "/budget/months/";
        for (String body : new String[] {
                "{\"description\":\"Renda A\",\"type\":\"INCOME\",\"amount\":\"5000.00\",\"plannedDate\":\"2026-12-10\"}",
                "{\"description\":\"Despesa A\",\"type\":\"EXPENSE\",\"amount\":\"6500.00\",\"plannedDate\":\"2026-12-10\",\"goalCode\":\"COMFORT\"}",
                "{\"description\":\"Renda B\",\"type\":\"INCOME\",\"amount\":\"8000.00\",\"plannedDate\":\"2027-01-10\"}",
                "{\"description\":\"Despesa B\",\"type\":\"EXPENSE\",\"amount\":\"6000.00\",\"plannedDate\":\"2027-01-10\",\"goalCode\":\"COMFORT\"}"}) {
            owner.csrf();
            var created = owner.post(tx, body);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        }
        owner.csrf();
        assertThat(owner.put(budget + "2026-12", "{\"mode\":\"CUSTOM\",\"amount\":\"7000.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.put(budget + "2027-01", "{\"mode\":\"CUSTOM\",\"amount\":\"5000.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var negativeCash = json.readTree(owner.get(budget + "2026-12").body());
        assertThat(negativeCash.path("expenses").asText()).isEqualTo("6500.00");
        assertThat(negativeCash.path("committed").asText()).isEqualTo("6500.00");
        assertThat(negativeCash.path("available").asText()).isEqualTo("500.00");
        var details = json.readTree(owner.get("wallets/" + wallet + "/monthly-overview/items?month=2026-12").body()).path("items");
        java.math.BigDecimal detailTotal = java.math.BigDecimal.ZERO;
        for (var item : details) {
            if ("EXPENSE".equals(item.path("type").asText())) {
                detailTotal = detailTotal.add(new java.math.BigDecimal(item.path("confirmedAmount").asText()))
                        .add(new java.math.BigDecimal(item.path("projectedAdditional").asText()));
            }
        }
        assertThat(detailTotal).isEqualByComparingTo(negativeCash.path("expenses").asText());
        assertThat(negativeCash.path("alerts").toString()).contains("BUDGET_EXCEEDS_INCOME").doesNotContain("BUDGET_EXCEEDED");
        var positiveCash = json.readTree(owner.get(budget + "2027-01").body());
        assertThat(positiveCash.path("expenses").asText()).isEqualTo("6000.00");
        assertThat(positiveCash.path("available").asText()).isEqualTo("-1000.00");
        assertThat(positiveCash.path("alerts").toString()).contains("BUDGET_EXCEEDED").doesNotContain("BUDGET_EXCEEDS_INCOME");
    }

    @Test
    void monthlyBudgetCountsNetInvestmentsSeparatelyFromExpenses() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String checking = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Corrente\",\"confirmOpening\":true}").body());
        owner.csrf();
        String invest = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Investimento\",\"accountType\":\"INVESTMENT\",\"confirmOpening\":true}").body());
        owner.csrf();
        String reserve = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Reserva\",\"accountType\":\"EMERGENCY_RESERVE\",\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transfers";
        String firstTransfer = null;
        for (String body : new String[] {
                "{\"sourceAccountId\":\"" + checking + "\",\"destinationAccountId\":\"" + invest + "\",\"amount\":\"300.00\"}",
                "{\"sourceAccountId\":\"" + invest + "\",\"destinationAccountId\":\"" + reserve + "\",\"amount\":\"100.00\"}",
                "{\"sourceAccountId\":\"" + invest + "\",\"destinationAccountId\":\"" + checking + "\",\"amount\":\"80.00\"}"}) {
            owner.csrf();
            var created = owner.post(route, body);
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            if (firstTransfer == null) firstTransfer = id(created.body());
        }
        String budget = "wallets/" + wallet + "/budget/months/2026-12";
        owner.csrf();
        assertThat(owner.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"1000.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        var view = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget).body());
        assertThat(view.path("expenses").asText()).isEqualTo("0.00");
        assertThat(view.path("netContributions").asText()).isEqualTo("220.00");
        assertThat(view.path("committed").asText()).isEqualTo("220.00");
        assertThat(view.path("contributions")).hasSize(2);
        assertThat(view.path("targets").get(5).path("actual").asText()).isEqualTo("220.00");
        owner.csrf();
        var expense = owner.post("wallets/" + wallet + "/transactions", "{\"description\":\"Despesa liberdade\",\"type\":\"EXPENSE\",\"amount\":\"35.00\",\"plannedDate\":\"2026-12-15\",\"goalCode\":\"FINANCIAL_FREEDOM\"}");
        assertThat(expense.statusCode()).as(expense.body()).isEqualTo(201);
        view = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget).body());
        assertThat(view.path("expenses").asText()).isEqualTo("35.00");
        assertThat(view.path("targets").get(5).path("actual").asText()).isEqualTo("220.00");
        assertThat(view.path("targets").get(5).path("expense").asText()).isEqualTo("35.00");
        assertThat(view.path("committed").asText()).isEqualTo("255.00");
        owner.csrf();
        var changed = owner.patch("wallets/" + wallet + "/bank-accounts/" + invest, "{\"accountType\":\"CHECKING\"}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget).body()).path("netContributions").asText()).isEqualTo("220.00");
        owner.csrf();
        var reversed = owner.post(route + "/" + firstTransfer + "/reverse", "{\"effectiveDate\":\"2026-12-15\"}");
        assertThat(reversed.statusCode()).as(reversed.body()).isEqualTo(200);
        view = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget).body());
        assertThat(view.path("netContributions").asText()).isEqualTo("-80.00");
        assertThat(view.path("committed").asText()).isEqualTo("35.00");
    }

    @Test
    void monthlyBudgetIncludesExpenseWithoutGoalAndCashInstallments() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\",\"confirmOpening\":true}").body());
        String transactions = "wallets/" + wallet + "/transactions";
        owner.csrf();
        var income = owner.post(transactions, "{\"description\":\"Renda\",\"type\":\"INCOME\",\"amount\":\"25.00\",\"plannedDate\":\"2026-12-15\",\"initialSettlement\":{\"accountId\":\"" + account + "\",\"amount\":\"25.00\",\"effectiveDate\":\"2026-12-15\"}}");
        assertThat(income.statusCode()).as(income.body()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(transactions + "/" + id(income.body()) + "/reverse", "{\"reversalDate\":\"2026-12-15\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        var installments = owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"INSTALLMENTS\",\"type\":\"EXPENSE\",\"description\":\"Compra\",\"totalAmount\":\"90.00\",\"count\":3,\"firstDate\":\"2026-12-20\",\"goalCode\":\"COMFORT\"}");
        assertThat(installments.statusCode()).as(installments.body()).isEqualTo(201);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var december = json.readTree(owner.get("wallets/" + wallet + "/budget/months/2026-12").body());
        assertThat(december.path("expenses").asText()).isEqualTo("55.00");
        assertThat(december.path("withoutGoal").asText()).isEqualTo("25.00");
        var january = json.readTree(owner.get("wallets/" + wallet + "/budget/months/2027-01").body());
        assertThat(january.path("expenses").asText()).isEqualTo("30.00");
    }

    @Test
    void budgetOutcomeCanDifferFromActualCashFlow() throws Exception {
        Browser owner = login(user());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String[] scenario : new String[][] {{"5000.00", "6500.00", "7000.00", "500.00"}, {"8000.00", "6000.00", "5000.00", "-1000.00"}}) {
            owner.csrf();
            String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
            owner.csrf();
            String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Conta\",\"confirmOpening\":true}").body());
            String route = "wallets/" + wallet + "/transactions";
            owner.csrf();
            var income = owner.post(route, "{\"description\":\"Renda\",\"type\":\"INCOME\",\"amount\":\"" + scenario[0] + "\",\"plannedDate\":\"2026-12-15\",\"initialSettlement\":{\"accountId\":\"" + account + "\",\"amount\":\"" + scenario[0] + "\",\"effectiveDate\":\"2026-12-15\"}}");
            assertThat(income.statusCode()).as(income.body()).isEqualTo(201);
            owner.csrf();
            var expense = owner.post(route, "{\"description\":\"Despesa\",\"type\":\"EXPENSE\",\"amount\":\"" + scenario[1] + "\",\"plannedDate\":\"2026-12-15\",\"goalCode\":\"COMFORT\",\"initialSettlement\":{\"accountId\":\"" + account + "\",\"amount\":\"" + scenario[1] + "\",\"effectiveDate\":\"2026-12-15\"}}");
            assertThat(expense.statusCode()).as(expense.body()).isEqualTo(201);
            owner.csrf();
            String budget = "wallets/" + wallet + "/budget/months/2026-12";
            assertThat(owner.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"" + scenario[2] + "\"}", "\"0\"").statusCode()).isEqualTo(200);
            var cash = json.readTree(owner.get("wallets/" + wallet + "/monthly-overview?month=2026-12").body());
            assertThat(new java.math.BigDecimal(cash.path("cashReceived").asText()).subtract(new java.math.BigDecimal(cash.path("cashPaid").asText())))
                    .isEqualByComparingTo(new java.math.BigDecimal(scenario[0]).subtract(new java.math.BigDecimal(scenario[1])));
            assertThat(json.readTree(owner.get(budget).body()).path("available").asText()).isEqualTo(scenario[3]);
        }
    }

    @Test
    void budgetAlertsNeverBlockNewExpensesAndCancellationRemovesForecast() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String budget = "wallets/" + wallet + "/budget/months/2027-01";
        owner.csrf();
        assertThat(owner.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"0.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        var expense = owner.post("wallets/" + wallet + "/transactions", "{\"description\":\"Conta\",\"type\":\"EXPENSE\",\"amount\":\"10.00\",\"plannedDate\":\"2027-01-10\",\"goalCode\":\"COMFORT\"}");
        assertThat(expense.statusCode()).as(expense.body()).isEqualTo(201);
        owner.csrf();
        String route = "wallets/" + wallet + "/transaction-series";
        var series = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-15\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"goalCode\":\"COMFORT\"}");
        assertThat(series.statusCode()).as(series.body()).isEqualTo(201);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var before = json.readTree(owner.get(budget).body());
        assertThat(before.path("expenses").asText()).isEqualTo("30.00");
        assertThat(before.path("utilization").isNull()).isTrue();
        assertThat(before.path("alerts").toString()).contains("BUDGET_EXCEEDED");
        owner.csrf();
        var cancelled = owner.patch(route + "/" + id(series.body()) + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"CANCEL\"}", "\"0\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);
        var after = json.readTree(owner.get(budget).body());
        assertThat(after.path("expenses").asText()).isEqualTo("10.00");
    }

    @Test
    void monthlyBudgetModesAreIndependentAndZeroIsConfigured() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String budget = "wallets/" + wallet + "/budget/months/";
        owner.csrf();
        assertThat(owner.post("wallets/" + wallet + "/transactions", "{\"description\":\"Salário\",\"type\":\"INCOME\",\"amount\":\"5000.00\",\"plannedDate\":\"2027-01-10\"}").statusCode()).isEqualTo(201);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var fresh = owner.get(budget + "2027-01");
        assertThat(fresh.statusCode()).as(fresh.body()).isEqualTo(200);
        var initial = json.readTree(fresh.body());
        assertThat(initial.path("configured").asBoolean()).isFalse();
        assertThat(initial.path("suggestedAmount").asText()).isEqualTo("5000.00");
        assertThat(initial.path("previousAvailable").asBoolean()).isFalse();
        owner.csrf();
        var missing = owner.put(budget + "2027-01", "{\"mode\":\"PREVIOUS\"}", "\"0\"");
        assertThat(missing.statusCode()).as(missing.body()).isEqualTo(422);
        owner.csrf();
        var first = owner.put(budget + "2027-01", "{\"mode\":\"CUSTOM\",\"amount\":\"7000.01\"}", "\"0\"");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(json.readTree(first.body()).path("plannedAmount").asText()).isEqualTo("7000.01");
        owner.csrf();
        var copied = owner.put(budget + "2027-02", "{\"mode\":\"PREVIOUS\"}", "\"0\"");
        assertThat(copied.statusCode()).as(copied.body()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.put(budget + "2027-01", "{\"mode\":\"CUSTOM\",\"amount\":\"7100.00\"}", "\"1\"").statusCode()).isEqualTo(200);
        assertThat(json.readTree(owner.get(budget + "2027-02").body()).path("plannedAmount").asText()).isEqualTo("7000.01");
        owner.csrf();
        var zero = owner.put(budget + "2027-04", "{\"mode\":\"CUSTOM\",\"amount\":\"0.00\"}", "\"0\"");
        assertThat(zero.statusCode()).as(zero.body()).isEqualTo(200);
        assertThat(json.readTree(zero.body()).path("configured").asBoolean()).isTrue();
        assertThat(json.readTree(zero.body()).path("plannedAmount").asText()).isEqualTo("0.00");
        assertThat(json.readTree(zero.body()).path("utilization").isNull()).isTrue();
        owner.csrf();
        var income = owner.put(budget + "2027-03", "{\"mode\":\"INCOME\"}", "\"0\"");
        assertThat(income.statusCode()).as(income.body()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.post("wallets/" + wallet + "/transactions", "{\"description\":\"Renda\",\"type\":\"INCOME\",\"amount\":\"123.45\",\"plannedDate\":\"2027-03-10\"}").statusCode()).isEqualTo(201);
        assertThat(json.readTree(owner.get(budget + "2027-03").body()).path("plannedAmount").asText()).isEqualTo("123.45");
    }

    @Test
    void monthlyBudgetOwnerPermissionAndConcurrentWrites() throws Exception {
        UUID ownerId = user(), memberId = user();
        Browser owner = login(ownerId), member = login(memberId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        var added = owner.postWithVersion("wallets/" + wallet + "/members", "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(201);
        String budget = "wallets/" + wallet + "/budget/months/2027-01";
        assertThat(member.get(budget).statusCode()).isEqualTo(200);
        member.csrf();
        assertThat(member.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"1.00\"}", "\"0\"").statusCode()).isEqualTo(403);
        owner.csrf();
        var one = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return owner.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"1.00\"}", "\"0\"").statusCode(); }
            catch (Exception error) { throw new RuntimeException(error); }
        });
        var two = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return owner.put(budget, "{\"mode\":\"CUSTOM\",\"amount\":\"2.00\"}", "\"0\"").statusCode(); }
            catch (Exception error) { throw new RuntimeException(error); }
        });
        assertThat(java.util.List.of(one.get(), two.get())).containsExactlyInAnyOrder(200, 409);
    }

    @Test
    void monthlyBudgetSnapshotsPercentagesAndAllocatesEveryCent() throws Exception {
        Browser owner = login(user());
        Browser stranger = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String budget = "wallets/" + wallet + "/budget/months/";
        String distribution = "{\"targets\":[{\"code\":\"FIXED_COSTS\",\"percentage\":\"33.34\"},{\"code\":\"COMFORT\",\"percentage\":\"33.33\"},{\"code\":\"GOALS\",\"percentage\":\"33.33\"},{\"code\":\"PLEASURES\",\"percentage\":\"0\"},{\"code\":\"KNOWLEDGE\",\"percentage\":\"0\"},{\"code\":\"FINANCIAL_FREEDOM\",\"percentage\":\"0\"}]}";
        owner.csrf();
        assertThat(owner.put("wallets/" + wallet + "/budget/targets", distribution, "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        var saved = owner.put(budget + "2027-01", "{\"mode\":\"CUSTOM\",\"amount\":\"1.00\"}", "\"0\"");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        var goals = new com.fasterxml.jackson.databind.ObjectMapper().readTree(saved.body()).path("targets");
        assertThat(goals.get(0).path("budgeted").asText()).isEqualTo("0.34");
        assertThat(goals.get(1).path("budgeted").asText()).isEqualTo("0.33");
        assertThat(goals.get(2).path("budgeted").asText()).isEqualTo("0.33");
        owner.csrf();
        assertThat(owner.put("wallets/" + wallet + "/budget/targets", distribution.replace("33.34", "100.00").replace("33.33", "0.00"), "\"1\"").statusCode()).isEqualTo(200);
        goals = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget + "2027-01").body()).path("targets");
        assertThat(goals.get(0).path("percentage").asText()).isEqualTo("33.34");
        goals = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(budget + "2027-02").body()).path("targets");
        assertThat(goals.get(0).path("percentage").asText()).isEqualTo("100.00");
        assertThat(stranger.get(budget + "2027-01").statusCode()).isEqualTo(404);
        owner.csrf();
        assertThat(owner.put(budget + "2027-01", "{\"mode\":\"CUSTOM\",\"amount\":\"2.00\"}", "\"0\"").statusCode()).isEqualTo(409);
    }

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
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-11").body()).path("expenses").asText()).isEqualTo("120.00");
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
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-02").body()).path("expenses").asText()).isEqualTo("130.00");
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
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-05").body()).path("expenses").asText()).isEqualTo("30.00");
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

        HttpResponse<String> postWithVersion(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json").header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version).header("Idempotency-Key", UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json").header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version).method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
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
