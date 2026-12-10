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
import java.util.regex.Pattern;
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
class WalletAccessIT {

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
    void ownerCreatesWalletAndStrangerCannotReadIt() throws Exception {
        UUID aliceId = createUser();
        UUID bobId = createUser();
        Browser alice = login(aliceId);
        Browser bob = login(bobId);
        var created = alice.post("wallets", "{\"name\":\"Casa\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        String walletId = Pattern.compile("\"id\":\"([^\"]+)\"")
                .matcher(created.body()).results().findFirst().orElseThrow().group(1);
        assertThat(created.body()).contains("\"ownerId\":\"" + aliceId + "\"");
        assertThat(created.body()).contains("\"zoneId\":\"America/Sao_Paulo\"");

        var aliceDetail = alice.get("wallets/" + walletId);
        assertThat(aliceDetail.statusCode()).isEqualTo(200);
        var bobDetail = bob.get("wallets/" + walletId);
        assertThat(bobDetail.statusCode()).isEqualTo(404);
        assertThat(alice.get("wallets").body()).contains(walletId);
        assertThat(bob.get("wallets").body()).doesNotContain(walletId);
    }

    @Test
    void ownerAddsRegisteredMemberAndMemberCanReadButNotAdminister() throws Exception {
        UUID aliceId = createUser();
        UUID bobId = createUser();
        UUID charlieId = createUser();
        Browser alice = login(aliceId);
        Browser bob = login(bobId);
        Browser charlie = login(charlieId);
        var created = alice.post("wallets", "{\"name\":\"Compartilhada\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        String walletId = Pattern.compile("\"id\":\"([^\"]+)\"")
                .matcher(created.body()).results().findFirst().orElseThrow().group(1);
        assertThat(bob.get("wallets/" + walletId).statusCode()).isEqualTo(404);

        alice.csrf();
        var added = alice.postWithVersion("wallets/" + walletId + "/members",
                "{\"email\":\"" + bobId + "@example.test\"}", "\"0\"");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(201);
        assertThat(added.body()).contains(bobId.toString());
        assertThat(bob.get("wallets/" + walletId).statusCode()).isEqualTo(200);
        assertThat(alice.get("wallets/" + walletId + "/members").body())
                .contains(bobId.toString());
        bob.csrf();
        assertThat(bob.patchWithVersion("auth/me", "{\"name\":\"Bob Atualizado\"}", "\"0\"")
                .statusCode()).isEqualTo(200);
        assertThat(alice.get("wallets/" + walletId + "/members").body()).contains("Bob Atualizado");
        assertThat(charlie.get("wallets/" + walletId).statusCode()).isEqualTo(404);

        bob.csrf();
        var memberAdminAttempt = bob.postWithVersion("wallets/" + walletId + "/members",
                "{\"email\":\"" + charlieId + "@example.test\"}", "\"1\"");
        assertThat(memberAdminAttempt.statusCode()).isEqualTo(403);
        assertThat(memberAdminAttempt.body()).contains("OWNER_REQUIRED");
    }

