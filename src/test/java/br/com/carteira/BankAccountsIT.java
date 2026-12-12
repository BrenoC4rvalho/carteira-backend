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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
class BankAccountsIT {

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
    void accessTokenExpiresUsingTheControlledClock() throws Exception {
        UUID ownerId = user();
        Browser owner = login(ownerId);
        assertThat(owner.get("auth/me").statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(17));
        assertThat(owner.get("auth/me").statusCode()).isEqualTo(401);
        assertThat(login(ownerId).get("auth/me").statusCode()).isEqualTo(200);
    }

    @Test
    void openingBalancesProduceWalletTotalAndJournalEntries() throws Exception {
        Browser owner = login(user());
        var wallet = owner.post("wallets", "{\"name\":\"Casa\"}");
        assertThat(wallet.statusCode()).isEqualTo(201);
        String walletId = wallet.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String path = "wallets/" + walletId + "/bank-accounts";
        owner.csrf();
        var first = owner.post(path,
                "{\"name\":\"Banco A\",\"openingBalance\":\"1000.00\","
                        + "\"confirmOpening\":true}");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        assertThat(first.body()).contains("1000.00", "ACTIVE");
        owner.csrf();
        var second = owner.post(path,
                "{\"name\":\"Banco B\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}");
        assertThat(second.statusCode()).as(second.body()).isEqualTo(201);
        var list = owner.get(path);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains("1100.00", "Banco A", "Banco B");
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where "
                + "wallet_id = ? and entry_type = 'OPENING'", Integer.class,
                UUID.fromString(walletId))).isEqualTo(2);
        assertThat(jdbc.queryForObject("select coalesce(sum(delta), 0) from bank_entry "
                + "where wallet_id = ?", java.math.BigDecimal.class, UUID.fromString(walletId)))
                .isEqualByComparingTo("1100.00");

        String accountId = first.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        assertThat(owner.get(path + "/" + accountId).body())
                .contains("Banco A", "1000.00");
        var entries = owner.get(path + "/" + accountId + "/entries");
        assertThat(entries.statusCode()).isEqualTo(200);
        assertThat(entries.body()).contains("OPENING", "1000.00");
        assertThat(owner.get(path + "/" + accountId
                + "/entries?from=2100-01-01").body()).contains("\"items\":[]");
        assertThat(owner.get(path).body()).contains("1100.00");
    }

    @Test
    void memberRenamesAccountWithoutChangingOpeningPosition() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var opened = owner.post("wallets/" + walletId + "/bank-accounts",
                "{\"name\":\"Original\",\"openingBalance\":\"500.00\","
                        + "\"confirmOpening\":true}");
        String accountId = opened.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = "wallets/" + walletId + "/bank-accounts/" + accountId;
        owner.csrf();
        var renamed = owner.patch(route, "{\"name\":\"Renomeada\"}", "\"0\"");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.body()).contains("Renomeada", "500.00", "\"version\":1", "CHECKING");
        owner.csrf();
        var changedType = owner.patch(route, "{\"accountType\":\"INVESTMENT\"}", "\"1\"");
        assertThat(changedType.statusCode()).as(changedType.body()).isEqualTo(200);
        assertThat(changedType.body()).contains("INVESTMENT", "Renomeada", "500.00");
        owner.csrf();
        assertThat(owner.patch(route, "{\"name\":\"De novo\"}", "\"0\"")
                .statusCode()).isEqualTo(409);
        assertThat(owner.get(route).body()).contains("Renomeada", "500.00", "INVESTMENT");
    }

    @Test
    void adjustsBalanceWithIdempotencyAndJournalHistory() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String path = "wallets/" + walletId + "/bank-accounts";
        var opened = owner.post(path, "{\"name\":\"Banco\",\"openingBalance\":\"970.00\","
                + "\"confirmOpening\":true}");
        String accountId = opened.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = path + "/" + accountId + "/balance-adjustments";
        String key = UUID.randomUUID().toString();
        String body = "{\"desiredBalance\":\"1000.00\",\"reason\":\"Conferência\"}";
        owner.csrf();
        var adjustment = owner.post(route, body, "\"0\"", key);
        assertThat(adjustment.statusCode()).as(adjustment.body()).isEqualTo(200);
        assertThat(adjustment.body()).contains("30.00", "1000.00");
        owner.csrf();
        assertThat(owner.post(route, body, "\"0\"", key).body()).isEqualTo(adjustment.body());
        owner.csrf();
        var negative = owner.post(route, "{\"desiredBalance\":\"900.00\",\"reason\":\"Correção\"}", "\"1\"");
        assertThat(negative.statusCode()).as(negative.body()).isEqualTo(200);
        assertThat(negative.body()).contains("-100.00", "900.00");
        assertThat(owner.get(path + "/" + accountId + "/entries").body()).contains("ADJUSTMENT");
        owner.csrf();
        var zero = owner.post(route, "{\"desiredBalance\":\"900.00\",\"reason\":\"Sem diferença\"}", "\"2\"");
        assertThat(zero.statusCode()).as(zero.body()).isEqualTo(200);
        assertThat(zero.body()).contains("\"version\":2");
        Integer count = jdbc.queryForObject("select count(*) from bank_balance_adjustment where account_id = ?",
                Integer.class, UUID.fromString(accountId));
        assertThat(count).isEqualTo(2);
        String month = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString().substring(0, 7);
        var overview = owner.get("wallets/" + walletId + "/monthly-overview?month=" + month);
        assertThat(overview.statusCode()).as(overview.body()).isEqualTo(200);
        assertThat(overview.body()).contains("\"cashReceived\":\"0.00\"", "\"cashPaid\":\"0.00\"");
    }

    @Test
    void balanceAdjustmentSerializesWithTransfer() throws Exception {
        Browser owner = login(user());
        String wallet = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String path = "wallets/" + wallet + "/bank-accounts";
        owner.csrf();
        String source = owner.post(path, "{\"name\":\"A\",\"openingBalance\":\"100.00\","
                + "\"confirmOpening\":true}").body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String target = owner.post(path, "{\"name\":\"B\",\"confirmOpening\":true}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var adjust = CompletableFuture.supplyAsync(() -> {
            try {
                return owner.post(path + "/" + source + "/balance-adjustments",
                        "{\"desiredBalance\":\"200.00\",\"reason\":\"Conferência\"}", "\"0\"");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        var transfer = CompletableFuture.supplyAsync(() -> postUnchecked(owner, "wallets/" + wallet + "/transfers",
                "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + target
                        + "\",\"amount\":\"10.00\"}", UUID.randomUUID().toString()));
        assertThat(adjust.join().statusCode()).isEqualTo(200);
        assertThat(transfer.join().statusCode()).isEqualTo(201);
        String result = owner.get(path + "/" + source).body();
        assertThat(result.contains("\"currentBalance\":\"190.00\"")
                || result.contains("\"currentBalance\":\"200.00\"")).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and entry_type = 'ADJUSTMENT'", Integer.class, UUID.fromString(wallet))).isEqualTo(1);
    }

    @Test
    void onlyOwnerArchivesZeroBalanceAccountAndHistoryRemainsReadable() throws Exception {
        UUID memberId = user();
        Browser owner = login(user());
        Browser member = login(memberId);
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.post("wallets/" + walletId + "/members",
                "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        String accountsPath = "wallets/" + walletId + "/bank-accounts";
        owner.csrf();
        String fundedId = owner.post(accountsPath,
                "{\"name\":\"Com saldo\",\"openingBalance\":\"10.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.delete(accountsPath + "/" + fundedId, "\"0\"")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        String emptyId = owner.post(accountsPath,
                "{\"name\":\"Sem saldo\",\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = accountsPath + "/" + emptyId;
        member.csrf();
        assertThat(member.delete(route, "\"0\"").statusCode()).isEqualTo(403);
        owner.csrf();
        assertThat(owner.delete(route, "\"0\"").statusCode()).isEqualTo(204);
        assertThat(owner.get(route).body()).contains("ARCHIVED");
        owner.csrf();
        assertThat(owner.post(route + "/balance-adjustments", "{\"desiredBalance\":\"10.00\","
                + "\"reason\":\"Correção\"}", "\"1\"").statusCode()).isEqualTo(409);
        assertThat(owner.get(route + "/entries").body()).contains("OPENING");
        assertThat(owner.get(accountsPath).body()).doesNotContain(emptyId);
        assertThat(owner.get(accountsPath + "?includeArchived=true").body())
                .contains(emptyId);
        owner.csrf();
        var reactivated = owner.post(route + "/reactivate", "{}", "\"1\"");
        assertThat(reactivated.statusCode()).as(reactivated.body()).isEqualTo(200);
        assertThat(reactivated.body()).contains("ACTIVE", "\"version\":2");
    }

    @Test
    void openingReplayReturnsOriginalAccountAndDifferentPayloadConflicts() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = "wallets/" + walletId + "/bank-accounts";
        String key = UUID.randomUUID().toString();
        String body = "{\"name\":\"A\",\"openingBalance\":\"10.00\","
                + "\"confirmOpening\":true}";
        owner.csrf();
        var first = owner.post(route, body, null, key);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        owner.csrf();
        var repeated = owner.post(route, body, null, key);
        assertThat(repeated.statusCode()).isEqualTo(201);
        assertThat(repeated.body()).isEqualTo(first.body());
        owner.csrf();
        assertThat(owner.post(route, body.replace("10.00", "20.00"), null, key)
                .statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from bank_account where wallet_id = ?",
                Integer.class, UUID.fromString(walletId))).isEqualTo(1);
    }

    @Test
    void transferEditCorrectsBothLegsAndClosesAfter72Hours() throws Exception {
        UUID ownerId = user();
        Browser owner = login(ownerId);
        String wallet = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String accounts = "wallets/" + wallet + "/bank-accounts";
        owner.csrf();
        String source = owner.post(accounts, "{\"name\":\"A\",\"openingBalance\":\"100.00\","
                + "\"confirmOpening\":true}").body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String destination = owner.post(accounts, "{\"name\":\"B\",\"confirmOpening\":true}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var created = owner.post("wallets/" + wallet + "/transfers", "{\"sourceAccountId\":\"" + source
                + "\",\"destinationAccountId\":\"" + destination + "\",\"amount\":\"20.00\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String id = created.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = "wallets/" + wallet + "/transfers/" + id;
        owner.csrf();
        var edit = owner.patch(route, "{\"amount\":\"30.00\",\"description\":\"Ajustada\"}", "\"0\"");
        assertThat(edit.statusCode()).as(edit.body()).isEqualTo(200);
        assertThat(edit.body()).contains("Ajustada", "30.00", "editableUntil");
        assertThat(owner.get(accounts + "/" + source).body()).contains("70.00");
        assertThat(owner.get(accounts + "/" + destination).body()).contains("30.00");
        jdbc.execute("create function fail_edit_credit() returns trigger as $$ begin "
                + "if new.entry_type = 'TRANSFER_IN' then raise exception 'forced failure'; end if; "
                + "return new; end; $$ language plpgsql");
        jdbc.execute("create trigger fail_edit_credit before insert on bank_entry "
                + "for each row execute function fail_edit_credit()");
        try {
            owner.csrf();
            assertThat(owner.patch(route, "{\"amount\":\"40.00\"}", "\"0\"").statusCode()).isEqualTo(500);
        } finally {
            jdbc.execute("drop trigger fail_edit_credit on bank_entry");
            jdbc.execute("drop function fail_edit_credit()");
        }
        assertThat(owner.get(accounts + "/" + source).body()).contains("70.00");
        assertThat(owner.get(accounts + "/" + destination).body()).contains("30.00");
        owner.csrf();
        assertThat(owner.patch(route, "{\"amount\":\"30.00\"}", "\"0\"").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from bank_transfer_correction where transfer_id = ?",
                Integer.class, UUID.fromString(id))).isEqualTo(1);
        clock.advance(Duration.ofHours(72).minusNanos(1));
        owner = login(ownerId);
        owner.csrf();
        assertThat(owner.patch(route, "{\"description\":\"Dentro do prazo\"}", "\"0\"").statusCode()).isEqualTo(200);
        clock.advance(Duration.ofNanos(1));
        owner.csrf();
        assertThat(owner.patch(route, "{\"description\":\"Tardia\"}", "\"0\"").statusCode()).isEqualTo(409);
    }

    @Test
    void transferPostsBothLegsOnceAndRejectsCrossWalletAccount() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String accountRoute = "wallets/" + walletId + "/bank-accounts";
        owner.csrf();
        String sourceId = owner.post(accountRoute,
                "{\"name\":\"A\",\"openingBalance\":\"1000.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String targetId = owner.post(accountRoute,
                "{\"name\":\"B\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String date = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String body = "{\"sourceAccountId\":\"" + sourceId
                + "\",\"destinationAccountId\":\"" + targetId
                + "\",\"amount\":\"200.00\",\"effectiveDate\":\"" + date + "\"}";
        String route = "wallets/" + walletId + "/transfers";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var transferred = owner.post(route, body, null, key);
        assertThat(transferred.statusCode()).as(transferred.body()).isEqualTo(201);
        assertThat(transferred.body()).contains("Transferência");
        owner.csrf();
        var past = owner.post(route, body.replace(date, LocalDate.parse(date).minusDays(1).toString()));
        assertThat(past.statusCode()).isEqualTo(400);
        assertThat(owner.get(accountRoute + "/" + sourceId).body()).contains("800.00");
        assertThat(owner.get(accountRoute + "/" + targetId).body()).contains("300.00");
        assertThat(owner.get(accountRoute).body()).contains("1100.00");
        owner.csrf();
        assertThat(owner.post(route, body, null, key).body()).isEqualTo(transferred.body());
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and entry_type like 'TRANSFER_%'", Integer.class,
                UUID.fromString(walletId))).isEqualTo(2);

        owner.csrf();
        String otherWallet = owner.post("wallets", "{\"name\":\"Outra\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String foreignId = owner.post("wallets/" + otherWallet + "/bank-accounts",
                "{\"name\":\"Fora\",\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var invalid = owner.post(route, body.replace(targetId, foreignId),
                null, UUID.randomUUID().toString());
        assertThat(invalid.statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and entry_type like 'TRANSFER_%'", Integer.class,
                UUID.fromString(walletId))).isEqualTo(2);
    }

    @Test
    void reversalRestoresBalancesOnceAndKeepsTransferHistory() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String accounts = "wallets/" + walletId + "/bank-accounts";
        owner.csrf();
        String source = owner.post(accounts,
                "{\"name\":\"A\",\"openingBalance\":\"1000.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String destination = owner.post(accounts,
                "{\"name\":\"B\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String date = LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))).toString();
        String transfers = "wallets/" + walletId + "/transfers";
        owner.csrf();
        String transferId = owner.post(transfers, "{\"sourceAccountId\":\"" + source
                + "\",\"destinationAccountId\":\"" + destination
                + "\",\"amount\":\"200.00\",\"effectiveDate\":\"" + date + "\"}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        assertThat(owner.get(transfers).body()).contains(transferId, "200.00");
        String reverseRoute = transfers + "/" + transferId + "/reverse";
        String reverseBody = "{\"effectiveDate\":\"" + date + "\"}";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var reversed = owner.post(reverseRoute, reverseBody, null, key);
        assertThat(reversed.statusCode()).as(reversed.body()).isEqualTo(200);
        assertThat(reversed.body()).contains("\"reversed\":true");
        assertThat(owner.get(accounts + "/" + source).body()).contains("1000.00");
        assertThat(owner.get(accounts + "/" + destination).body()).contains("100.00");
        owner.csrf();
        assertThat(owner.post(reverseRoute, reverseBody, null, key).body())
                .isEqualTo(reversed.body());
        owner.csrf();
        assertThat(owner.post(reverseRoute, reverseBody, null, UUID.randomUUID().toString())
                .statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and reference_id = ?", Integer.class,
                UUID.fromString(walletId), UUID.fromString(transferId))).isEqualTo(4);
        assertThat(owner.get(transfers).body()).contains("\"reversed\":true");
    }

    @Test
    void concurrentReplayAndSecondLegFailureNeverLeaveAnOrphanLeg() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String accounts = "wallets/" + walletId + "/bank-accounts";
        owner.csrf();
        String source = owner.post(accounts,
                "{\"name\":\"A\",\"openingBalance\":\"100.00\","
                        + "\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String destination = owner.post(accounts,
                "{\"name\":\"B\",\"confirmOpening\":true}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String route = "wallets/" + walletId + "/transfers";
        String body = "{\"sourceAccountId\":\"" + source
                + "\",\"destinationAccountId\":\"" + destination
                + "\",\"amount\":\"20.00\",\"effectiveDate\":\""
                + LocalDate.now(clock.withZone(ZoneId.of("America/Sao_Paulo"))) + "\"}";
        String key = UUID.randomUUID().toString();
        owner.csrf();
        var first = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        var second = CompletableFuture.supplyAsync(() -> postUnchecked(owner, route, body, key));
        assertThat(first.join().statusCode()).isEqualTo(201);
        assertThat(second.join().statusCode()).isEqualTo(201);
        assertThat(first.join().body()).isEqualTo(second.join().body());
        assertThat(jdbc.queryForObject("select count(*) from bank_transfer where wallet_id = ?",
                Integer.class, UUID.fromString(walletId))).isEqualTo(1);

        jdbc.execute("create function fail_transfer_credit() returns trigger as $$ "
                + "begin if new.entry_type = 'TRANSFER_IN' then "
                + "raise exception 'forced second-leg failure'; end if; return new; end; "
                + "$$ language plpgsql");
        jdbc.execute("create trigger fail_transfer_credit before insert on bank_entry "
                + "for each row execute function fail_transfer_credit()");
        String failedKey = UUID.randomUUID().toString();
        try {
            owner.csrf();
            assertThat(owner.post(route, body, null, failedKey).statusCode())
                    .isEqualTo(500);
        } finally {
            jdbc.execute("drop trigger fail_transfer_credit on bank_entry");
            jdbc.execute("drop function fail_transfer_credit()");
        }
        assertThat(jdbc.queryForObject("select count(*) from bank_transfer where wallet_id = ?",
                Integer.class, UUID.fromString(walletId))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from bank_entry where wallet_id = ? "
                + "and entry_type like 'TRANSFER_%'", Integer.class,
                UUID.fromString(walletId))).isEqualTo(2);
        owner.csrf();
        assertThat(owner.post(route, body, null, failedKey).statusCode()).isEqualTo(201);
    }

    private static HttpResponse<String> postUnchecked(Browser browser, String route,
            String body, String key) {
        try {
            return browser.post(route, body, null, key);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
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
            return post(path, json, null);
        }

        HttpResponse<String> post(String path, String json, String version) throws Exception {
            return post(path, json, version, UUID.randomUUID().toString());
        }

        HttpResponse<String> post(String path, String json, String version, String key)
                throws Exception {
            var request = HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).header("Idempotency-Key", key);
            if (version != null) {
                request.header("If-Match", version);
            }
            return client.send(request.POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String json, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> delete(String path, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf).header("If-Match", version)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
