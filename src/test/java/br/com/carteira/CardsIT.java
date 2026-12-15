package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
class CardsIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @LocalServerPort
    int port;

    @Autowired
    ControlledClock clock;

    @Autowired
    br.com.carteira.schedule.DailySeriesProcessor dailyProcessor;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void cardPreferenceCanBeChangedRemovedAndIsScopedToUserAndWallet() throws Exception {
        UUID ownerId = user();
        UUID memberId = user();
        Browser owner = login(ownerId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String otherWallet = id(owner.post("wallets", "{\"name\":\"Outra\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Principal\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        String secondCard = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Alternativo\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        String foreignCard = id(owner.post("wallets/" + otherWallet + "/cards",
                "{\"name\":\"Externo\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":16,\"dueDay\":20}").body());
        String preference = "wallets/" + wallet + "/card-preference";
        assertThat(owner.get(preference).body()).contains("\"cardId\":null");

        owner.csrf();
        assertThat(owner.put(preference, "{\"cardId\":\"" + card + "\"}").statusCode())
                .isEqualTo(200);
        assertThat(owner.get(preference).body()).contains(card);
        owner.csrf();
        assertThat(owner.put(preference, "{\"cardId\":\"" + secondCard + "\"}").statusCode())
                .isEqualTo(200);
        assertThat(owner.get(preference).body()).contains(secondCard);

        owner.csrf();
        String invalid = owner.put(preference, "{\"cardId\":\"" + foreignCard + "\"}").body();
        assertThat(invalid).contains("CARD_NOT_FOUND");
        assertThat(owner.get(preference).body()).contains(secondCard);

        jdbc.update("insert into wallet_member(wallet_id, user_id, joined_at) values (?, ?, now())",
                UUID.fromString(wallet), memberId);
        Browser member = login(memberId);
        member.csrf();
        assertThat(member.put(preference, "{\"cardId\":\"" + card + "\"}").statusCode())
                .isEqualTo(200);
        assertThat(member.get(preference).body()).contains(card);
        assertThat(owner.get(preference).body()).contains(secondCard);
        assertThat(owner.get("wallets/" + otherWallet + "/card-preference").body())
                .contains("\"cardId\":null");

        Browser stranger = login(user());
        assertThat(stranger.get(preference).statusCode()).isEqualTo(404);
        stranger.csrf();
        assertThat(stranger.put(preference, "{\"cardId\":\"" + card + "\"}").statusCode())
                .isEqualTo(404);

        member.csrf();
        assertThat(member.delete(preference).statusCode()).isEqualTo(204);
        assertThat(member.get(preference).body()).contains("\"cardId\":null");
        assertThat(owner.get(preference).body()).contains(secondCard);
        owner.csrf();
        assertThat(owner.delete(preference).statusCode()).isEqualTo(204);
        assertThat(owner.get(preference).body()).contains("\"cardId\":null");
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwords;

    @Test
    void categoryCanBeClearedOnCardPurchaseAndRecurringOccurrence() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Compras\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var purchase = owner.post(route + "/purchases", "{\"description\":\"Livro\",\"amount\":\"10.00\",\"purchaseDate\":\"2026-12-15\",\"goalCode\":\"KNOWLEDGE\",\"categoryId\":\"" + category + "\"}");
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        String purchaseId = id(purchase.body());
        owner.csrf();
        var renamed = owner.patch(route + "/purchases/" + purchaseId, "{\"description\":\"Novo\"}", "\"0\"");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.body()).contains(category);
        owner.csrf();
        var cleared = owner.patch(route + "/purchases/" + purchaseId, "{\"categoryId\":null}", "\"1\"");
        assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(cleared.body()).path("categoryId").isNull()).isTrue();
        owner.csrf();
        var invalid = owner.patch(route + "/purchases/" + purchaseId, "{\"categoryId\":\"" + UUID.randomUUID() + "\"}", "\"2\"");
        assertThat(invalid.statusCode()).as(invalid.body()).isEqualTo(422);
        owner.csrf();
        String foreignWallet = id(owner.post("wallets", "{\"name\":\"Outra\"}").body());
        owner.csrf();
        String foreignCategory = id(owner.post("wallets/" + foreignWallet + "/categories", "{\"name\":\"Externa\"}").body());
        owner.csrf();
        var foreign = owner.patch(route + "/purchases/" + purchaseId, "{\"categoryId\":\"" + foreignCategory + "\"}", "\"2\"");
        assertThat(foreign.statusCode()).as(foreign.body()).isEqualTo(422);
        owner.csrf();
        var malformed = owner.patch(route + "/purchases/" + purchaseId, "{\"categoryId\":\"invalid\"}", "\"2\"");
        assertThat(malformed.statusCode()).as(malformed.body()).isEqualTo(400);
        owner.csrf();
        var created = owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/purchase-series/" + id(created.body());
        owner.csrf();
        var malformedSeries = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"categoryId\":\"invalid\"}", "\"0\"");
        assertThat(malformedSeries.statusCode()).as(malformedSeries.body()).isEqualTo(400);
        owner.csrf();
        var revision = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"categoryId\":null}", "\"0\"");
        assertThat(revision.statusCode()).as(revision.body()).isEqualTo(200);
        var items = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(items.get(0).path("categoryId").asText()).isEqualTo(category);
        assertThat(items.get(1).path("categoryId").isNull()).isTrue();
        assertThat(items.get(2).path("categoryId").isNull()).isTrue();
        owner.csrf();
        var single = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"categoryId\":null}", "\"1\"");
        assertThat(single.statusCode()).as(single.body()).isEqualTo(200);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(detail).body()).path("occurrences").get(0).path("categoryId").isNull()).isTrue();
    }

    @Test
    void cardPurchaseUsesOnlyParentCategory() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Compras\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"100.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        String key = UUID.randomUUID().toString();
        String body = "{\"description\":\"Livro\",\"amount\":\"10.00\","
                + "\"purchaseDate\":\"2026-12-15\",\"goalCode\":\"KNOWLEDGE\",\"categoryId\":\"" + category + "\"}";
        owner.csrf();
        var purchase = owner.post(route + "/purchases", body, key);
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        assertThat(purchase.body()).contains(category).doesNotContain("subcategoryId");
        assertThat(owner.get(route + "/invoices/2026-12").body()).contains(category).doesNotContain("subcategoryId");
        jdbc.update("update idempotency_record set response_body = (response_body::jsonb || "
                        + "'{\"subcategoryId\":null}'::jsonb)::text where wallet_id = ? and idempotency_key = ?",
                UUID.fromString(wallet), key);
        owner.csrf();
        var replay = owner.post(route + "/purchases", body, key);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).contains(category).doesNotContain("subcategoryId");
    }

    @Test
    void cardCreationShowsCurrentCycleAndIsIsolatedByWallet() throws Exception {
        Browser owner = login(user());
        Browser stranger = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"confirmOpening\":true}").body());
        String route = "wallets/" + wallet + "/cards";
        owner.csrf();
        var created = owner.post(route,
                "{\"name\":\"Visa\",\"creditLimit\":\"1000.00\","
                        + "\"closingDay\":3,\"dueDay\":10,\"brand\":\"Visa\","
                        + "\"lastFourDigits\":\"0042\",\"defaultAccountId\":\"" + account + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("0042", account);
        String card = id(created.body());
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")));
        LocalDate closing = today.getDayOfMonth() <= 3 ? today.withDayOfMonth(3)
                : today.plusMonths(1).withDayOfMonth(3);
        LocalDate due = closing.withDayOfMonth(10);
        assertThat(created.body()).contains("\"availableLimit\":\"1000.00\"",
                "\"usedLimit\":\"0.00\"", "\"closingDate\":\"" + closing + "\"",
                "\"dueDate\":\"" + due + "\"", "\"cycleStatus\":\"OPEN\"");
        assertThat(owner.get(route).body()).contains(card, "Visa");
        assertThat(owner.get(route + "/" + card).body()).contains("0042", account);
        owner.csrf();
        assertThat(owner.patch(route + "/" + card, "{\"lastFourDigits\":\"12\"}", "\"0\"")
                .statusCode()).isEqualTo(422);
        owner.csrf();
        assertThat(owner.patch(route + "/" + card, "{\"lastFourDigits\":1234}", "\"0\"")
                .statusCode()).isEqualTo(422);
        owner.csrf();
        var updated = owner.patch(route + "/" + card, "{\"lastFourDigits\":\"0007\"}", "\"0\"");
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat(updated.body()).contains("0007");
        assertThat(stranger.get(route + "/" + card).statusCode()).isEqualTo(404);
    }

    @Test
    void defaultAccountMustBeActiveAndInCardWallet() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String other = id(owner.post("wallets", "{\"name\":\"Outra\"}").body());
        owner.csrf();
        String foreign = id(owner.post("wallets/" + other + "/bank-accounts",
                "{\"name\":\"Fora\",\"confirmOpening\":true}").body());
        owner.csrf();
        String archived = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Antiga\",\"confirmOpening\":true}").body());
        owner.csrf();
        assertThat(owner.delete("wallets/" + wallet + "/bank-accounts/" + archived, "\"0\"")
                .statusCode()).isEqualTo(204);
        String route = "wallets/" + wallet + "/cards";
        String prefix = "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":3,"
                + "\"dueDay\":10,\"defaultAccountId\":\"";
        owner.csrf();
        assertThat(owner.post(route, prefix + foreign + "\"}").statusCode()).isEqualTo(422);
        owner.csrf();
        assertThat(owner.post(route, prefix + archived + "\"}").statusCode()).isEqualTo(422);
        owner.csrf();
        var legacy = owner.post(route, "{\"name\":\"Antigo\",\"creditLimit\":\"100.00\","
                + "\"closingDay\":3,\"dueDay\":10}");
        assertThat(legacy.statusCode()).as(legacy.body()).isEqualTo(201);
        assertThat(owner.get(route + "/" + id(legacy.body())).body()).contains("\"brand\":null", "\"lastFourDigits\":null");
    }

    @Test
    void invoiceBecomesOverdueAfterDueDateAcrossMonthBoundary() throws Exception {
        UUID ownerId = user();
        Browser owner = login(ownerId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"100.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var purchase = owner.post(route + "/purchases", "{\"description\":\"Livro\","
                + "\"amount\":\"10.00\",\"purchaseDate\":\"2026-12-15\",\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        clock.advance(Duration.ofDays(5));
        owner = login(ownerId);
        assertThat(owner.get(route + "/invoices/2026-12").body())
                .contains("\"dueDate\":\"2026-12-20\"", "\"overdue\":false");
        clock.advance(Duration.ofDays(1));
        owner = login(ownerId);
        assertThat(owner.get(route + "/invoices/2026-12").body()).contains("\"overdue\":true");
        clock.advance(Duration.ofDays(11));
        owner = login(ownerId);
        assertThat(owner.get(route).body()).contains("\"closingMonth\":\"2027-01\"");
    }

    @Test
    void cardLimitAndNameUpdateImmediatelyWithVersionGuard() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"1000.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var changed = owner.patch(route,
                "{\"name\":\"Visa Gold\",\"creditLimit\":\"1500.00\"}",
                "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("Visa Gold", "\"creditLimit\":\"1500.00\"",
                "\"availableLimit\":\"1500.00\"", "\"version\":1");
        owner.csrf();
        assertThat(owner.patch(route, "{\"name\":\"Antigo\"}", "\"0\"")
                .statusCode()).isEqualTo(409);
    }

    @Test
    void cycleChangePreviewStartsAfterLastPersistedFutureInvoice() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"1000.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        LocalDate futureClose = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo")))
                .plusMonths(2).withDayOfMonth(3);
        LocalDate expectedStart = futureClose.plusDays(1);
        LocalDate expectedClose = futureClose.withDayOfMonth(20);
        LocalDate expectedDue = expectedClose.plusMonths(1).withDayOfMonth(5);
        UUID invoice = UUID.randomUUID();
        jdbc.update("insert into invoice(id, wallet_id, card_id, closing_month, "
                        + "closing_date, due_date) values (?, ?, ?, ?, ?, ?)",
                invoice, UUID.fromString(wallet), UUID.fromString(card),
                futureClose.toString().substring(0, 7), futureClose,
                futureClose.withDayOfMonth(10));
        String route = "wallets/" + wallet + "/cards/" + card;
        var preview = owner.get(route + "/configuration-preview?closingDay=20&dueDay=5");
        assertThat(preview.statusCode()).as(preview.body()).isEqualTo(200);
        assertThat(preview.body()).contains("\"effectiveFrom\":\"" + expectedStart
                + "\"", "\"firstClosingDate\":\"" + expectedClose + "\"",
                "\"firstDueDate\":\"" + expectedDue + "\"");
        owner.csrf();
        var changed = owner.patch(route, "{\"closingDay\":20,\"dueDay\":5}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"configurationEffectiveFrom\":\""
                + expectedStart + "\"");
        assertThat(jdbc.queryForObject("select closing_date from invoice where id = ?",
                LocalDate.class, invoice)).isEqualTo(futureClose);
    }

    @Test
    void confirmedPurchasesUseInclusiveClosingAndCommitLimit() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"200.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        for (String date : new String[] {"2027-02-02", "2027-02-03", "2027-02-04"}) {
            owner.csrf();
            var purchase = owner.post(route + "/purchases", "{\"description\":\"Mercado\","
                    + "\"amount\":\"100.00\",\"purchaseDate\":\"" + date + "\","
                    + "\"goalCode\":\"FIXED_COSTS\"}");
            assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
            assertThat(purchase.body()).contains("\"purchaseDate\":\"" + date + "\"");
            assertThat(purchase.body()).contains(date.equals("2027-02-04")
                    ? "\"closingMonth\":\"2027-03\"" : "\"closingMonth\":\"2027-02\"");
        }
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"300.00\"",
                "\"availableLimit\":\"-100.00\"", "\"overLimit\":true");
        assertThat(jdbc.queryForObject("select count(*) from invoice where wallet_id = ? "
                + "and card_id = ?", Integer.class, UUID.fromString(wallet),
                UUID.fromString(card))).isEqualTo(2);
    }

    @Test
    void installmentsCommitFullAmountAcrossConsecutiveInvoices() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var response = owner.post(route + "/purchases", "{\"description\":\"Notebook\","
                + "\"amount\":\"300.01\",\"purchaseDate\":\"2027-02-03\","
                + "\"goalCode\":\"KNOWLEDGE\",\"installments\":3}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        assertThat(response.body()).contains("\"installments\":3");
        assertThat(jdbc.queryForList("select i.closing_month, p.amount "
                + "from card_purchase p join invoice i on i.id = p.invoice_id "
                + "where p.wallet_id = ? and p.card_id = ? order by i.closing_date",
                UUID.fromString(wallet), UUID.fromString(card)))
                .extracting(row -> row.get("closing_month") + ":" + row.get("amount"))
                .containsExactly("2027-02:100.01", "2027-03:100.00", "2027-04:100.00");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"300.01\"",
                "\"availableLimit\":\"199.99\"");
    }

    @Test
    void invoiceListAggregatesWhileDetailShowsPurchasesAndOverdue() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":20,\"dueDay\":5}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var purchase = owner.post(route + "/purchases", "{\"description\":\"Livro\","
                + "\"amount\":\"80.00\",\"purchaseDate\":\"2025-01-19\","
                + "\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        String purchaseId = id(purchase.body());
        var listed = owner.get(route + "/invoices");
        assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
        assertThat(listed.body()).contains("\"closingMonth\":\"2025-01\"",
                "\"confirmedTotal\":\"80.00\"", "\"openBalance\":\"80.00\"",
                "\"paymentStatus\":\"UNPAID\"", "\"overdue\":true");
        var detail = owner.get(route + "/invoices/2025-01");
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        assertThat(detail.body()).contains(purchaseId, "Livro", "\"dueDate\":\"2025-02-05\"");
    }

    @Test
    void partialInvoicePaymentReleasesLimitAndDebitsBankAtomically() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        String suggested = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Padrão\",\"openingBalance\":\"100.00\",\"confirmOpening\":true}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10,\"defaultAccountId\":\"" + suggested + "\"}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases", "{\"description\":\"Notebook\","
                + "\"amount\":\"300.00\",\"purchaseDate\":\"2027-02-03\","
                + "\"goalCode\":\"KNOWLEDGE\",\"installments\":3}").statusCode())
                .isEqualTo(201);
        owner.csrf();
        var payment = owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}");
        assertThat(payment.statusCode()).as(payment.body()).isEqualTo(201);
        assertThat(owner.get(route + "/invoices/2027-02").body())
                .contains("\"paymentStatus\":\"PARTIAL\"",
                        "\"openBalance\":\"60.00\"");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"260.00\"",
                "\"availableLimit\":\"240.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("460.00");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + suggested).body()).contains("100.00");
    }

    @Test
    void reversingInvoicePaymentRestoresCashDebtAndLimit() throws Exception {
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
        owner.post(route + "/purchases", "{\"description\":\"Livro\","
                + "\"amount\":\"100.00\",\"purchaseDate\":\"2027-02-03\","
                + "\"goalCode\":\"KNOWLEDGE\"}");
        owner.csrf();
        String payment = id(owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}").body());
        owner.csrf();
        var reversed = owner.post(route + "/invoices/2027-02/payments/" + payment
                + "/reverse", "{\"effectiveDate\":\""
                + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}");
        assertThat(reversed.statusCode()).as(reversed.body()).isEqualTo(200);
        assertThat(reversed.body()).contains("\"reversed\":true");
        assertThat(owner.get(route + "/invoices/2027-02").body())
                .contains("\"paymentStatus\":\"UNPAID\"",
                        "\"openBalance\":\"100.00\"", payment,
                        "\"reversed\":true");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"100.00\"");
        assertThat(owner.get("wallets/" + wallet + "/bank-accounts/" + account)
                .body()).contains("500.00");
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where "
                + "reference_id = ?", Integer.class, UUID.fromString(payment))).isEqualTo(2);
    }

    @Test
    void movingPurchaseBetweenInvoicesPreservesDateLimitAndCash() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        String purchase = id(owner.post(route + "/purchases",
                "{\"description\":\"Mercado\",\"amount\":\"80.00\","
                        + "\"purchaseDate\":\"2027-02-02\","
                        + "\"goalCode\":\"FIXED_COSTS\"}").body());
        owner.csrf();
        var forward = owner.post(route + "/purchases/" + purchase + "/move-invoice",
                "{\"targetClosingMonth\":\"2027-03\",\"reason\":\"Operadora cobrou depois\","
                        + "\"version\":0}");
        assertThat(forward.statusCode()).as(forward.body()).isEqualTo(200);
        assertThat(forward.body()).contains("\"closingMonth\":\"2027-03\"",
                "\"purchaseDate\":\"2027-02-02\"", "\"version\":1");
        assertThat(owner.get(route + "/invoices/2027-02").body())
                .contains("\"confirmedTotal\":\"0.00\"");
        assertThat(owner.get(route + "/invoices/2027-03").body())
                .contains("\"confirmedTotal\":\"80.00\"");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"80.00\"");
        owner.csrf();
        var back = owner.post(route + "/purchases/" + purchase + "/move-invoice",
                "{\"targetClosingMonth\":\"2027-02\",\"reason\":\"Correção\","
                        + "\"version\":1}");
        assertThat(back.statusCode()).as(back.body()).isEqualTo(200);
        assertThat(back.body()).contains("\"closingMonth\":\"2027-02\"");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase_allocation "
                + "where purchase_id = ?", Integer.class, UUID.fromString(purchase)))
                .isEqualTo(2);
    }

    @Test
    void editingAndCancellingPurchaseRequireUnpaidInvoice() throws Exception {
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
        String purchase = id(owner.post(route + "/purchases",
                "{\"description\":\"Livro\",\"amount\":\"100.00\","
                        + "\"purchaseDate\":\"2027-02-03\","
                        + "\"goalCode\":\"KNOWLEDGE\"}").body());
        String purchaseRoute = route + "/purchases/" + purchase;
        owner.csrf();
        var edited = owner.patch(purchaseRoute, "{\"amount\":\"70.00\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        assertThat(edited.body()).contains("\"amount\":\"70.00\"", "\"version\":1");
        owner.csrf();
        String payment = id(owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}").body());
        owner.csrf();
        assertThat(owner.patch(purchaseRoute, "{\"amount\":\"30.00\"}", "\"1\"")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        assertThat(owner.delete(purchaseRoute, "\"1\"").statusCode()).isEqualTo(409);
        owner.csrf();
        owner.post(route + "/invoices/2027-02/payments/" + payment + "/reverse",
                "{\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}");
        owner.csrf();
        assertThat(owner.delete(purchaseRoute, "\"1\"").statusCode()).isEqualTo(204);
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"0.00\"");
    }

    @Test
    void unboundedCardRecurrenceRemainsVisibleBeyondThirtyYears() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"100.00\",\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/cards/" + card + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\","
                        + "\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var list = owner.get("wallets/" + wallet + "/recurring-occurrences?origin=CARD&month=2060-01");
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        assertThat(list.body()).contains("\"occurrenceIndex\":397", "\"plannedDate\":\"2060-01-10\"");
        owner.csrf();
        var edit = owner.patch("wallets/" + wallet + "/cards/" + card + "/purchase-series/"
                        + id(created.body()) + "/occurrences/397",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"21.00\"}", "\"0\"");
        assertThat(edit.statusCode()).as(edit.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?origin=CARD&month=2060-01").body())
                .contains("\"occurrenceIndex\":397", "21.00");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
    }

    @Test
    void recurringScopeUsesExceptionDateWithoutChangingFollowingCalendar() throws Exception {
        UUID userId = user();
        clock.advance(java.time.Duration.ofDays(62));
        Browser owner = login(userId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        String input = "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4,\"goalCode\":\"COMFORT\"}";
        owner.csrf();
        var created = owner.post(route, input);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var moved = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"purchaseDate\":\"2027-01-20\"}", "\"0\"");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        owner.csrf();
        var blocked = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\",\"purchaseDate\":\"2027-03-20\"}", "\"1\"");
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(422);
        owner.csrf();
        var movedAgain = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"purchaseDate\":\"2027-02-20\"}", "\"1\"");
        assertThat(movedAgain.statusCode()).as(movedAgain.body()).isEqualTo(200);
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\"}", "\"2\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        var occurrences = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(detail).body()).path("occurrences");
        assertThat(occurrences.get(1).path("purchaseDate").asText()).isEqualTo("2027-02-20");
        assertThat(occurrences.get(2).path("purchaseDate").asText()).isEqualTo("2027-03-07");
    }

    @Test
    void cardRecurrenceEndDateUsesRevisedSchedule() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":2,\"untilDate\":\"2027-06-30\",\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var revised = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"intervalCount\":1}", "\"0\"");
        assertThat(revised.statusCode()).as(revised.body()).isEqualTo(200);
        owner.csrf();
        var individual = owner.patch(detail + "/occurrences/4", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"25.00\"}", "\"1\"");
        assertThat(individual.statusCode()).as(individual.body()).isEqualTo(200);
    }

    @Test
    void recurringScopeUsesWalletZoneAtMonthBoundary() throws Exception {
        UUID userId = user();
        clock.advance(java.time.Duration.between(clock.instant(), java.time.Instant.parse("2027-02-01T01:00:00Z")));
        Browser owner = login(userId);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\",\"zoneId\":\"America/Sao_Paulo\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        String input = "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":2,\"goalCode\":\"COMFORT\"}";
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
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"500.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        String input = "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\",\"firstDate\":\"2027-01-07\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4,\"goalCode\":\"COMFORT\"}";
        owner.csrf();
        var created = owner.post(route, input);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String detail = route + "/" + id(created.body());
        owner.csrf();
        var blocked = owner.patch(detail + "/occurrences/1", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"30.00\",\"purchaseDate\":\"2027-03-07\"}", "\"0\"");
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
        assertThat(occurrences.get(2).path("purchaseDate").asText()).isEqualTo("2027-03-07");
        assertThat(occurrences.get(2).path("intervalCount").asInt()).isEqualTo(1);
        clock.advance(java.time.Duration.ofDays(14));
        owner = login(userId);
        owner.csrf();
        var previous = owner.patch(detail + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"amount\":\"35.00\"}", "\"2\"");
        assertThat(previous.statusCode()).as(previous.body()).isEqualTo(422);
    }

    @Test
    void recurringCardReadReturnsEffectiveDataWithoutConfirmingCharge() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String category = id(owner.post("wallets/" + wallet + "/categories", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"100.00\",\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/cards/" + card + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"20.00\","
                        + "\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":2,"
                        + "\"goalCode\":\"COMFORT\",\"categoryId\":\"" + category + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        var seriesRead = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet
                + "/cards/" + card + "/purchase-series/" + series).body()).path("occurrences").get(0);
        assertThat(seriesRead.path("categoryId").asText()).isEqualTo(category);
        assertThat(seriesRead.path("cardId").asText()).isEqualTo(card);
        assertThat(seriesRead.path("intervalUnit").asText()).isEqualTo("MONTH");
        assertThat(seriesRead.path("intervalCount").asInt()).isEqualTo(2);
        for (String month : new String[] {"2027-01", "2027-03"}) {
            var list = owner.get("wallets/" + wallet + "/recurring-occurrences?origin=CARD&month=" + month);
            var items = new com.fasterxml.jackson.databind.ObjectMapper().readTree(list.body());
            assertThat(items).hasSize(1);
            assertThat(items.get(0).path("seriesId").asText()).isEqualTo(series);
            assertThat(items.get(0).path("cardId").asText()).isEqualTo(card);
            assertThat(items.get(0).path("categoryId").asText()).isEqualTo(category);
            assertThat(items.get(0).path("goalCode").asText()).isEqualTo("COMFORT");
            assertThat(items.get(0).path("intervalUnit").asText()).isEqualTo("MONTH");
            assertThat(items.get(0).path("intervalCount").asInt()).isEqualTo(2);
        }
        owner.csrf();
        var edited = owner.patch("wallets/" + wallet + "/cards/" + card + "/purchase-series/" + series
                + "/occurrences/2", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                + "\"goalCode\":\"FIXED_COSTS\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        var changed = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet
                + "/recurring-occurrences?origin=CARD&month=2027-03").body());
        assertThat(changed.get(0).path("goalCode").asText()).isEqualTo("FIXED_COSTS");
        assertThat(changed.get(0).path("categoryId").asText()).isEqualTo(category);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
    }

    @Test
    void cardModalitiesRejectRecurringInstallmentsWhileKeepingLegacySeries() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String base = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var badPurchase = owner.post(base + "/purchases", "{\"description\":\"Inválida\",\"amount\":\"300.00\",\"purchaseDate\":\"2027-01-10\",\"goalCode\":\"KNOWLEDGE\",\"installments\":3,\"recurring\":true}");
        assertThat(badPurchase.statusCode()).as(badPurchase.body()).isEqualTo(422);
        assertThat(badPurchase.body()).contains("INVALID_CARD_MODALITY");
        owner.csrf();
        var installment = owner.post(base + "/purchases", "{\"description\":\"Parcelada\",\"amount\":\"300.00\",\"purchaseDate\":\"2027-01-10\",\"goalCode\":\"KNOWLEDGE\",\"installments\":3}");
        assertThat(installment.statusCode()).as(installment.body()).isEqualTo(201);
        owner.csrf();
        var badEdit = owner.patch(base + "/purchases/" + id(installment.body()), "{\"recurring\":true}", "\"0\"");
        assertThat(badEdit.statusCode()).as(badEdit.body()).isEqualTo(422);
        assertThat(badEdit.body()).contains("INVALID_CARD_MODALITY");
        owner.csrf();
        var single = owner.post(base + "/purchases", "{\"description\":\"Única\",\"amount\":\"10.00\",\"purchaseDate\":\"2027-01-10\",\"goalCode\":\"COMFORT\"}");
        assertThat(single.statusCode()).as(single.body()).isEqualTo(201);
        String body = "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.00\",\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,\"goalCode\":\"KNOWLEDGE\"}";
        owner.csrf();
        var rejected = owner.post(base + "/purchase-series", body.replace("\"count\":3", "\"count\":3,\"installments\":3"));
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(422);
        assertThat(rejected.body()).contains("INVALID_CARD_MODALITY");
        owner.csrf();
        var excessive = owner.post(base + "/purchase-series", body.replace("\"count\":3", "\"count\":3,\"installments\":121"));
        assertThat(excessive.statusCode()).as(excessive.body()).isEqualTo(422);
        assertThat(excessive.body()).contains("INVALID_CARD_MODALITY");
        owner.csrf();
        var created = owner.post(base + "/purchase-series", body);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        owner.csrf();
        var invalidEdit = owner.patch(base + "/purchase-series/" + series + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"330.00\",\"installments\":3}", "\"0\"");
        assertThat(invalidEdit.statusCode()).as(invalidEdit.body()).isEqualTo(422);
        assertThat(invalidEdit.body()).contains("INVALID_CARD_MODALITY");
        assertThat(owner.get(base + "/purchase-series/" + series).body()).contains("\"version\":0", "\"amount\":\"300.00\"");
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        assertThat(owner.get(base + "/purchase-series/" + series).body()).contains("\"installments\":3");
        owner.csrf();
        var confirmation = owner.post(base + "/purchase-series/" + series + "/occurrences/1/confirm", "{}");
        assertThat(confirmation.statusCode()).as(confirmation.body()).isEqualTo(201);
        owner.csrf();
        var legacyEdit = owner.patch(base + "/purchases/" + id(confirmation.body()), "{\"amount\":\"110.00\",\"installments\":3}", "\"0\"");
        assertThat(legacyEdit.statusCode()).as(legacyEdit.body()).isEqualTo(422);
        assertThat(legacyEdit.body()).contains("INVALID_CARD_MODALITY");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(3);
    }

    @Test
    void cardPriceIncreaseSkipsConfirmedAndActivatesOnceInDailyWindow() throws Exception {
        UUID userId = user();
        Browser owner = login(userId);
        Browser outsider = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"100.00\",\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4,\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        outsider.csrf();
        assertThat(outsider.patch(route + "/" + series + "/price-change", "{\"newAmount\":\"120.00\",\"fromOccurrenceIndex\":1}", "\"0\"").statusCode()).isEqualTo(404);
        owner.csrf();
        assertThat(owner.post(route + "/" + series + "/occurrences/1/confirm", "{}").statusCode()).isEqualTo(201);
        owner.csrf();
        var changed = owner.patch(route + "/" + series + "/price-change", "{\"newAmount\":\"120.00\",\"fromOccurrenceIndex\":1}", "\"1\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"firstOccurrenceIndex\":2", "2027-02-10");
        assertThat(owner.get("wallets/" + wallet + "/alerts").body()).isEqualTo("[]");
        assertThat(outsider.get("wallets/" + wallet + "/alerts").statusCode()).isEqualTo(404);
        clock.advance(java.time.Duration.ofDays(17));
        dailyProcessor.processWallet(UUID.fromString(wallet));
        dailyProcessor.processWallet(UUID.fromString(wallet));
        owner = login(userId);
        var alerts = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/alerts").body());
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).path("cardId").asText()).isEqualTo(card);
        assertThat(alerts.get(0).path("difference").asText()).isEqualTo("20.00");
        owner.csrf();
        var cancel = owner.patch(route + "/" + series + "/occurrences/2", "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}", "\"2\"");
        assertThat(cancel.statusCode()).as(cancel.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/alerts").body()).isEqualTo("[]");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
    }

    @Test
    void concurrentCardPriceChangesCreateOnlyOneRevisionAndAlert() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"100.00\",\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        String path = route + "/" + series + "/price-change";
        owner.csrf();
        var one = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return owner.patch(path, "{\"newAmount\":\"120.00\",\"fromOccurrenceIndex\":1}", "\"0\"").statusCode(); }
            catch (Exception error) { throw new RuntimeException(error); }
        });
        var two = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return owner.patch(path, "{\"newAmount\":\"130.00\",\"fromOccurrenceIndex\":1}", "\"0\"").statusCode(); }
            catch (Exception error) { throw new RuntimeException(error); }
        });
        assertThat(java.util.List.of(one.get(), two.get())).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("select count(*) from card_series_alert where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from card_series_revision where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
    }

    @Test
    void priceChangeByDateFindsEligibleOccurrenceBeyond120Years() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"100.00\",\"firstDate\":\"2027-01-10\",\"intervalUnit\":\"YEAR\",\"intervalCount\":120,\"count\":4,\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        owner.csrf();
        assertThat(owner.post(route + "/" + series + "/occurrences/1/confirm", "{}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/" + series + "/occurrences/2/confirm", "{}").statusCode()).isEqualTo(201);
        owner.csrf();
        var change = owner.patch(route + "/" + series + "/price-change", "{\"newAmount\":\"120.00\",\"effectiveFrom\":\"2027-01-01\"}", "\"2\"");
        assertThat(change.statusCode()).as(change.body()).isEqualTo(200);
        assertThat(change.body()).contains("\"firstOccurrenceIndex\":3", "2267-01-10");
    }

    @Test
    void cardPriceIncreaseCreatesOneAlertAndPreservesPastOccurrences() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card + "/purchase-series";
        owner.csrf();
        var created = owner.post(route, "{\"mode\":\"RECURRING\",\"description\":\"Plano\",\"amount\":\"100.00\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":4,\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        owner.csrf();
        var changed = owner.patch(route + "/" + series + "/price-change", "{\"newAmount\":\"120.00\",\"fromOccurrenceIndex\":2}", "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"previousAmount\":\"100.00\"", "\"newAmount\":\"120.00\"", "\"difference\":\"20.00\"", "2027-01-10");
        var detail = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(route + "/" + series).body()).path("occurrences");
        assertThat(detail.get(0).path("amount").asText()).isEqualTo("100.00");
        assertThat(detail.get(1).path("amount").asText()).isEqualTo("120.00");
        var alerts = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/alerts").body());
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).path("cardId").asText()).isEqualTo(card);
        assertThat(alerts.get(0).path("seriesId").asText()).isEqualTo(series);
        assertThat(alerts.get(0).path("difference").asText()).isEqualTo("20.00");
        owner.csrf();
        var replacement = owner.patch(route + "/" + series + "/price-change", "{\"newAmount\":\"130.00\",\"effectiveFrom\":\"2027-01-01\"}", "\"1\"");
        assertThat(replacement.statusCode()).as(replacement.body()).isEqualTo(200);
        var nextAlerts = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/alerts").body());
        assertThat(nextAlerts).hasSize(1);
        assertThat(nextAlerts.get(0).path("difference").asText()).isEqualTo("10.00");
        assertThat(jdbc.queryForObject("select count(*) from card_series_alert where wallet_id = ? and series_id = ? and withdrawn_at is not null", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
    }

    @Test
    void selectedInvoiceShowsRecurringInstallmentMovedBeforePurchaseDate() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var created = owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.00\",\"firstDate\":\"2028-07-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":1,\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        var edit = owner.patch(route + "/purchase-series/" + series + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"description\":\"Curso alterado\",\"purchaseDate\":\"2028-07-11\",\"amount\":\"330.00\",\"targetClosingMonth\":\"2027-01\"}", "\"0\"");
        assertThat(edit.statusCode()).as(edit.body()).isEqualTo(200);
        var invoice = owner.get(route + "/invoices/2027-01/recurring-occurrences");
        assertThat(invoice.statusCode()).as(invoice.body()).isEqualTo(200);
        assertThat(invoice.body()).contains(series, "110.00", "PREDICTED");
        var predictedItem = new com.fasterxml.jackson.databind.ObjectMapper().readTree(invoice.body()).get(0);
        assertThat(predictedItem.path("occurrenceDescription").asText()).isEqualTo("Curso alterado");
        assertThat(predictedItem.path("occurrenceDate").isTextual()).isTrue();
        assertThat(predictedItem.path("occurrenceDate").asText()).isEqualTo("2028-07-11");
        assertThat(predictedItem.path("occurrenceTotalAmount").asText()).isEqualTo("330.00");
        var budget = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-01").body());
        assertThat(budget.path("expenses").asText()).isEqualTo("110.00");
    }

    @Test
    void invoiceBatchConfirmsOnlyItsPendingOriginsIncludingDifferentOccurrenceMonth() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        String series = id(owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"30.00\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":2,\"goalCode\":\"KNOWLEDGE\"}").body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        String otherSeries = id(owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Outra fatura\",\"amount\":\"15.00\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":1,\"goalCode\":\"KNOWLEDGE\"}").body());
        owner.csrf();
        var moved = owner.patch(route + "/purchase-series/" + series + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"targetClosingMonth\":\"2027-02\"}", "\"0\"");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        owner.csrf();
        var movedOther = owner.patch(route + "/purchase-series/" + otherSeries + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"targetClosingMonth\":\"2027-05\"}", "\"0\"");
        assertThat(movedOther.statusCode()).as(movedOther.body()).isEqualTo(200);
        owner.csrf();
        String request = "{\"month\":\"2026-12\",\"origin\":\"CARD\",\"cardId\":\"" + card
                + "\",\"closingMonth\":\"2027-02\",\"items\":[]}";
        String key = UUID.randomUUID().toString();
        var result = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations", request, key);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"count\":2", series);
        owner.csrf();
        assertThat(owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations", request, key).body()).isEqualTo(result.body());
        assertThat(owner.get(route + "/invoices/2027-02/recurring-occurrences").body()).contains("CONFIRMED");
        assertThat(owner.get(route + "/invoices/2027-05/recurring-occurrences").body()).contains(otherSeries, "PREDICTED");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ? and occurrence_index = 1", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ? and occurrence_index = 2", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(3);
        owner.csrf();
        String otherCard = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Outro\",\"creditLimit\":\"1000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        var other = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations",
                "{\"month\":\"2026-12\",\"origin\":\"CARD\",\"cardId\":\"" + otherCard
                        + "\",\"closingMonth\":\"2027-02\",\"items\":[]}");
        assertThat(other.statusCode()).as(other.body()).isEqualTo(200);
        assertThat(other.body()).contains("\"count\":0");
        owner.csrf();
        String foreignWallet = id(owner.post("wallets", "{\"name\":\"Outra carteira\"}").body());
        owner.csrf();
        String foreignCard = id(owner.post("wallets/" + foreignWallet + "/cards", "{\"name\":\"Alheio\",\"creditLimit\":\"1000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        var foreign = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations",
                "{\"month\":\"2026-12\",\"origin\":\"CARD\",\"cardId\":\"" + foreignCard
                        + "\",\"closingMonth\":\"2027-02\",\"items\":[]}");
        assertThat(foreign.statusCode()).as(foreign.body()).isEqualTo(404);
    }

    @Test
    void invoiceRecurringItemsExposePersistedOriginAfterDistantMove() throws Exception {
        Browser owner = login(user());
        Browser outsider = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var created = owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.00\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":2,\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        var edited = owner.patch(route + "/purchase-series/" + series + "/occurrences/1", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"description\":\"Curso revisado\",\"purchaseDate\":\"2026-12-11\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        owner.csrf();
        var confirmed = owner.post(route + "/purchase-series/" + series + "/occurrences/1/confirm", "{}");
        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(201);
        String firstPurchase = id(confirmed.body());
        owner.csrf();
        var renamed = owner.patch(route + "/purchases/" + firstPurchase, "{\"description\":\"Curso persistido\",\"amount\":\"105.00\"}", "\"0\"");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        String purchase = jdbc.queryForObject("select id from card_purchase where wallet_id = ? and series_id = ? and occurrence_index = 1 and installment_number = 2", UUID.class, UUID.fromString(wallet), UUID.fromString(series)).toString();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var original = json.readTree(owner.get(route + "/invoices/2026-12/recurring-occurrences").body()).get(0);
        assertThat(original.path("goalCode").asText()).isEqualTo("KNOWLEDGE");
        assertThat(original.path("occurrenceDescription").asText()).isEqualTo("Curso persistido");
        assertThat(original.path("occurrenceDate").isTextual()).isTrue();
        assertThat(original.path("occurrenceDate").asText()).isEqualTo("2026-12-11");
        assertThat(original.path("occurrenceTotalAmount").asText()).isEqualTo("305.00");
        assertThat(original.path("amount").asText()).isEqualTo("105.00");
        assertThat(owner.get(route + "/invoices/2026-12").body()).contains("\"goalCode\":\"KNOWLEDGE\"");
        owner.csrf();
        var moved = owner.post(route + "/purchases/" + purchase + "/move-invoice", "{\"targetClosingMonth\":\"2029-02\",\"reason\":\"Realocação\",\"version\":0}");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        var relocated = owner.get(route + "/invoices/2029-02/recurring-occurrences");
        assertThat(relocated.statusCode()).as(relocated.body()).isEqualTo(200);
        var item = json.readTree(relocated.body()).get(0);
        assertThat(item.path("seriesId").asText()).isEqualTo(series);
        assertThat(item.path("occurrenceDescription").asText()).isEqualTo("Curso persistido");
        assertThat(item.path("occurrenceDate").asText()).isEqualTo("2026-12-11");
        assertThat(item.path("occurrenceTotalAmount").asText()).isEqualTo("305.00");
        assertThat(item.path("amount").asText()).isEqualTo("100.00");
        assertThat(outsider.get(route + "/invoices/2029-02/recurring-occurrences").statusCode()).isEqualTo(404);
        owner.csrf();
        String otherCard = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Outro\",\"creditLimit\":\"1000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        assertThat(json.readTree(owner.get("wallets/" + wallet + "/cards/" + otherCard + "/invoices/2029-02/recurring-occurrences").body())).isEmpty();
    }

    @Test
    void recurringInstallmentsRollbackWhenAnInvoiceIsPaid() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts", "{\"name\":\"Banco\",\"openingBalance\":\"500.00\",\"confirmOpening\":true}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases", "{\"description\":\"Existente\",\"amount\":\"20.00\",\"purchaseDate\":\"2027-01-10\",\"goalCode\":\"COMFORT\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        var paid = owner.post(route + "/invoices/2027-01/payments", "{\"accountId\":\"" + account + "\",\"amount\":\"20.00\",\"effectiveDate\":\"2026-12-15\"}");
        assertThat(paid.statusCode()).as(paid.body()).isEqualTo(201);
        owner.csrf();
        var series = owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.00\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"goalCode\":\"COMFORT\"}");
        assertThat(series.statusCode()).as(series.body()).isEqualTo(201);
        String seriesId = id(series.body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(seriesId));
        owner.csrf();
        var blocked = owner.post(route + "/purchase-series/" + seriesId + "/occurrences/1/confirm", "{}");
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(seriesId))).isZero();
    }

    @Test
    void monthlyCardConfirmationReturnsTotalOfInstallmentGroup() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/cards/" + card + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.01\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":1,\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        var confirmed = owner.post("wallets/" + wallet + "/recurring-occurrences/confirmations", "{\"month\":\"2026-12\",\"origin\":\"CARD\",\"items\":[{\"seriesId\":\"" + series + "\",\"occurrenceIndex\":1,\"cardId\":\"" + card + "\"}]}");
        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(200);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(confirmed.body());
        assertThat(json.path("totalAmount").asText()).isEqualTo("300.01");
        assertThat(json.path("items").get(0).path("amount").asText()).isEqualTo("300.01");
    }

    @Test
    void recurringInstallmentsCreateOneGroupPerOccurrenceAndOverlap() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\",\"creditLimit\":\"2000.00\",\"closingDay\":16,\"dueDay\":20}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var created = owner.post(route + "/purchase-series", "{\"mode\":\"RECURRING\",\"description\":\"Curso\",\"amount\":\"300.01\",\"firstDate\":\"2026-12-10\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,\"count\":3,\"goalCode\":\"KNOWLEDGE\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        jdbc.update("update card_purchase_series set installments = 3 where wallet_id = ? and id = ?", UUID.fromString(wallet), UUID.fromString(series));
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(route + "/purchase-series/" + series).body()).path("installments").asInt()).isEqualTo(3);
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"0.00\"");
        var december = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/monthly-overview?month=2026-12").body());
        var january = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/monthly-overview?month=2027-01").body());
        assertThat(december.path("plannedInvoicesProjected").asText()).isEqualTo("100.01");
        assertThat(january.path("plannedInvoicesProjected").asText()).isEqualTo("200.01");
        var budgetBefore = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-01").body());
        assertThat(budgetBefore.path("expenses").asText()).isEqualTo("200.01");
        var predicted = owner.get(route + "/invoices/2027-01/recurring-occurrences");
        assertThat(predicted.statusCode()).as(predicted.body()).isEqualTo(200);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(predicted.body())).hasSize(2);
        String key = UUID.randomUUID().toString();
        String confirmation = route + "/purchase-series/" + series + "/occurrences/1/confirm";
        owner.csrf();
        var first = owner.post(confirmation, "{}", key);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(confirmation, "{}", key).body()).isEqualTo(first.body());
        owner.csrf();
        assertThat(owner.post(confirmation, "{}").statusCode()).isEqualTo(409);
        january = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/monthly-overview?month=2027-01").body());
        assertThat(january.path("plannedInvoicesConfirmed").asText()).isEqualTo("100.00");
        assertThat(january.path("plannedInvoicesProjected").asText()).isEqualTo("100.01");
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get("wallets/" + wallet + "/budget/months/2027-01").body()).path("expenses").asText()).isEqualTo("200.01");
        owner.csrf();
        assertThat(owner.post(route + "/purchase-series/" + series + "/occurrences/2/confirm", "{}").statusCode()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(6);
        assertThat(jdbc.queryForObject("select count(distinct purchase_group_id) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(2);
        assertThat(jdbc.queryForObject("select sum(amount) from card_purchase where wallet_id = ? and series_id = ? and occurrence_index = 1", java.math.BigDecimal.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualByComparingTo("300.01");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"600.02\"");
        var loaded = new com.fasterxml.jackson.databind.ObjectMapper().readTree(owner.get(route + "/purchase-series/" + series).body());
        assertThat(loaded.path("occurrences").get(0).path("amount").asText()).isEqualTo("300.01");
        assertThat(loaded.path("occurrences").get(0).path("status").asText()).isEqualTo("CONFIRMED");
        owner.csrf();
        var edit = owner.patch(route + "/purchase-series/" + series + "/occurrences/3", "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"amount\":\"330.00\"}", "\"2\"");
        assertThat(edit.statusCode()).as(edit.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?", Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(6);
        var invoice = owner.get(route + "/invoices/2027-01/recurring-occurrences");
        assertThat(invoice.statusCode()).as(invoice.body()).isEqualTo(200);
        assertThat(invoice.body()).contains(series, "CONFIRMED");
    }

    @Test
    void recurringCardSeriesProjectsWithoutCommittingLimitOrCash() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        var created = owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":3,\"goalCode\":\"COMFORT\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String series = id(created.body());
        assertThat(created.body()).contains("\"status\":\"PREDICTED\"",
                "\"index\":1", "\"index\":2", "\"index\":3");
        var detail = owner.get(route + "/purchase-series/" + series);
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        assertThat(detail.body()).contains("2027-02-02", "2027-03-02", "2027-04-02");
        var monthly = owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-02&origin=CARD&cardId=" + card);
        assertThat(monthly.statusCode()).as(monthly.body()).isEqualTo(200);
        assertThat(monthly.body()).contains(series, card, "TO_CONFIRM", "2027-02-02", "2027-02");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"0.00\"");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where card_id = ?",
                Integer.class, UUID.fromString(card))).isZero();
    }

    @Test
    void monthlyConfirmationOfCardOccurrenceCommitsLimit() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"500.00\",\"closingDay\":3,\"dueDay\":10}").body());
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/cards/" + card + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\",\"amount\":\"30.00\","
                        + "\"firstDate\":\"2027-02-02\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":3,\"goalCode\":\"COMFORT\"}").body());
        owner.csrf();
        var edited = owner.patch("wallets/" + wallet + "/cards/" + card + "/purchase-series/" + series + "/occurrences/1",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\",\"purchaseDate\":\"2027-02-01\","
                        + "\"targetClosingMonth\":\"2027-04\",\"description\":\"Streaming corrigido\","
                        + "\"goalCode\":\"KNOWLEDGE\"}", "\"0\"");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        owner.csrf();
        var future = owner.patch("wallets/" + wallet + "/cards/" + card + "/purchase-series/" + series + "/occurrences/2",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\",\"description\":\"Streaming futuro\","
                        + "\"goalCode\":\"FIXED_COSTS\"}", "\"1\"");
        assertThat(future.statusCode()).as(future.body()).isEqualTo(200);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-02&origin=CARD").body())
                .contains("2027-02-01", "2027-04", "Streaming corrigido", "\"amount\":\"30.00\"");
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-03&origin=CARD").body())
                .contains("Streaming futuro");
        String route = "wallets/" + wallet + "/recurring-occurrences/confirmations";
        String body = "{\"month\":\"2027-02\",\"origin\":\"CARD\",\"items\":[{\"seriesId\":\""
                + series + "\",\"occurrenceIndex\":1,\"cardId\":\"" + card + "\"}]}";
        owner.csrf();
        var result = owner.post(route, body);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"count\":1", "\"totalAmount\":\"30.00\"", "\"state\":\"CONFIRMED\"");
        assertThat(owner.get("wallets/" + wallet + "/cards/" + card + "/invoices/2027-04").body())
                .contains("Streaming corrigido", "KNOWLEDGE", "30.00", series, "\"occurrenceIndex\":1");
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-02&origin=CARD").body())
                .contains(series, "CONFIRMED", "2027-04");
        assertThat(owner.get("wallets/" + wallet + "/cards/" + card).body()).contains("\"usedLimit\":\"30.00\"");
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ?", Integer.class,
                UUID.fromString(wallet))).isZero();
        UUID purchase = jdbc.queryForObject("select id from card_purchase where wallet_id = ? and series_id = ?",
                UUID.class, UUID.fromString(wallet), UUID.fromString(series));
        owner.csrf();
        assertThat(owner.delete("wallets/" + wallet + "/cards/" + card + "/purchases/" + purchase, "\"0\"")
                .statusCode()).isEqualTo(204);
        assertThat(owner.get("wallets/" + wallet + "/recurring-occurrences?month=2027-02&origin=CARD").body())
                .contains(series, "CANCELLED");
    }

    @Test
    void monthlyAndIndividualCardConfirmationRaceCreatesOnePurchase() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards", "{\"name\":\"Visa\","
                + "\"creditLimit\":\"500.00\",\"closingDay\":3,\"dueDay\":10}").body());
        owner.csrf();
        String series = id(owner.post("wallets/" + wallet + "/cards/" + card + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\",\"amount\":\"30.00\","
                        + "\"firstDate\":\"2027-02-02\",\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":3,\"goalCode\":\"COMFORT\"}").body());
        String individual = "wallets/" + wallet + "/cards/" + card + "/purchase-series/" + series + "/occurrences/1/confirm";
        String multiple = "wallets/" + wallet + "/recurring-occurrences/confirmations";
        String body = "{\"month\":\"2027-02\",\"origin\":\"CARD\",\"items\":[{\"seriesId\":\""
                + series + "\",\"occurrenceIndex\":1,\"cardId\":\"" + card + "\"}]}";
        owner.csrf();
        var single = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return owner.post(individual, "{}");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        var batch = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return owner.post(multiple, body);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        int first = single.join().statusCode();
        int second = batch.join().statusCode();
        assertThat((first == 201 ? 1 : 0) + (second == 200 ? 1 : 0)).isEqualTo(1);
        assertThat(first).isIn(201, 409);
        assertThat(second).isIn(200, 422);
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ?",
                Integer.class, UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
    }

    @Test
    void confirmingRecurringOccurrenceCreatesOneChargeAndCommitsLimit() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        String series = id(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":3,\"goalCode\":\"COMFORT\"}").body());
        String confirmRoute = route + "/purchase-series/" + series
                + "/occurrences/1/confirm";
        owner.csrf();
        var confirmed = owner.post(confirmRoute, "{}");
        assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(201);
        assertThat(confirmed.body()).contains("\"amount\":\"30.00\"",
                "\"closingMonth\":\"2027-02\"");
        assertThat(owner.get(route + "/purchase-series/" + series).body())
                .contains("\"status\":\"CONFIRMED\"", "\"status\":\"PREDICTED\"");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"30.00\"");
        owner.csrf();
        assertThat(owner.post(confirmRoute, "{}").statusCode()).isEqualTo(409);
        owner.csrf();
        var alias = owner.post(route + "/purchases/" + series + ":2/confirm", "{}");
        assertThat(alias.statusCode()).as(alias.body()).isEqualTo(201);
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"60.00\"");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where series_id = ?",
                Integer.class, UUID.fromString(series))).isEqualTo(2);
    }

    @Test
    void individualCardSeriesExceptionsDoNotChangeConfirmedOccurrences() throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        String series = id(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":3,\"goalCode\":\"COMFORT\"}").body());
        String seriesRoute = route + "/purchase-series/" + series;
        owner.csrf();
        var changed = owner.patch(seriesRoute + "/occurrences/2",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                        + "\"amount\":\"35.00\",\"purchaseDate\":\"2027-03-04\"}",
                "\"0\"");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("\"version\":1", "2027-03-04",
                "\"amount\":\"35.00\"");
        owner.csrf();
        var cancelled = owner.patch(seriesRoute + "/occurrences/3",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"CANCEL\"}", "\"1\"");
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);
        assertThat(cancelled.body()).contains("\"status\":\"CANCELLED\"");
        owner.csrf();
        assertThat(owner.post(seriesRoute + "/occurrences/3/confirm", "{}")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        assertThat(owner.post(seriesRoute + "/occurrences/1/confirm", "{}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.patch(seriesRoute + "/occurrences/1",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"CANCEL\"}", "\"3\"")
                .statusCode()).isEqualTo(409);
    }

    @Test
    void futureCardSeriesRevisionPreservesIndividualExceptionsAndConfirmedPast()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        String series = id(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-02-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":4,\"goalCode\":\"COMFORT\"}").body());
        String seriesRoute = route + "/purchase-series/" + series;
        owner.csrf();
        assertThat(owner.patch(seriesRoute + "/occurrences/3",
                "{\"scope\":\"THIS_ONLY\",\"action\":\"EDIT\","
                        + "\"amount\":\"45.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        owner.csrf();
        var future = owner.patch(seriesRoute + "/occurrences/2",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"EDIT\","
                        + "\"amount\":\"35.00\",\"purchaseDate\":\"2027-03-05\"}",
                "\"1\"");
        assertThat(future.statusCode()).as(future.body()).isEqualTo(200);
        assertThat(future.body()).contains("\"version\":2", "2027-03-05",
                "2027-04-05", "2027-05-05", "\"amount\":\"45.00\"");
        owner.csrf();
        var confirmedPurchase = owner.post(seriesRoute + "/occurrences/1/confirm", "{}");
        assertThat(confirmedPurchase.statusCode()).as(confirmedPurchase.body()).isEqualTo(201);
        String confirmedPurchaseId = id(confirmedPurchase.body());
        owner.csrf();
        var cancelFromConfirmed = owner.patch(seriesRoute + "/occurrences/1",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}", "\"3\"");
        assertThat(cancelFromConfirmed.statusCode()).as(cancelFromConfirmed.body()).isEqualTo(200);
        assertThat(cancelFromConfirmed.body()).contains("\"status\":\"CONFIRMED\"", "\"status\":\"CANCELLED\"",
                "\"protectedPurchaseIds\":[\"" + confirmedPurchaseId + "\"]");
        assertThat(jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and series_id = ? "
                        + "and occurrence_index = 1 and cancelled_at is null", Integer.class,
                UUID.fromString(wallet), UUID.fromString(series))).isEqualTo(1);
        owner.csrf();
        var cancelFuture = owner.patch(seriesRoute + "/occurrences/4",
                "{\"scope\":\"THIS_AND_FUTURE\",\"action\":\"CANCEL\"}",
                "\"4\"");
        assertThat(cancelFuture.statusCode()).as(cancelFuture.body()).isEqualTo(200);
        assertThat(cancelFuture.body()).contains("\"status\":\"CANCELLED\"");
    }

    @Test
    void manuallyChosenPurchaseInvoiceKeepsOriginalDateAndRejectsPaidDestination()
            throws Exception {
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
        var purchase = owner.post(route + "/purchases",
                "{\"description\":\"Mercado\",\"amount\":\"50.00\","
                        + "\"purchaseDate\":\"2027-02-02\","
                        + "\"goalCode\":\"FIXED_COSTS\","
                        + "\"targetClosingMonth\":\"2027-03\"}");
        assertThat(purchase.statusCode()).as(purchase.body()).isEqualTo(201);
        assertThat(purchase.body()).contains("\"closingMonth\":\"2027-03\"",
                "\"purchaseDate\":\"2027-02-02\"");
        owner.csrf();
        assertThat(owner.post(route + "/invoices/2027-03/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"20.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        var blocked = owner.post(route + "/purchases",
                "{\"description\":\"Novo\",\"amount\":\"10.00\","
                        + "\"purchaseDate\":\"2027-02-02\","
                        + "\"goalCode\":\"FIXED_COSTS\","
                        + "\"targetClosingMonth\":\"2027-03\"}");
        assertThat(blocked.statusCode()).as(blocked.body()).isEqualTo(409);
        assertThat(blocked.body()).contains("INVOICE_HAS_PAYMENTS");
    }

    @Test
    void concurrentMovesSerializeAndForeignWalletCannotMovePurchase() throws Exception {
        UUID userId = user();
        Browser first = login(userId);
        Browser second = login(userId);
        Browser stranger = login(user());
        String wallet = id(first.post("wallets", "{\"name\":\"Casa\"}").body());
        first.csrf();
        String card = id(first.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":3,\"dueDay\":10}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        first.csrf();
        String purchase = id(first.post(route + "/purchases",
                "{\"description\":\"Mercado\",\"amount\":\"80.00\","
                        + "\"purchaseDate\":\"2027-02-02\","
                        + "\"goalCode\":\"FIXED_COSTS\"}").body());
        String moveRoute = route + "/purchases/" + purchase + "/move-invoice";
        stranger.csrf();
        assertThat(stranger.post(moveRoute, "{\"targetClosingMonth\":\"2027-03\","
                + "\"reason\":\"Alheio\",\"version\":0}").statusCode()).isEqualTo(404);
        CountDownLatch start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> {
                start.await();
                first.csrf();
                return first.post(moveRoute, "{\"targetClosingMonth\":\"2027-03\","
                        + "\"reason\":\"A\",\"version\":0}").statusCode();
            });
            var right = pool.submit(() -> {
                start.await();
                second.csrf();
                return second.post(moveRoute, "{\"targetClosingMonth\":\"2027-04\","
                        + "\"reason\":\"B\",\"version\":0}").statusCode();
            });
            start.countDown();
            assertThat(Set.of(left.get(20, TimeUnit.SECONDS),
                    right.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from card_purchase_allocation "
                + "where wallet_id = ? and purchase_id = ?", Integer.class,
                UUID.fromString(wallet), UUID.fromString(purchase))).isEqualTo(1);
        assertThat(first.get(route).body()).contains("\"usedLimit\":\"80.00\"");
    }

    @Test
    void cardDetailShowsFebruaryInstallmentsAndEarlyPaymentButListStaysAggregated()
            throws Exception {
        Browser owner = login(user());
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        String account = id(owner.post("wallets/" + wallet + "/bank-accounts",
                "{\"name\":\"Banco\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}").body());
        owner.csrf();
        String card = id(owner.post("wallets/" + wallet + "/cards",
                "{\"name\":\"Visa\",\"creditLimit\":\"500.00\","
                        + "\"closingDay\":31,\"dueDay\":30}").body());
        String route = "wallets/" + wallet + "/cards/" + card;
        owner.csrf();
        assertThat(owner.post(route + "/purchases",
                "{\"description\":\"Notebook\",\"amount\":\"200.00\","
                        + "\"purchaseDate\":\"2027-02-28\","
                        + "\"goalCode\":\"KNOWLEDGE\",\"installments\":2}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"40.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        String series = id(owner.post(route + "/purchase-series",
                "{\"mode\":\"RECURRING\",\"description\":\"Streaming\","
                        + "\"amount\":\"30.00\",\"firstDate\":\"2027-04-02\","
                        + "\"intervalUnit\":\"MONTH\",\"intervalCount\":1,"
                        + "\"count\":2,\"goalCode\":\"COMFORT\"}").body());
        var detail = owner.get(route);
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        assertThat(detail.body()).contains("\"invoices\"", "\"purchases\"",
                "\"closingDate\":\"2027-02-28\"",
                "\"dueDate\":\"2027-03-30\"",
                "\"dueMonth\":\"2027-03\"",
                "\"closingDate\":\"2027-03-31\"",
                "\"dueDate\":\"2027-04-30\"",
                "\"openBalance\":\"60.00\"",
                "\"usedLimit\":\"160.00\"", "\"forecasts\"",
                series + ":1", "\"status\":\"PREDICTED\"");
        assertThat(owner.get("wallets/" + wallet + "/cards").body())
                .doesNotContain("\"purchases\"");
        owner.csrf();
        assertThat(owner.post(route + "/invoices/2027-02/payments",
                "{\"accountId\":\"" + account + "\",\"amount\":\"60.00\","
                        + "\"effectiveDate\":\""
                        + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}")
                .statusCode()).isEqualTo(201);
        assertThat(owner.get(route + "/invoices/2027-02").body())
                .contains("\"paymentStatus\":\"PAID\"");
        owner.csrf();
        assertThat(owner.post(route + "/purchases",
                "{\"description\":\"Café\",\"amount\":\"10.00\","
                        + "\"purchaseDate\":\"2027-02-28\","
                        + "\"goalCode\":\"COMFORT\"}").statusCode()).isEqualTo(201);
        assertThat(owner.get(route + "/invoices/2027-02").body())
                .contains("\"paymentStatus\":\"PARTIAL\"", "\"goalCode\":\"KNOWLEDGE\"",
                        "\"openBalance\":\"10.00\"");
        assertThat(owner.get(route).body()).contains("\"usedLimit\":\"110.00\"");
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

        HttpResponse<String> put(String path, String json) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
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

        HttpResponse<String> delete(String path, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> delete(String path) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