    @Test
    void transfersOwnershipToExistingMemberAndListsBothRoles() throws Exception {
        UUID aliceId = createUser();
        UUID bobId = createUser();
        Browser alice = login(aliceId);
        Browser bob = login(bobId);
        String wallet = id(alice.post("wallets", "{\"name\":\"Casa\"}").body());
        alice.csrf();
        assertThat(alice.postWithVersion("wallets/" + wallet + "/members",
                "{\"email\":\"" + bobId + "@example.test\"}", "\"0\"").statusCode()).isEqualTo(201);
        String members = alice.get("wallets/" + wallet + "/members").body();
        assertThat(members).contains(aliceId.toString(), bobId.toString(), "OWNER", "MEMBER");
        bob.csrf();
        assertThat(bob.postWithVersion("wallets/" + wallet + "/ownership-transfers",
                "{\"userId\":\"" + aliceId + "\"}", "\"1\"").statusCode()).isEqualTo(403);
        alice.csrf();
        var result = alice.postWithVersion("wallets/" + wallet + "/ownership-transfers",
                "{\"userId\":\"" + bobId + "\"}", "\"1\"");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"ownerId\":\"" + bobId + "\"");
        assertThat(alice.get("wallets/" + wallet).statusCode()).isEqualTo(200);
        alice.csrf();
        assertThat(alice.deleteWithVersion("wallets/" + wallet + "/members/" + bobId, "\"2\"")
                .statusCode()).isEqualTo(403);
    }

    @Test
    void ownershipTransferRacingMemberRemovalKeepsOneValidOwner() throws Exception {
        UUID alice = createUser();
        UUID bob = createUser();
        Browser owner = login(alice);
        String wallet = id(owner.post("wallets", "{\"name\":\"Casa\"}").body());
        owner.csrf();
        assertThat(owner.postWithVersion("wallets/" + wallet + "/members",
                "{\"email\":\"" + bob + "@example.test\"}", "\"0\"").statusCode()).isEqualTo(201);
        owner.csrf();
        var transfer = CompletableFuture.supplyAsync(() -> {
            try {
                return owner.postWithVersion("wallets/" + wallet + "/ownership-transfers",
                        "{\"userId\":\"" + bob + "\"}", "\"1\"").statusCode();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        var removal = CompletableFuture.supplyAsync(() -> {
            try {
                return owner.deleteWithVersion("wallets/" + wallet + "/members/" + bob, "\"1\"").statusCode();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        int transferred = transfer.join();
        int removed = removal.join();
        assertThat((transferred == 200 ? 1 : 0) + (removed == 204 ? 1 : 0)).isEqualTo(1);
        assertThat(transferred).isIn(200, 403, 409);
        assertThat(removed).isIn(204, 403, 409);
        UUID actualOwner = jdbc.queryForObject("select owner_user_id from wallet where id = ?", UUID.class,
                UUID.fromString(wallet));
        assertThat(actualOwner).isIn(alice, bob);
        assertThat(jdbc.queryForObject("select count(*) from wallet_member where wallet_id = ? and user_id = ?",
                Integer.class, UUID.fromString(wallet), actualOwner)).isZero();
    }

    @Test
    void removingMemberRevokesValidJwtAndArchivedWalletRemainsReadable() throws Exception {
        UUID aliceId = createUser();
        UUID bobId = createUser();
        Browser alice = login(aliceId);
        Browser bob = login(bobId);
        var created = alice.post("wallets", "{\"name\":\"Original\"}");
        String walletId = Pattern.compile("\"id\":\"([^\"]+)\"")
                .matcher(created.body()).results().findFirst().orElseThrow().group(1);
        alice.csrf();
        assertThat(alice.postWithVersion("wallets/" + walletId + "/members",
                "{\"email\":\"" + bobId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);

        alice.csrf();
        var renamed = alice.patchWithVersion("wallets/" + walletId,
                "{\"name\":\"Renomeada\"}", "\"1\"");
        assertThat(renamed.statusCode()).isEqualTo(200);
        assertThat(renamed.body()).contains("Renomeada");
        assertThat(bob.get("wallets/" + walletId).statusCode()).isEqualTo(200);

        bob.csrf();
        assertThat(bob.deleteWithVersion("wallets/" + walletId, "\"2\"")
                .statusCode()).isEqualTo(403);
        alice.csrf();
        assertThat(alice.deleteWithVersion("wallets/" + walletId + "/members/" + bobId,
                "\"2\"").statusCode()).isEqualTo(204);
        assertThat(bob.get("wallets/" + walletId).statusCode()).isEqualTo(404);

        alice.csrf();
        assertThat(alice.deleteWithVersion("wallets/" + walletId, "\"3\"")
                .statusCode()).isEqualTo(204);
        assertThat(alice.get("wallets/" + walletId).body()).contains("\"archived\":true");
        assertThat(alice.get("wallets").body()).doesNotContain(walletId);
        assertThat(alice.get("wallets?includeArchived=true").body()).contains(walletId);
    }

    @Test
    void memberOfSecondWalletCanOperateButCannotAdministerFourResources() throws Exception {
        UUID aliceId = createUser();
        UUID bobId = createUser();
        Browser alice = login(aliceId);
        Browser bob = login(bobId);
        Browser stranger = login(createUser());
        String owned = id(alice.post("wallets", "{\"name\":\"Alice\"}").body());
        String shared = id(bob.post("wallets", "{\"name\":\"Bob\"}").body());
        assertThat(alice.get("wallets/" + owned).statusCode()).isEqualTo(200);
        bob.csrf();
        assertThat(bob.postWithVersion("wallets/" + shared + "/members",
                "{\"email\":\"" + aliceId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        assertThat(stranger.get("wallets/" + shared).statusCode()).isEqualTo(404);

        alice.csrf();
        var opened = alice.postWithKey("wallets/" + shared + "/bank-accounts",
                "{\"name\":\"Zero\",\"openingBalance\":\"0.00\","
                        + "\"confirmOpening\":true}");
        assertThat(opened.statusCode()).as(opened.body()).isEqualTo(201);
        String account = id(opened.body());
        alice.csrf();
        assertThat(alice.deleteWithVersion("wallets/" + shared, "\"1\"")
                .statusCode()).isEqualTo(403);
        alice.csrf();
        assertThat(alice.deleteWithVersion("wallets/" + shared + "/bank-accounts/"
                + account, "\"0\"").statusCode()).isEqualTo(403);
        alice.csrf();
        assertThat(alice.putWithVersion("wallets/" + shared + "/budget/targets",
                "{\"targets\":[]}", "\"0\"").statusCode()).isEqualTo(403);
        alice.csrf();
        assertThat(alice.post("wallets/" + shared + "/categories",
                "{\"name\":\"Negada\"}").statusCode()).isEqualTo(403);
    }

    private static String id(String json) {
        return Pattern.compile("\"id\":\"([^\"]+)\"").matcher(json).results()
                .findFirst().orElseThrow().group(1);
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
        var response = browser.post("auth/login", "{\"email\":\"" + id
                + "@example.test\",\"password\":\"very-long-password\"}");
        assertThat(response.statusCode()).isEqualTo(200);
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
            var response = get("auth/csrf");
            assertThat(response.statusCode()).isEqualTo(204);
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

        HttpResponse<String> postWithVersion(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> postWithKey(String path, String json) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> putWithVersion(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .PUT(HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patchWithVersion(String path, String json, String version)
                throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(json)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> deleteWithVersion(String path, String version) throws Exception {
            return client.send(HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf)
                    .header("If-Match", version)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
