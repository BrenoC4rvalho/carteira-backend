package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.concurrent.CompletableFuture;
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
class TransactionsIT {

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

    @Autowired
    br.com.carteira.schedule.SeriesMaterializer materializer;

    @Test
    void cashTransactionUsesOnlyParentCategory() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Mercado\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String route = "wallets/" + wallet + "/transactions";
        String key = UUID.randomUUID().toString();
        String createBody = "{\"description\":\"Mercado\",\"type\":\"EXPENSE\","
                + "\"amount\":\"20.00\",\"plannedDate\":\"" + today + "\",\"goalCode\":\"COMFORT\","
                + "\"categoryId\":\"" + category + "\"}";
        owner.csrf();
        var created = owner.post(route, createBody, key);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains(category).doesNotContain("subcategoryId");
        var read = owner.get(route + "/" + id(created.body()));
        assertThat(read.body()).contains(category).doesNotContain("subcategoryId");
        jdbc.update("update idempotency_record set response_body = (response_body::jsonb || "
                        + "'{\"subcategoryId\":null}'::jsonb)::text where wallet_id = ? and idempotency_key = ?",
                UUID.fromString(wallet), key);
        owner.csrf();
        var replay = owner.post(route, createBody, key);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).contains(category).doesNotContain("subcategoryId");
        owner.csrf();
        assertThat(owner.patch(route + "/" + id(created.body()),
                "{\"subcategoryId\":\"" + UUID.randomUUID() + "\"}", "\"0\"").statusCode()).isEqualTo(400);
    }

    @Test
    void expenseRequiresGoalAndCategoryMustBelongToWallet() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transactions";
        String date = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        var missingGoal = owner.post(route, "{\"description\":\"Café\","
                + "\"type\":\"EXPENSE\",\"amount\":\"10.00\","
                + "\"plannedDate\":\"" + date + "\"}");
        assertThat(missingGoal.statusCode()).isEqualTo(422);
        owner.csrf();
        var income = owner.post(route, "{\"description\":\"Salário\","
                + "\"type\":\"INCOME\",\"amount\":\"100.00\","
                + "\"plannedDate\":\"" + date + "\"}");
        assertThat(income.statusCode()).as(income.body()).isEqualTo(201);
        assertThat(income.body()).contains("PENDING", "100.00", "\"goalCode\":null");

        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories",
                "{\"name\":\"Alimentação\"}").body());
        owner.csrf();
        var expense = owner.post(route, "{\"description\":\"Café\","
                + "\"type\":\"EXPENSE\",\"amount\":\"10.00\","
                + "\"plannedDate\":\"" + date + "\","
                + "\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category + "\"}");
        assertThat(expense.statusCode()).as(expense.body()).isEqualTo(201);
        assertThat(owner.get(route + "?type=EXPENSE").body()).contains("Café")
                .doesNotContain("Salário");

        owner.csrf();
        var wrongParent = owner.post(route, "{\"description\":\"Invalida\","
                + "\"type\":\"EXPENSE\",\"amount\":\"10.00\","
                + "\"plannedDate\":\"" + date + "\",\"goalCode\":\"COMFORT\","
                + "\"categoryId\":\"" + UUID.randomUUID() + "\"}");
        assertThat(wrongParent.statusCode()).as(wrongParent.body()).isEqualTo(422);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ?", Integer.class, UUID.fromString(wallet)))
                .isEqualTo(2);

        owner.csrf();
        String foreignWallet = id(owner.post("wallets", "{\"name\":\"Outra\"}").body());
        owner.csrf();
        var invalid = owner.post("wallets/" + foreignWallet + "/transactions",
                "{\"description\":\"Invalida\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"" + date + "\","
                        + "\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category + "\"}");
        assertThat(invalid.statusCode()).isBetween(400, 422);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ?", Integer.class, UUID.fromString(foreignWallet)))
                .isZero();
    }

    @Test
    void initialSettlementIsAtomicWithTransactionCreation() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"confirmOpening\":true}").body());
        String date = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String route = "wallets/" + wallet + "/transactions";
        String base = "{\"description\":\"Conta\",\"type\":\"EXPENSE\","
                + "\"amount\":\"120.00\",\"plannedDate\":\"" + date + "\","
                + "\"goalCode\":\"FIXED_COSTS\",\"initialSettlement\":{"
                + "\"accountId\":\"" + account + "\",\"amount\":\"50.00\","
                + "\"effectiveDate\":\"" + date + "\"}}";
        owner.csrf();
        var created = owner.post(route, base);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("PARTIAL", "\"settledAmount\":\"50.00\"",
                "\"remainingAmount\":\"70.00\"");
        assertThat(owner.get(route + "?status=PARTIAL").body())
                .contains("\"settledAmount\":\"50.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("-50.00");
        Integer before = jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ?", Integer.class, UUID.fromString(wallet));
        owner.csrf();
        var invalid = owner.post(route, base.replace(account, UUID.randomUUID().toString()));
        assertThat(invalid.statusCode()).isEqualTo(422);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ?", Integer.class, UUID.fromString(wallet)))
                .isEqualTo(before);
    }

    @Test
    void partialAndFinalSettlementUseEffectiveDatesAndArchivedSuggestionIsRejected()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")));
        LocalDate previous = today.minusMonths(1).withDayOfMonth(1);
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Principal\",\"openingBalance\":\"1000.00\","
                        + "\"openingDate\":\"" + previous + "\","
                        + "\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String transaction = id(owner.post(route,
                "{\"description\":\"Despesa\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"120.00\",\"plannedDate\":\"" + previous
                        + "\",\"goalCode\":\"FIXED_COSTS\"}").body());
        String settlementRoute = route + "/" + transaction + "/settlements";
        owner.csrf();
        var partial = owner.post(settlementRoute, "{\"accountId\":\"" + account
                + "\",\"amount\":\"50.00\",\"effectiveDate\":\"" + previous + "\"}");
        assertThat(partial.statusCode()).as(partial.body()).isEqualTo(201);
        assertThat(owner.get(route + "/" + transaction).body())
                .contains("PARTIAL", "\"remainingAmount\":\"70.00\"");
        owner.csrf();
        var finalPart = owner.post(settlementRoute, "{\"accountId\":\"" + account
                + "\",\"amount\":\"70.00\",\"effectiveDate\":\"" + today + "\"}");
        assertThat(finalPart.statusCode()).as(finalPart.body()).isEqualTo(201);
        assertThat(owner.get(route + "/" + transaction).body())
                .contains("SETTLED", "\"remainingAmount\":\"0.00\"",
                        "\"settledLate\":true", "\"settledDate\":\"" + today + "\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("880.00");

        owner.csrf();
        String suggested = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Sugerida\",\"confirmOpening\":true}").body());
        owner.csrf();
        String pending = id(owner.post(route,
                "{\"description\":\"Pendente\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\",\"suggestedAccountId\":\""
                        + suggested + "\"}").body());
        owner.csrf();
        assertThat(owner.delete("wallets/" + wallet + "/bank-accounts/" + suggested,
                "\"0\"").statusCode()).isEqualTo(204);
        owner.csrf();
        assertThat(owner.post(route + "/" + pending + "/settlements",
                "{\"accountId\":\"" + suggested + "\",\"amount\":\"10.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").statusCode())
                .isEqualTo(422);
        owner.csrf();
        assertThat(owner.post(route + "/" + pending + "/settlements",
                "{\"accountId\":\"" + account + "\",\"amount\":\"10.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").statusCode())
                .isEqualTo(201);
    }

    @Test
    void settlementReversalCompensatesBankEffectOnlyOnce() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String transaction = id(owner.post(route,
                "{\"description\":\"Despesa\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"100.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        String settlement = id(owner.post(route + "/" + transaction + "/settlements",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").body());
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("460.00");
        String reverseRoute = route + "/" + transaction + "/settlements/" + settlement
                + "/reverse";
        owner.csrf();
        var reversed = owner.post(reverseRoute, "{\"effectiveDate\":\"" + today + "\"}");
        assertThat(reversed.statusCode()).as(reversed.body()).isEqualTo(200);
        assertThat(reversed.body()).contains("\"reversed\":true");
        assertThat(owner.get(route + "/" + transaction).body())
                .contains("PENDING", "\"remainingAmount\":\"100.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("500.00");
        owner.csrf();
        assertThat(owner.post(reverseRoute, "{\"effectiveDate\":\"" + today + "\"}")
                .statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and reference_id = ?", Integer.class, UUID.fromString(wallet),
                UUID.fromString(settlement))).isEqualTo(2);
    }

    @Test
    void settledTransactionReversalCreatesOppositeTransactionOnceAcrossAccounts() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String accounts = "wallets/" + wallet + "/bank-accounts";
        owner.csrf();
        String a = id(owner.post(accounts, "{\"name\":\"A\",\"openingBalance\":\"100.00\","
                + "\"confirmOpening\":true}").body());
        owner.csrf();
        String b = id(owner.post(accounts, "{\"name\":\"B\",\"openingBalance\":\"100.00\","
                + "\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String transactions = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String original = id(owner.post(transactions, "{\"description\":\"Mercado\",\"type\":\"EXPENSE\","
                + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\",\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        assertThat(owner.post(transactions + "/" + original + "/settlements", "{\"accountId\":\"" + a
                + "\",\"amount\":\"10.00\",\"effectiveDate\":\"" + today + "\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(transactions + "/" + original + "/settlements", "{\"accountId\":\"" + b
                + "\",\"amount\":\"20.00\",\"effectiveDate\":\"" + today + "\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        String reverseRoute = transactions + "/" + original + "/reverse";
        owner.csrf();
        assertThat(owner.post(reverseRoute, "{\"reversalDate\":\"" + LocalDate.parse(today).minusDays(1) + "\"}")
                .statusCode()).isEqualTo(422);
        owner.csrf();
        String other = id(owner.post("wallets", "{\"name\":\"Outra\"}").body());
        owner.csrf();
        assertThat(owner.post("wallets/" + other + "/transactions/" + original + "/reverse",
                "{\"reversalDate\":\"" + today + "\"}").statusCode()).isEqualTo(404);
        owner.csrf();
        String reverseBody = "{\"reversalDate\":\"" + today + "\"}";
        var one = CompletableFuture.supplyAsync(() -> postUnchecked(owner, reverseRoute, reverseBody, UUID.randomUUID().toString()));
        var two = CompletableFuture.supplyAsync(() -> postUnchecked(owner, reverseRoute, reverseBody, UUID.randomUUID().toString()));
        var firstResult = one.join();
        var secondResult = two.join();
        assertThat(firstResult.statusCode() + secondResult.statusCode()).isEqualTo(201 + 409);
        var reversal = firstResult.statusCode() == 201 ? firstResult : secondResult;
        assertThat(reversal.statusCode()).as(reversal.body()).isEqualTo(201);
        assertThat(reversal.body()).contains("Estorno - Mercado", "INCOME", "SETTLED", original);
        assertThat(owner.get(accounts + "/" + a).body()).contains("100.00");
        assertThat(owner.get(accounts + "/" + b).body()).contains("100.00");
        owner.csrf();
        assertThat(owner.post(transactions + "/" + original + "/reverse", "{\"reversalDate\":\"" + today + "\"}")
                .statusCode()).isEqualTo(409);
    }

    @Test
    void reversingIncomeCanCreateExpenseWithoutGoalAndBeEdited() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String route = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String income = id(owner.post(route, "{\"description\":\"Recebido\",\"type\":\"INCOME\","
                + "\"amount\":\"25.00\",\"plannedDate\":\"" + today + "\",\"initialSettlement\":{"
                + "\"accountId\":\"" + account + "\",\"amount\":\"25.00\",\"effectiveDate\":\""
                + today + "\"}}").body());
        String reverse = route + "/" + income + "/reverse";
        owner.csrf();
        var invalid = owner.post(reverse, "{\"reversalDate\":\"" + LocalDate.parse(today).plusDays(1) + "\"}");
        assertThat(invalid.statusCode()).isEqualTo(422);
        String key = UUID.randomUUID().toString();
        String body = "{\"reversalDate\":\"" + today + "\"}";
        owner.csrf();
        var reversal = owner.post(reverse, body, key);
        assertThat(reversal.statusCode()).as(reversal.body()).isEqualTo(201);
        assertThat(reversal.body()).contains("EXPENSE", "SETTLED", "\"goalCode\":null", income);
        var plannedDate = new ObjectMapper().readTree(reversal.body()).get("plannedDate");
        assertThat(plannedDate.isTextual()).as("plannedDate must be an ISO date string").isTrue();
        assertThat(plannedDate.asText()).isEqualTo(today);
        owner.csrf();
        var replay = owner.post(reverse, body, key);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(reversal.body());
        assertThat(new ObjectMapper().readTree(replay.body()).get("plannedDate").isTextual()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction where wallet_id = ? and reversal_of_id = ?",
                Integer.class, UUID.fromString(wallet), UUID.fromString(income))).isEqualTo(1);
        LocalDate date = LocalDate.parse(today);
        String legacyDate = "[" + date.getYear() + "," + date.getMonthValue() + "," + date.getDayOfMonth() + "]";
        jdbc.update("update idempotency_record set response_body = replace(response_body, ?, ?) "
                        + "where wallet_id = ? and idempotency_key = ?",
                "\"plannedDate\":\"" + today + "\"", "\"plannedDate\":" + legacyDate,
                UUID.fromString(wallet), key);
        assertThat(jdbc.queryForObject("select response_body from idempotency_record "
                        + "where wallet_id = ? and idempotency_key = ?", String.class,
                UUID.fromString(wallet), key)).contains("\"plannedDate\":" + legacyDate);
        owner.csrf();
        var legacyReplay = owner.post(reverse, body, key);
        assertThat(legacyReplay.statusCode()).isEqualTo(201);
        assertThat(new ObjectMapper().readTree(legacyReplay.body()).get("plannedDate").asText()).isEqualTo(today);
        assertThat(new ObjectMapper().readTree(legacyReplay.body()).get("plannedDate").isTextual()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction where wallet_id = ? and reversal_of_id = ?",
                Integer.class, UUID.fromString(wallet), UUID.fromString(income))).isEqualTo(1);
        String reversed = id(reversal.body());
        owner.csrf();
        var edited = owner.patch(route + "/" + reversed, "{\"description\":\"Estorno corrigido\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(edited.body()).contains("Estorno corrigido", income);
        String settlement = jdbc.queryForObject("select id::text from cash_settlement where wallet_id = ? "
                        + "and transaction_id = ? and reversed_at is null", String.class,
                UUID.fromString(wallet), UUID.fromString(reversed));
        owner.csrf();
        var corrected = owner.patch(route + "/" + reversed, "{\"amount\":\"20.00\","
                + "\"settlementCorrection\":{\"settlementId\":\"" + settlement + "\",\"accountId\":\""
                + account + "\",\"amount\":\"20.00\",\"effectiveDate\":\"" + today + "\"}}", "\"1\"");
        assertThat(corrected.statusCode()).as(corrected.body()).isEqualTo(200);
        assertThat(corrected.body()).contains("20.00", income);
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account).body()).contains("5.00");
    }

    @Test
    void descriptiveAndClassificationEditIsVersionedEvenAfterSettlement() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories",
                "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String transaction = id(owner.post(collection,
                "{\"description\":\"Original\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        String route = collection + "/" + transaction;
        owner.csrf();
        var changeType = owner.patch(route, "{\"type\":\"INCOME\"}", "\"0\"");
        assertThat(changeType.statusCode()).isEqualTo(400);
        assertThat(owner.get(route).body()).contains("EXPENSE", "Original");
        owner.csrf();
        String income = id(owner.post(collection,
                "{\"description\":\"Receita\",\"type\":\"INCOME\","
                        + "\"amount\":\"10.00\",\"plannedDate\":\"" + today + "\"}").body());
        owner.csrf();
        assertThat(owner.patch(collection + "/" + income, "{\"type\":\"EXPENSE\"}", "\"0\"")
                .statusCode()).isEqualTo(400);
        assertThat(owner.get(collection + "/" + income).body()).contains("INCOME");
        owner.csrf();
        var edited = owner.patch(route, "{\"description\":\"Renomeada\","
                + "\"goalCode\":\"FIXED_COSTS\",\"categoryId\":\""
                + category + "\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(edited.body()).contains("Renomeada", "FIXED_COSTS", category,
                "\"version\":1");
        owner.csrf();
        assertThat(owner.patch(route, "{\"description\":\"Stale\"}", "\"0\"")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        assertThat(owner.post(route + "/settlements", "{\"accountId\":\"" + account
                + "\",\"amount\":\"10.00\",\"effectiveDate\":\"" + today + "\"}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        var settledEdit = owner.patch(route, "{\"description\":\"Quitada\"}", "\"2\"");
        assertThat(settledEdit.statusCode()).as(settledEdit.body()).isEqualTo(200);
        assertThat(settledEdit.body()).contains("SETTLED", "Quitada", "\"version\":3");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("90.00");
    }

    @Test
    void cancellingPaidTransactionCompensatesBankAndPreservesHistory() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String transaction = id(owner.post(collection,
                "{\"description\":\"Despesa\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"40.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        String route = collection + "/" + transaction;
        owner.csrf();
        String settlement = id(owner.post(route + "/settlements",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").body());
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("60.00");
        owner.csrf();
        var cancelled = owner.deleteWithBody(route,
                "{\"effectiveDate\":\"" + today + "\"}", "\"1\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(204);
        assertThat(owner.get(route).body()).contains("CANCELLED");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("100.00");
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and reference_id = ?", Integer.class, UUID.fromString(wallet),
                UUID.fromString(settlement))).isEqualTo(2);
        owner.csrf();
        assertThat(owner.deleteWithBody(route,
                "{\"effectiveDate\":\"" + today + "\"}", "\"2\"")
                .statusCode()).isEqualTo(409);
    }

    @Test
    void correctingAmountAndSettlementReplacesEffectAtomically() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String transaction = id(owner.post(collection,
                "{\"description\":\"Compra\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"100.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        String route = collection + "/" + transaction;
        owner.csrf();
        String settlement = id(owner.post(route + "/settlements",
                "{\"accountId\":\"" + account + "\",\"amount\":\"60.00\","
                        + "\"effectiveDate\":\"" + today + "\"}").body());
        owner.csrf();
        assertThat(owner.patch(route, "{\"amount\":\"50.00\"}", "\"1\"")
                .statusCode()).isEqualTo(422);
        assertThat(owner.get(route).body()).contains("\"amount\":\"100.00\"");
        owner.csrf();
        var corrected = owner.patch(route, "{\"amount\":\"70.00\","
                + "\"settlementCorrection\":{\"settlementId\":\"" + settlement
                + "\",\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                + "\"effectiveDate\":\"" + today + "\"}}", "\"1\"");
        assertThat(corrected.statusCode()).as(corrected.body()).isEqualTo(200);
        assertThat(corrected.body()).contains("\"amount\":\"70.00\"",
                "\"settledAmount\":\"40.00\"", "\"remainingAmount\":\"30.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("60.00");
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement "
                + "where wallet_id = ? and transaction_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(transaction))).isEqualTo(2);
    }

    @Test
    void explicitBatchSettlesAllOrNoneAndReplaysOnce() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"200.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String first = id(owner.post(collection,
                "{\"description\":\"A\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        String second = id(owner.post(collection,
                "{\"description\":\"B\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"40.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        String income = id(owner.post(collection,
                "{\"description\":\"C\",\"type\":\"INCOME\","
                        + "\"amount\":\"50.00\",\"plannedDate\":\"" + today + "\"}")
                .body());
        String route = "wallets/" + wallet + "/transactions/batch-settlements";
        String body = "{\"type\":\"EXPENSE\",\"ids\":[\"" + first + "\",\""
                + second + "\"],\"accountId\":\"" + account + "\","
                + "\"effectiveDate\":\"" + today + "\"}";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var batch = owner.post(route, body, key);
        assertThat(batch.statusCode()).as(batch.body()).isEqualTo(200);
        assertThat(batch.body()).contains("\"count\":2", "\"totalAmount\":\"70.00\"");
        assertThat(owner.get(collection + "/" + first).body()).contains("SETTLED");
        assertThat(owner.get(collection + "/" + second).body()).contains("SETTLED");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("130.00");
        owner.csrf();
        assertThat(owner.post(route, body, key).body()).isEqualTo(batch.body());
        owner.csrf();
        var invalid = owner.post(route, body.replace(first, income));
        assertThat(invalid.statusCode()).isEqualTo(422);
        assertThat(owner.get(collection + "/" + income).body()).contains("PENDING");
    }

    @Test
    void monthlyBatchIncludesPartialItemsAndAllowsEmptyMonth() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String month = today.substring(0, 7);
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"200.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String first = id(owner.post(collection,
                "{\"description\":\"A\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        String partial = id(owner.post(collection,
                "{\"description\":\"B\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"40.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\",\"initialSettlement\":{"
                        + "\"accountId\":\"" + account + "\",\"amount\":\"10.00\","
                        + "\"effectiveDate\":\"" + today + "\"}}").body());
        owner.csrf();
        String income = id(owner.post(collection,
                "{\"description\":\"C\",\"type\":\"INCOME\","
                        + "\"amount\":\"50.00\",\"plannedDate\":\"" + today + "\"}")
                .body());
        String route = collection + "/batch-settlements";
        String body = "{\"type\":\"EXPENSE\",\"month\":\"" + month
                + "\",\"accountId\":\"" + account + "\",\"effectiveDate\":\""
                + today + "\"}";
        owner.csrf();
        var result = owner.post(route, body);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"count\":2", "\"totalAmount\":\"60.00\"",
                first, partial);
        assertThat(owner.get(collection + "/" + first).body()).contains("SETTLED");
        assertThat(owner.get(collection + "/" + partial).body()).contains("SETTLED");
        assertThat(owner.get(collection + "/" + income).body()).contains("PENDING");
        owner.csrf();
        var empty = owner.post(route, "{\"type\":\"EXPENSE\",\"month\":\""
                + month + "\"}");
        assertThat(empty.statusCode()).as(empty.body()).isEqualTo(200);
        assertThat(empty.body()).contains("\"count\":0", "\"ids\":[]",
                "\"totalAmount\":\"0.00\"");
    }

    @Test
    void concurrentBatchReplayHasOneBankEffectAndMalformedOverrideIsRejected() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String item = id(owner.post(collection,
                "{\"description\":\"A\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        String route = collection + "/batch-settlements";
        String body = "{\"type\":\"EXPENSE\",\"ids\":[\"" + item
                + "\"],\"accountId\":\"" + account + "\",\"effectiveDate\":\""
                + today + "\"}";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var first = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        var second = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        assertThat(first.join().statusCode()).isEqualTo(200);
        assertThat(second.join().statusCode()).isEqualTo(200);
        assertThat(first.join().body()).isEqualTo(second.join().body());
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement "
                + "where wallet_id = ? and transaction_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(item))).isEqualTo(1);
        owner.csrf();
        var malformed = owner.post(route, body.replace("}", ",\"overrides\":[null]}"));
        assertThat(malformed.statusCode()).as(malformed.body()).isEqualTo(422);
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("70.00");
    }

    @Test
    void installmentSeriesMaterializesExactCentsAndAnchoredDatesOnce() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        String body = "{\"mode\":\"INSTALLMENTS\",\"type\":\"EXPENSE\","
                + "\"description\":\"Curso\",\"totalAmount\":\"100.00\","
                + "\"count\":3,\"firstDate\":\"2027-01-31\","
                + "\"goalCode\":\"KNOWLEDGE\"}";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var created = owner.post(route, body, key);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        assertThat(owner.get(route + "/" + series).body())
                .contains("33.34", "33.33", "2027-01-31", "2027-02-28", "2027-03-31");
        String first = jdbc.queryForObject("select id::text from cash_transaction where wallet_id = ? "
                        + "and series_id = ? and occurrence_index = 1", String.class,
                UUID.fromString(wallet), UUID.fromString(series));
        assertThat(owner.get("wallets/" + wallet + "/transactions/" + first).body())
                .contains("\"seriesId\":\"" + series + "\"", "\"occurrenceIndex\":1", "\"installmentCount\":3");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ? and series_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ?",
                Integer.class, UUID.fromString(wallet))).isZero();
        owner.csrf();
        assertThat(owner.post(route, body, key).body()).isEqualTo(created.body());
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ? and series_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(3);
    }

    @Test
    void editProjectedCashOccurrenceDescriptionAndClassificationBeforeConfirmation() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"2027-05-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        owner.csrf();
        var edited = owner.patch("wallets/" + wallet + "/transaction-series/" + series + "/occurrences/1",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"description\":\"Plano corrigido\","
                        + "\"goalCode\":\"FIXED_COSTS\",\"categoryId\":\"" + category + "\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        var list = owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-05&origin=CASH");
        assertThat(list.body()).contains("Plano corrigido", "TO_CONFIRM", series);
        owner.csrf();
        var revisedIndividual = owner.patch("wallets/" + wallet + "/transaction-series/" + series + "/occurrences/1",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"21.00\","
                        + "\"plannedDate\":\"2027-04-10\"}", "\"1\"");
        assertThat(revisedIndividual.statusCode()).as(revisedIndividual.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-04&origin=CASH").body())
                .contains("Plano corrigido", "21.00");
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-05&origin=CASH").body())
                .doesNotContain("Plano corrigido");
        assertThat(jdbc.queryForObject("select goal_code from cash_transaction where wallet_id = ? and series_id = ?",
                String.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo("FIXED_COSTS");
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-06"));
        owner.csrf();
        var future = owner.patch("wallets/" + wallet + "/transaction-series/" + series + "/occurrences/2",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"description\":\"Plano futuro\","
                        + "\"goalCode\":\"KNOWLEDGE\",\"amount\":\"25.00\",\"plannedDate\":\"2027-06-11\"}", "\"2\"");
        assertThat(future.statusCode()).as(future.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-06&origin=CASH").body())
                .contains("Plano futuro", "TO_CONFIRM", "25.00", "2027-06-11");
        assertThat(owner.get("wallets/" + wallet + "/monthly-overview/items?month=2027-06").body())
                .contains("Plano futuro");
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-04&origin=CASH").body())
                .contains("Plano corrigido");
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-06"));
        assertThat(jdbc.queryForObject("select description from cash_transaction where wallet_id = ? "
                + "and series_id = ? and occurrence_index = 2", String.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo("Plano futuro");
        assertThat(jdbc.queryForObject("select goal_code from cash_transaction where wallet_id = ? "
                + "and series_id = ? and occurrence_index = 2", String.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo("KNOWLEDGE");
        String futureRoute = "wallets/" + wallet + "/transaction-series/" + series + "/occurrences/2";
        owner.csrf();
        var cancel = owner.patch(futureRoute, "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}", "\"3\"");
        assertThat(cancel.statusCode()).as(cancel.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-06&origin=CASH").body())
                .contains("CANCELLED");
        owner.csrf();
        var restore = owner.patch(futureRoute, "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                + "\"amount\":\"25.00\",\"plannedDate\":\"2027-06-11\",\"intervalUnit\":\"MONTH\","
                + "\"intervalCount\":1}", "\"4\"");
        assertThat(restore.statusCode()).as(restore.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-06&origin=CASH").body())
                .contains("TO_CONFIRM", "Plano futuro");
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
    }

    @Test
    void materializesOccurrenceMovedBeforeFirstScheduledMonth() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\",\"amount\":\"20.00\","
                + "\"firstDate\":\"2027-06-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1}").body());
        owner.csrf();
        var changed = owner.patch("wallets/" + wallet + "/transaction-series/" + series + "/occurrences/2",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"plannedDate\":\"2027-05-10\"}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-05&origin=CASH").body())
                .contains(series, "\"occurrenceIndex\":2", "2027-05-10");
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-05"));
        assertThat(jdbc.queryForObject("select planned_date::text from cash_transaction where wallet_id = ? "
                + "and series_id = ? and occurrence_index = 2", String.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo("2027-05-10");
    }

    @Test
    void monthlyConfirmationSettlesOnlySelectedOccurrence() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\","
                + "\"openingBalance\":\"100.00\",\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"" + today + "\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\",\"suggestedAccountId\":\"" + account + "\"}").body());
        String route = "wallets/" + wallet + "/recurring-occurrences/confirmations";
        String body = "{\"month\":\"" + today.substring(0, 7) + "\",\"origin\":\"CASH\","
                + "\"items\":[{\"seriesId\":\"" + series
                + "\",\"occurrenceIndex\":1}]}";
        String key = UUID.randomUUID().toString();
        String invalid = body.replace("}]}", "},{\"seriesId\":\"" + UUID.randomUUID()
                + "\",\"occurrenceIndex\":1}]}");
        owner.csrf();
        assertThat(owner.post(route, invalid, UUID.randomUUID().toString()).statusCode()).isEqualTo(422);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction where wallet_id = ? and series_id = ?",
                Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isZero();
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse(today.substring(0, 7)));
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month="
                + today.substring(0, 7) + "&origin=CASH").body())
                .contains(series, "TO_CONFIRM", account, "\"amount\":\"20.00\"");
        owner.csrf();
        var first = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        var second = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        var confirmed = first.join();
        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(200);
        assertThat(second.join().body()).isEqualTo(confirmed.body());
        assertThat(confirmed.body()).contains("\"count\":1", "\"totalAmount\":\"20.00\"",
                "\"amount\":\"20.00\"", series, "\"state\":\"CONFIRMED\"");
        owner.csrf();
        assertThat(owner.post(route, body, key).body()).isEqualTo(confirmed.body());
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account).body()).contains("80.00");
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month="
                + today.substring(0, 7) + "&origin=CASH").body()).contains(series, "CONFIRMED");
    }

    @Test
    void monthlyConfirmationSettlesRemainingAmountAfterPartialPayment() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\","
                + "\"openingBalance\":\"100.00\",\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"" + today + "\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\",\"suggestedAccountId\":\"" + account + "\"}").body());
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse(today.substring(0, 7)));
        UUID transaction = jdbc.queryForObject("select id from cash_transaction where wallet_id = ? and series_id = ?",
                UUID.class, UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        var partial = owner.post("wallets/" + wallet + "/transactions/" + transaction + "/settlements",
                "{\"accountId\":\"" + account + "\",\"amount\":\"5.00\",\"effectiveDate\":\"" + today + "\"}");
        assertThat(partial.statusCode()).as(partial.body()).isEqualTo(201);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month="
                + today.substring(0, 7) + "&origin=CASH").body()).contains("TO_CONFIRM");
        owner.csrf();
        var result = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations",
                "{\"month\":\"" + today.substring(0, 7) + "\",\"origin\":\"CASH\",\"items\":[{\"seriesId\":\""
                        + series + "\",\"occurrenceIndex\":1}]}");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"totalAmount\":\"15.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account).body()).contains("80.00");
    }

    @Test
    void monthlySelectionConfirmsOnlyExplicitItemsAtomically() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\","
                + "\"openingBalance\":\"100.00\",\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String create = "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\",\"description\":\"Plano\","
                + "\"amount\":\"20.00\",\"firstDate\":\"" + today + "\",\"intervalUnit\":\"MONTH\","
                + "\"intervalCount\":1,\"goalCode\":\"COMFORT\"}";
        owner.csrf();
        String first = id(owner.post("wallets/" + wallet + "/transaction-series", create).body());
        owner.csrf();
        String second = id(owner.post("wallets/" + wallet + "/transaction-series", create).body());
        owner.csrf();
        String unselected = id(owner.post("wallets/" + wallet + "/transaction-series", create).body());
        String body = "{\"month\":\"" + today.substring(0, 7) + "\",\"origin\":\"CASH\","
                + "\"accountId\":\"" + account + "\",\"items\":[{\"seriesId\":\"" + first
                + "\",\"occurrenceIndex\":1},{\"seriesId\":\"" + second + "\",\"occurrenceIndex\":1}]}";
        owner.csrf();
        var result = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations", body);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"count\":2", "40.00", first, second);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction where wallet_id = ? and series_id = ?",
                Integer.class, UUID.fromString(wallet), UUID.fromString(unselected))).isZero();
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account).body()).contains("60.00");
    }

    @Test
    void selectionRacingMonthlyBatchSettlesOccurrenceOnlyOnce() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\","
                + "\"openingBalance\":\"100.00\",\"confirmOpening\":true}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"" + today + "\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\"}").body());
        String selection = "{\"month\":\"" + today.substring(0, 7) + "\",\"origin\":\"CASH\","
                + "\"accountId\":\"" + account + "\",\"items\":[{\"seriesId\":\"" + series
                + "\",\"occurrenceIndex\":1}]}";
        String batch = "{\"type\":\"EXPENSE\",\"month\":\"" + today.substring(0, 7)
                + "\",\"accountId\":\"" + account + "\",\"effectiveDate\":\"" + today + "\"}";
        owner.csrf();
        var selected = CompletableFuture.supplyAsync(() -> postUnchecked(owner,
                "wallets/" + wallet + "/recurring-occurrences/confirmations", selection, UUID.randomUUID().toString()));
        var monthly = CompletableFuture.supplyAsync(() -> postUnchecked(owner,
                "wallets/" + wallet + "/transactions/batch-settlements", batch, UUID.randomUUID().toString()));
        assertThat(selected.join().statusCode()).isIn(200, 422);
        assertThat(monthly.join().statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement where wallet_id = ?",
                Integer.class, UUID.fromString(wallet))).isEqualTo(1);
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account).body()).contains("80.00");
    }

    @Test
    void unboundedCashRecurrenceRemainsVisibleAfterTenThousandOccurrences() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var result = owner.get("wallets/" + wallet + "/recurring-occurrences?origin=CASH&month=3000-01");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"occurrenceIndex\":11677", "\"plannedDate\":\"3000-01-10\"");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
    }

    @Test
    void recurringScopeUsesExceptionDateWithoutChangingFollowingCalendar() throws Exception {
        UUID userId = user();
        clock.advance(java.time.Duration.ofDays(62));
        Browser owner = login(userId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        String input = "{\"mode\":\"RECURRING\",\"type\":\"INCOME\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4}";
        owner.csrf();
        var created = owner.post(route, input);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var moved = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"plannedDate\":\"2027-01-20\"}", "\"0\"");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        owner.csrf();
        var valueOnly = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"22.00\"}", "\"1\"");
        assertThat(valueOnly.statusCode()).as(valueOnly.body()).isEqualTo(200);
        assertThat(new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences").get(1).path("plannedDate").asText()).isEqualTo("2027-01-20");
        owner.csrf();
        var blocked = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\",\"plannedDate\":\"2027-03-20\"}", "\"2\"");
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(422);
        owner.csrf();
        var movedAgain = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"plannedDate\":\"2027-02-20\"}", "\"2\"");
        assertThat(movedAgain.statusCode()).as(movedAgain.body()).isEqualTo(200);
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\"}", "\"3\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        var occurrences = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(1).path("plannedDate").asText()).isEqualTo("2027-02-20");
        assertThat(occurrences.get(2).path("plannedDate").asText()).isEqualTo("2027-03-07");
    }

    @Test
    void recurringScopeUsesWalletZoneAtMonthBoundary() throws Exception {
        UUID userId = user();
        clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.parse("2027-02-01T01:00:00Z")));
        Browser owner = login(userId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\",\"zoneId\":\"America/Sao_Paulo\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        String input = "{\"mode\":\"RECURRING\",\"type\":\"INCOME\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":2}";
        owner.csrf();
        var created = owner.post(route, input);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var january = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\"}", "\"0\"");
        assertThat(january.statusCode()).as(january.body()).isEqualTo(200);
        clock.advance(java.time.Duration.ofHours(3));
        owner = login(userId);
        owner.csrf();
        var february = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"40.00\"}", "\"1\"");
        assertThat(february.statusCode()).as(february.body()).isEqualTo(422);
    }

    @Test
    void recurringEditScopeUsesEffectiveOccurrenceMonth() throws Exception {
        UUID userId = user();
        clock.advance(java.time.Duration.ofDays(62));
        Browser owner = login(userId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        String input = "{\"mode\":\"RECURRING\",\"type\":\"INCOME\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4}";
        owner.csrf();
        var created = owner.post(route, input);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var blocked = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\",\"plannedDate\":\"2027-03-07\"}", "\"0\"");
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(422);
        owner.csrf();
        var past = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"21.00\"}", "\"0\"");
        assertThat(past.statusCode()).as(past.body()).isEqualTo(200);
        owner.csrf();
        var current = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\"}", "\"1\"");
        assertThat(current.statusCode()).as(current.body()).isEqualTo(200);
        var occurrences = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(0).path("amount").asText()).isEqualTo("21.00");
        assertThat(occurrences.get(1).path("amount").asText()).isEqualTo("30.00");
        assertThat(occurrences.get(2).path("plannedDate").asText()).isEqualTo("2027-03-07");
        assertThat(occurrences.get(2).path("intervalCount").asInt()).isEqualTo(1);
        clock.advance(java.time.Duration.ofDays(14));
        owner = login(userId);
        owner.csrf();
        var previous = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"35.00\"}", "\"2\"");
        assertThat(previous.statusCode()).as(previous.body()).isEqualTo(422);
    }

    @Test
    void recurringCategoryCanBeClearedWithoutChangingEarlierOccurrences() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var malformed = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"categoryId\":\"invalid\"}", "\"0\"");
        assertThat(malformed.statusCode()).as(malformed.body()).isEqualTo(400);
        owner.csrf();
        var revision = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"categoryId\":null}", "\"0\"");
        assertThat(revision.statusCode()).as(revision.body()).isEqualTo(200);
        var items = new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(items.get(0).path("categoryId").asText()).isEqualTo(category);
        assertThat(items.get(1).path("categoryId").isNull()).isTrue();
        assertThat(items.get(2).path("categoryId").isNull()).isTrue();
        owner.csrf();
        var single = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"categoryId\":null}", "\"1\"");
        assertThat(single.statusCode()).as(single.body()).isEqualTo(200);
        assertThat(new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences").get(0).path("categoryId").isNull()).isTrue();
    }

    @Test
    void recurringAccountCanBeChangedIndividuallyAndForFollowingOccurrences() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"A\",\"confirmOpening\":true}").body());
        owner.csrf();
        String other = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"B\",\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"INCOME\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4,\"suggestedAccountId\":\"" + account + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var individual = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"suggestedAccountId\":\"" + other + "\"}", "\"0\"");
        assertThat(individual.statusCode()).as(individual.body()).isEqualTo(200);
        owner.csrf();
        var future = owner.patch(detail + "/occurrences/3", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"suggestedAccountId\":\"" + other + "\"}", "\"1\"");
        assertThat(future.statusCode()).as(future.body()).isEqualTo(200);
        var occurrences = new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(0).path("suggestedAccountId").asText()).isEqualTo(other);
        assertThat(occurrences.get(1).path("suggestedAccountId").asText()).isEqualTo(account);
        assertThat(occurrences.get(2).path("suggestedAccountId").asText()).isEqualTo(other);
        assertThat(occurrences.get(3).path("suggestedAccountId").asText()).isEqualTo(other);
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-04"));
        occurrences = new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(3).path("suggestedAccountId").asText()).isEqualTo(other);
    }

    @Test
    void recurringCashReadReturnsEffectiveDataWithoutFinancialEffects() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"confirmOpening\":true}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/transaction-series", "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\",\"amount\":\"20.00\","
                + "\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":2,"
                + "\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category
                + "\",\"suggestedAccountId\":\"" + account + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        JsonNode seriesRead = new ObjectMapper().readTree(owner.get("wallets/" + wallet + "/transaction-series/"
                + series).body()).path("occurrences").get(0);
        assertThat(seriesRead.path("categoryId").asText()).isEqualTo(category);
        assertThat(seriesRead.path("suggestedAccountId").asText()).isEqualTo(account);
        assertThat(seriesRead.path("goalCode").asText()).isEqualTo("COMFORT");
        String monthly = "wallets/" + wallet + "/recurring-occurrences?origin=CASH&month=";
        for (String month : new String[] {"2027-01", "2027-03"}) {
            JsonNode items = new ObjectMapper().readTree(owner.get(monthly + month).body());
            assertThat(items).hasSize(1);
            assertThat(items.get(0).path("seriesId").asText()).isEqualTo(series);
            assertThat(items.get(0).path("categoryId").asText()).isEqualTo(category);
            assertThat(items.get(0).path("suggestedAccountId").asText()).isEqualTo(account);
            assertThat(items.get(0).path("goalCode").asText()).isEqualTo("COMFORT");
            assertThat(items.get(0).path("intervalUnit").asText()).isEqualTo("MONTH");
            assertThat(items.get(0).path("intervalCount").asInt()).isEqualTo(2);
        }
        owner.csrf();
        var edited = owner.patch("wallets/" + wallet + "/transaction-series/" + series + "/occurrences/2",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"goalCode\":\"FIXED_COSTS\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        JsonNode changed = new ObjectMapper().readTree(owner.get(monthly + "2027-03").body());
        assertThat(changed.get(0).path("goalCode").asText()).isEqualTo("FIXED_COSTS");
        assertThat(changed.get(0).path("categoryId").asText()).isEqualTo(category);
        assertThat(changed.get(0).path("suggestedAccountId").asText()).isEqualTo(account);
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-01"));
        assertThat(new ObjectMapper().readTree(owner.get(monthly + "2027-01").body())).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isEqualTo(1);
    }

    @Test
    void recurringSeriesReturnsEffectiveIntervalPerOccurrence() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        ObjectMapper json = new ObjectMapper();
        for (String unit : new String[] {"MONTH", "YEAR"}) {
            owner.csrf();
            var created = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"INCOME\","
                    + "\"description\":\"Periodicidade\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-15\","
                    + "\"intervalUnit\":\"" + unit + "\",\"intervalCount\":1,\"count\":2}");
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            JsonNode occurrences = json.readTree(owner.get(route + "/" + id(created.body())).body()).path("occurrences");
            assertThat(occurrences).hasSize(2);
            for (JsonNode occurrence : occurrences) {
                assertThat(occurrence.path("intervalUnit").asText()).isEqualTo(unit);
                assertThat(occurrence.path("intervalCount").asInt()).isEqualTo(1);
            }
        }
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"INCOME\","
                + "\"description\":\"Bimestral\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-15\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":2,\"count\":5}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        String detail = route + "/" + series;
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-01"));
        JsonNode initial = json.readTree(owner.get(detail).body()).path("occurrences");
        assertThat(initial.get(0).path("id").isTextual()).isTrue();
        assertThat(initial.get(0).path("intervalCount").asInt()).isEqualTo(2);
        assertThat(initial.get(1).path("intervalCount").asInt()).isEqualTo(2);
        owner.csrf();
        assertThat(owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                + "\"plannedDate\":\"2027-03-16\"}", "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/3", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                + "\"amount\":\"30.00\",\"plannedDate\":\"2027-05-15\",\"intervalUnit\":\"MONTH\","
                + "\"intervalCount\":1}", "\"1\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        JsonNode occurrences = json.readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences).hasSize(5);
        for (int i = 0; i < 5; i++) {
            assertThat(occurrences.get(i).path("index").asInt()).isEqualTo(i + 1);
            assertThat(occurrences.get(i).path("intervalUnit").asText()).isEqualTo("MONTH");
            assertThat(occurrences.get(i).path("intervalCount").asInt()).isEqualTo(i < 2 ? 2 : 1);
        }
        assertThat(occurrences.get(1).path("plannedDate").asText()).isEqualTo("2027-03-16");
        JsonNode fourth = occurrences.get(3);
        owner.csrf();
        var amountEdit = owner.patch(detail + "/occurrences/4", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                + "\"amount\":\"40.00\",\"plannedDate\":\"" + fourth.path("plannedDate").asText()
                + "\",\"intervalUnit\":\"" + fourth.path("intervalUnit").asText()
                + "\",\"intervalCount\":" + fourth.path("intervalCount").asInt() + "}", "\"2\"");
        assertThat(amountEdit.statusCode()).as(amountEdit.body()).isEqualTo(200);
        occurrences = json.readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(3).path("plannedDate").asText()).isEqualTo("2027-06-15");
        assertThat(occurrences.get(4).path("plannedDate").asText()).isEqualTo("2027-07-15");
        assertThat(occurrences.get(4).path("amount").asText()).isEqualTo("40.00");
        assertThat(occurrences.get(4).path("intervalCount").asInt()).isEqualTo(1);
    }

    @Test
    void cancelledMaterializedRecurrenceKeepsLastIntervalAndInstallmentsOmitIt() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var recurring = owner.post(route, "{\"mode\":\"RECURRING\",\"type\":\"INCOME\","
                + "\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-15\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":2,\"count\":5}");
        String series = id(recurring.body());
        String detail = route + "/" + series;
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                + "\"amount\":\"20.00\",\"plannedDate\":\"2027-03-15\",\"intervalUnit\":\"MONTH\","
                + "\"intervalCount\":1}", "\"0\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        materializer.materializeMonth(UUID.fromString(wallet), YearMonth.parse("2027-04"));
        owner.csrf();
        var cancelled = owner.patch(detail + "/occurrences/2",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}", "\"1\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);
        JsonNode occurrences = new ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        JsonNode third = null;
        for (JsonNode occurrence : occurrences) {
            if (occurrence.path("index").asInt() == 3) {
                third = occurrence;
            }
        }
        assertThat(third).isNotNull();
        assertThat(third.path("cancelled").asBoolean()).isTrue();
        assertThat(third.path("intervalUnit").asText()).isEqualTo("MONTH");
        assertThat(third.path("intervalCount").asInt()).isEqualTo(1);
        owner.csrf();
        var installments = owner.post(route, "{\"mode\":\"INSTALLMENTS\",\"type\":\"INCOME\","
                + "\"description\":\"Parcelas\",\"totalAmount\":\"20.00\",\"firstDate\":\"2027-01-15\",\"count\":2}");
        assertThat(installments.statusCode()).as(installments.body()).isEqualTo(201);
        String installmentSeries = new ObjectMapper().readTree(installments.body()).path("id").asText();
        JsonNode installment = new ObjectMapper().readTree(owner.get(route + "/" + installmentSeries).body())
                .path("occurrences").get(0);
        assertThat(installment.has("intervalUnit")).isFalse();
        assertThat(installment.has("intervalCount")).isFalse();
    }

    @Test
    void recurringSeriesProjectsBimonthlyDatesWithoutWritingTransactions() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-31\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":2,\"count\":3}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        assertThat(created.body()).contains("2027-01-31", "2027-03-31", "2027-05-31",
                "\"projected\":true");
        var month = owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-01&origin=CASH");
        assertThat(month.statusCode()).as(month.body()).isEqualTo(200);
        assertThat(month.body()).contains(series, "TO_CONFIRM", "2027-01-31", "INCOME");
        assertThat(owner.get(route + "/" + series).body()).contains("2027-03-31");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ? and series_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(series))).isZero();
    }

    @Test
    void monthlyBatchMaterializesOnlySelectedRecurringOccurrence() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        LocalDate firstDate = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")))
                .plusMonths(2).withDayOfMonth(10);
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        var series = owner.post("wallets/" + wallet + "/transaction-series",
                "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\","
                        + "\"description\":\"Mensalidade\",\"amount\":\"20.00\","
                        + "\"firstDate\":\"" + firstDate + "\",\"intervalUnit\":\"MONTH\","
                        + "\"intervalCount\":1,\"goalCode\":\"COMFORT\"}");
        assertThat(series.statusCode()).as(series.body()).isEqualTo(201);
        String seriesId = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(series.body())
                .results().findFirst().orElseThrow().group(1);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ?", Integer.class, UUID.fromString(seriesId))).isZero();
        String route = "wallets/" + wallet + "/transactions/batch-settlements";
        owner.csrf();
        var batch = owner.post(route, "{\"type\":\"EXPENSE\",\"month\":\""
                + firstDate.toString().substring(0, 7) + "\",\"accountId\":\""
                + account + "\",\"effectiveDate\":\"" + today + "\"}");
        assertThat(batch.statusCode()).as(batch.body()).isEqualTo(200);
        assertThat(batch.body()).contains("\"count\":1", "\"totalAmount\":\"20.00\"");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ?", Integer.class, UUID.fromString(seriesId))).isEqualTo(1);
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("80.00");
    }

    @Test
    void recurringSeriesProjectsArbitraryFutureRangeWithoutPersistingIt() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-31\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":2}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        var range = owner.get(route + "/" + series
                + "?from=2029-01-01&to=2029-03-31");
        assertThat(range.statusCode()).as(range.body()).isEqualTo(200);
        assertThat(range.body()).contains("2029-01-31", "2029-03-31",
                "\"index\":13", "\"index\":14")
                .doesNotContain("\"index\":1,");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ?", Integer.class, UUID.fromString(series))).isZero();
    }

    @Test
    void concurrentMonthlyBatchesMaterializeAndSettleOneOccurrence() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        LocalDate firstDate = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")))
                .plusMonths(2).withDayOfMonth(10);
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/transaction-series",
                "{\"mode\":\"RECURRING\",\"type\":\"EXPENSE\","
                        + "\"description\":\"Mensalidade\",\"amount\":\"20.00\","
                        + "\"firstDate\":\"" + firstDate + "\",\"intervalUnit\":\"MONTH\","
                        + "\"intervalCount\":1,\"goalCode\":\"COMFORT\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String route = "wallets/" + wallet + "/transactions/batch-settlements";
        String body = "{\"type\":\"EXPENSE\",\"month\":\""
                + firstDate.toString().substring(0, 7) + "\",\"accountId\":\""
                + account + "\",\"effectiveDate\":\"" + today + "\"}";
        owner.csrf();
        var first = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body,
                UUID.randomUUID().toString()));
        var second = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body,
                UUID.randomUUID().toString()));
        assertThat(first.join().statusCode()).as(first.join().body()).isEqualTo(200);
        assertThat(second.join().statusCode()).as(second.join().body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ?", Integer.class, UUID.fromString(series))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement s "
                + "join cash_transaction t on t.id = s.transaction_id "
                + "where t.series_id = ?", Integer.class, UUID.fromString(series))).isEqualTo(1);
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("80.00");
    }

    @Test
    void monthlyIncomeBatchReceivesAllOpenIncomeAndConcurrentOverpayIsRejected()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String collection = "wallets/" + wallet + "/transactions";
        owner.csrf();
        String first = id(owner.post(collection,
                "{\"description\":\"Salário\",\"type\":\"INCOME\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"" + today + "\"}")
                .body());
        owner.csrf();
        owner.post(collection, "{\"description\":\"Bônus\",\"type\":\"INCOME\","
                + "\"amount\":\"40.00\",\"plannedDate\":\"" + today + "\"}");
        owner.csrf();
        var income = owner.post(collection + "/batch-settlements",
                "{\"type\":\"INCOME\",\"month\":\"" + today.substring(0, 7)
                        + "\",\"accountId\":\"" + account + "\",\"effectiveDate\":\""
                        + today + "\"}");
        assertThat(income.statusCode()).as(income.body()).isEqualTo(200);
        assertThat(income.body()).contains("\"count\":2", "\"totalAmount\":\"70.00\"");
        assertThat(owner.get(collection + "/" + first).body()).contains("SETTLED");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("170.00");

        owner.csrf();
        String expense = id(owner.post(collection,
                "{\"description\":\"Compra\",\"type\":\"EXPENSE\","
                        + "\"amount\":\"100.00\",\"plannedDate\":\"" + today + "\","
                        + "\"goalCode\":\"COMFORT\"}").body());
        String route = collection + "/" + expense + "/settlements";
        String body = "{\"accountId\":\"" + account + "\",\"amount\":\"70.00\","
                + "\"effectiveDate\":\"" + today + "\"}";
        owner.csrf();
        var a = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body,
                UUID.randomUUID().toString()));
        var b = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body,
                UUID.randomUUID().toString()));
        assertThat(java.util.Set.of(a.join().statusCode(), b.join().statusCode()))
                .containsExactlyInAnyOrder(201, 422);
        assertThat(jdbc.queryForObject("select count(*) from cash_settlement "
                + "where transaction_id = ?", Integer.class, UUID.fromString(expense)))
                .isEqualTo(1);
        assertThat(owner.get(collection + "/" + expense).body())
                .contains("\"remainingAmount\":\"30.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("100.00");
    }

    @Test
    void individualRecurringExceptionChangesOneProjectionAndCancellationPersists()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-31\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String detail = route + "/" + series;
        owner.csrf();
        var edited = owner.patch(detail + "/occurrences/2",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                        + "\"amount\":\"25.00\",\"plannedDate\":\"2027-02-15\"}",
                "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(owner.get(detail).body()).contains("\"index\":2,"
                + "\"plannedDate\":\"2027-02-15\",\"amount\":\"25.00\"")
                .contains("\"index\":3,\"plannedDate\":\"2027-03-31\","
                        + "\"amount\":\"20.00\"");
        owner.csrf();
        assertThat(owner.patch(detail + "/occurrences/1",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"CANCEL\"}", "\"1\"")
                .statusCode()).isEqualTo(200);
        assertThat(owner.get(detail).body()).doesNotContain("\"index\":1,")
                .contains("\"index\":2,", "\"index\":3,");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ?", Integer.class, UUID.fromString(series))).isZero();
        owner.csrf();
        var cancelledMonth = owner.post("wallets/" + wallet
                + "/transactions/batch-settlements",
                "{\"type\":\"INCOME\",\"month\":\"2027-01\"}");
        assertThat(cancelledMonth.statusCode()).as(cancelledMonth.body()).isEqualTo(200);
        assertThat(cancelledMonth.body()).contains("\"count\":0");
    }

    @Test
    void futureRevisionKeepsEarlierIndicesAndReanchorsLaterDates() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-31\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String detail = route + "/" + series;
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/3",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"2027-05-31\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":2}", "\"0\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        assertThat(owner.get(detail).body())
                .contains("\"index\":1,\"plannedDate\":\"2027-01-31\","
                        + "\"amount\":\"20.00\"")
                .contains("\"index\":2,\"plannedDate\":\"2027-02-28\","
                        + "\"amount\":\"20.00\"")
                .contains("\"index\":3,\"plannedDate\":\"2027-05-31\","
                        + "\"amount\":\"30.00\"")
                .contains("\"index\":4,\"plannedDate\":\"2027-07-31\","
                        + "\"amount\":\"30.00\"");
    }

    @Test
    void futureCancellationCanBeReplacedWithoutLosingLaterException() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-31\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String detail = route + "/" + series;
        owner.csrf();
        assertThat(owner.patch(detail + "/occurrences/4",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                        + "\"amount\":\"25.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        assertThat(owner.patch(detail + "/occurrences/3",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}",
                "\"1\"").statusCode()).isEqualTo(200);
        assertThat(owner.get(detail).body()).doesNotContain("\"index\":3,", "\"index\":4,");
        owner.csrf();
        var restored = owner.patch(detail + "/occurrences/3",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"2027-03-31\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1}", "\"2\"");
        assertThat(restored.statusCode()).as(restored.body()).isEqualTo(200);
        assertThat(owner.get(detail).body())
                .contains("\"index\":3,\"plannedDate\":\"2027-03-31\","
                        + "\"amount\":\"30.00\"")
                .contains("\"index\":4,\"plannedDate\":\"2027-04-30\","
                        + "\"amount\":\"25.00\"");
    }

    @Test
    void futureRevisionReportsPaidOccurrenceAsProtectedAndPreservesItsValue()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        LocalDate firstDate = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")))
                .plusMonths(2).withDayOfMonth(10);
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Curso\","
                + "\"amount\":\"20.00\",\"firstDate\":\"" + firstDate + "\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,"
                + "\"goalCode\":\"KNOWLEDGE\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        owner.csrf();
        var batch = owner.post("wallets/" + wallet + "/transactions/batch-settlements",
                "{\"type\":\"EXPENSE\",\"month\":\""
                        + firstDate.toString().substring(0, 7) + "\",\"accountId\":\""
                        + account + "\",\"effectiveDate\":\"" + today + "\"}");
        assertThat(batch.statusCode()).as(batch.body()).isEqualTo(200);
        String paid = jdbc.queryForObject("select id from cash_transaction where series_id = ? "
                + "and occurrence_index = 1", String.class, UUID.fromString(series));
        owner.csrf();
        var revised = owner.patch(route + "/" + series + "/occurrences/1",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"amount\":\"30.00\",\"plannedDate\":\"" + firstDate + "\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1}", "\"0\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        assertThat(revised.body()).contains("\"protectedOccurrenceIds\":[\"" + paid
                + "\"]", "\"index\":1,\"plannedDate\":\"" + firstDate
                + "\",\"amount\":\"20.00\"");
        assertThat(owner.get(route + "/" + series).body())
                .contains("\"index\":2,", "\"amount\":\"30.00\"");
    }

    @Test
    void cancellingOneInstallmentRetainsOriginalSeriesAndOtherIndices() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"INSTALLMENTS\","
                + "\"type\":\"EXPENSE\",\"description\":\"Curso\","
                + "\"totalAmount\":\"100.00\",\"count\":3,"
                + "\"firstDate\":\"2027-01-31\",\"goalCode\":\"KNOWLEDGE\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String detail = route + "/" + series;
        owner.csrf();
        var cancelled = owner.patch(detail + "/occurrences/2",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"CANCEL\"}", "\"0\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);
        assertThat(cancelled.body()).contains("\"totalAmount\":\"100.00\"",
                "\"index\":1", "\"index\":2", "\"index\":3",
                "\"cancelled\":true");
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ? and cancelled_at is not null", Integer.class,
                UUID.fromString(series))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from cash_transaction "
                + "where series_id = ? and cancelled_at is null", Integer.class,
                UUID.fromString(series))).isEqualTo(2);
    }

    @Test
    void installmentFutureTotalIsRedistributedOnlyAcrossEligibleIndices() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"INSTALLMENTS\","
                + "\"type\":\"EXPENSE\",\"description\":\"Curso\","
                + "\"totalAmount\":\"100.00\",\"count\":3,"
                + "\"firstDate\":\"2027-01-31\",\"goalCode\":\"KNOWLEDGE\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String detail = route + "/" + series;
        owner.csrf();
        var edited = owner.patch(detail + "/occurrences/2",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"futureTotalAmount\":\"70.01\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(edited.body()).contains("\"totalAmount\":\"100.00\"",
                "\"index\":1,\"plannedDate\":\"2027-01-31\","
                        + "\"amount\":\"33.34\"")
                .contains("\"index\":2,\"plannedDate\":\"2027-02-28\","
                        + "\"amount\":\"35.01\"")
                .contains("\"index\":3,\"plannedDate\":\"2027-03-31\","
                        + "\"amount\":\"35.00\"");
        assertThat(jdbc.queryForObject("select sum(amount) from cash_transaction "
                + "where series_id = ? and occurrence_index >= 2", java.math.BigDecimal.class,
                UUID.fromString(series))).isEqualByComparingTo("70.01");
    }

    @Test
    void paidInstallmentIsExcludedAndReportedDuringFutureRedistribution() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"INSTALLMENTS\","
                + "\"type\":\"EXPENSE\",\"description\":\"Curso\","
                + "\"totalAmount\":\"100.00\",\"count\":3,"
                + "\"firstDate\":\"2027-01-31\",\"goalCode\":\"KNOWLEDGE\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        String paid = jdbc.queryForObject("select id from cash_transaction "
                + "where series_id = ? and occurrence_index = 2", String.class,
                UUID.fromString(series));
        owner.csrf();
        var settlement = owner.post("wallets/" + wallet + "/transactions/" + paid
                + "/settlements", "{\"accountId\":\"" + account
                + "\",\"amount\":\"10.00\",\"effectiveDate\":\"" + today + "\"}");
        assertThat(settlement.statusCode()).as(settlement.body()).isEqualTo(201);
        owner.csrf();
        var edited = owner.patch(route + "/" + series + "/occurrences/1",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"futureTotalAmount\":\"60.01\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(edited.body()).contains("\"protectedOccurrenceIds\":[\"" + paid
                + "\"]", "\"index\":1,", "\"amount\":\"30.01\"")
                .contains("\"index\":2,", "\"amount\":\"33.33\"")
                .contains("\"index\":3,", "\"amount\":\"30.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("90.00");
    }

    @Test
    void scheduledPriceIncreaseByIndexPreservesPriorOccurrenceValues() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"EXPENSE\",\"description\":\"Plano\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2026-01-10\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                + "\"goalCode\":\"COMFORT\"}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        owner.csrf();
        var changed = owner.patch(route + "/" + series + "/price-change",
                "{\"newAmount\":\"100.00\",\"fromOccurrenceIndex\":13}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"previousAmount\":\"20.00\"",
                "\"newAmount\":\"100.00\"", "\"difference\":\"80.00\"",
                "\"firstOccurrenceIndex\":13", "\"firstOccurrenceDate\":\"2027-01-10\"");
        var range = owner.get(route + "/" + series
                + "?from=2026-12-01&to=2027-01-31");
        assertThat(range.body()).contains("\"index\":12,\"plannedDate\":\"2026-12-10\","
                + "\"amount\":\"20.00\"")
                .contains("\"index\":13,\"plannedDate\":\"2027-01-10\","
                        + "\"amount\":\"100.00\"");
    }

    @Test
    void scheduledPriceChangeByEffectiveDateStartsAtFirstEligibleOccurrence()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        String route = "wallets/" + wallet + "/transaction-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\","
                + "\"type\":\"INCOME\",\"description\":\"Aluguel\","
                + "\"amount\":\"20.00\",\"firstDate\":\"2027-01-10\","
                + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3}");
        String series = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(created.body())
                .results().findFirst().orElseThrow().group(1);
        owner.csrf();
        var changed = owner.patch(route + "/" + series + "/price-change",
                "{\"newAmount\":\"30.00\",\"effectiveFrom\":\"2027-02-01\"}",
                "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"firstOccurrenceIndex\":2", "2027-02-10",
                "\"difference\":\"10.00\"");
        assertThat(owner.get(route + "/" + series).body())
                .contains("\"index\":1,\"plannedDate\":\"2027-01-10\","
                        + "\"amount\":\"20.00\"")
                .contains("\"index\":2,\"plannedDate\":\"2027-02-10\","
                        + "\"amount\":\"30.00\"");
    }

    private static HttpResponse<String> postUnchecked(Browser browser, String route,
            String body, String key) {
        try {
            return browser.post(route, body, key);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String id(String json) {
        return json.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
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
                + "@example.test\",\"password\":\"very-long-password\"}")
                .statusCode()).isEqualTo(200);
        browser.csrf();
        return browser;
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
            return post(path, json, UUID.randomUUID().toString());
        }

        HttpResponse<String> post(String path, String json, String key) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", csrf)
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> delete(String path, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> deleteWithBody(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .method("DELETE", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
