package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
class CategoryIT {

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
    void ownerCreatesNormalizedCategoriesAndMemberOnlyReads() throws Exception {
        UUID ownerId = user();
        UUID memberId = user();
        Browser owner = login(ownerId);
        Browser member = login(memberId);
        var wallet = owner.post("wallets", "{\"name\":\"Casa\"}");
        assertThat(wallet.statusCode()).isEqualTo(201);
        String walletId = wallet.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.post("wallets/" + walletId + "/members",
                "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        String path = "wallets/" + walletId + "/categories";
        owner.csrf();
        var created = owner.post(path, "{\"name\":\"  Caf\\u00e9  \"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("Café", "\"version\":0");
        assertThat(member.get(path).body()).contains("Café");

        owner.csrf();
        var duplicate = owner.post(path, "{\"name\":\"cafe\\u0301\"}");
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.body()).contains("CATEGORY_EXISTS");
        member.csrf();
        assertThat(member.post(path, "{\"name\":\"Outra\"}").statusCode())
                .isEqualTo(403);
        assertThat(member.get(path).body()).doesNotContain("Outra");
    }

    @Test
    void ownerRenamesAndArchivesWithVersionAndKeepsHistory() throws Exception {
        UUID ownerId = user();
        Browser owner = login(ownerId);
        var wallet = owner.post("wallets", "{\"name\":\"Casa\"}");
        String walletId = wallet.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String listPath = "wallets/" + walletId + "/categories";
        owner.csrf();
        var created = owner.post(listPath, "{\"name\":\"Mercado\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        String categoryId = created.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String path = listPath + "/" + categoryId;
        owner.csrf();
        var renamed = owner.patch(path, "{\"name\":\"Feira\"}", "\"0\"");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.body()).contains("Feira", "\"version\":1");
        owner.csrf();
        assertThat(owner.patch(path, "{\"name\":\"Outro\"}", "\"0\"")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        assertThat(owner.delete(path, "\"1\"").statusCode()).isEqualTo(204);
        assertThat(owner.get(listPath).body()).doesNotContain(categoryId);
        assertThat(owner.get(listPath + "?includeArchived=true").body())
                .contains(categoryId, "\"archived\":true");
        owner.csrf();
        assertThat(owner.patch(path, "{\"name\":\"Reviver\"}", "\"2\"")
                .statusCode()).isEqualTo(409);
    }

    @Test
    void subcategoriesAreScopedToTheirParentAndWallet() throws Exception {
        UUID ownerId = user();
        UUID memberId = user();
        Browser owner = login(ownerId);
        Browser member = login(memberId);
        String firstWallet = owner.post("wallets", "{\"name\":\"Primeira\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String secondWallet = owner.post("wallets", "{\"name\":\"Segunda\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.post("wallets/" + firstWallet + "/members",
                "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        owner.csrf();
        String categoryId = owner.post("wallets/" + firstWallet + "/categories",
                "{\"name\":\"Alimentação\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String path = "wallets/" + firstWallet + "/categories/" + categoryId
                + "/subcategories";
        owner.csrf();
        var created = owner.post(path, "{\"name\":\"  Caf\\u00e9  \"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("Café", categoryId);
        assertThat(member.get(path).body()).contains("Café");
        owner.csrf();
        assertThat(owner.post(path, "{\"name\":\"CAFE\\u0301\"}").statusCode())
                .isEqualTo(409);
        member.csrf();
        assertThat(member.post(path, "{\"name\":\"Outra\"}").statusCode())
                .isEqualTo(403);
        assertThatThrownBy(() -> jdbc.update("insert into subcategory "
                        + "(id, wallet_id, category_id, name, normalized_name) "
                        + "values (?, ?, ?, ?, ?)", UUID.randomUUID(),
                UUID.fromString(secondWallet), UUID.fromString(categoryId), "X", "x"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void ownerRenamesAndArchivesSubcategoryWithVersion() throws Exception {
        Browser owner = login(user());
        String walletId = owner.post("wallets", "{\"name\":\"Casa\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String categoryId = owner.post("wallets/" + walletId + "/categories",
                "{\"name\":\"Alimentação\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String listPath = "wallets/" + walletId + "/categories/" + categoryId
                + "/subcategories";
        owner.csrf();
        var created = owner.post(listPath, "{\"name\":\"Café\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        String id = created.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String path = listPath + "/" + id;
        owner.csrf();
        var renamed = owner.patch(path, "{\"name\":\"Feira\"}", "\"0\"");
        assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.body()).contains("Feira", "\"version\":1");
        owner.csrf();
        assertThat(owner.patch(path, "{\"name\":\"Outro\"}", "\"0\"")
                .statusCode()).isEqualTo(409);
        owner.csrf();
        assertThat(owner.delete(path, "\"1\"").statusCode()).isEqualTo(204);
        assertThat(owner.get(listPath).body()).doesNotContain(id);
        assertThat(owner.get(listPath + "?includeArchived=true").body())
                .contains(id, "\"archived\":true");
    }

    @Test
    void ownerExportsNameSnapshotAndCanRevokeTheLink() throws Exception {
        UUID ownerId = user();
        Browser owner = login(ownerId);
        String walletId = owner.post("wallets", "{\"name\":\"Origem\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String categoryId = owner.post("wallets/" + walletId + "/categories",
                "{\"name\":\"Mercado\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var export = owner.post("wallets/" + walletId + "/category-exports",
                "{\"categoryIds\":[\"" + categoryId + "\"]}");
        assertThat(export.statusCode()).as(export.body()).isEqualTo(201);
        String id = export.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String token = export.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        assertThat(token).hasSizeGreaterThanOrEqualTo(43);
        String storedHash = jdbc.queryForObject("select token_hash from category_export "
                + "where id = ?", String.class, UUID.fromString(id));
        assertThat(storedHash).isNotEqualTo(token);
        assertThat(jdbc.queryForObject("select snapshot::text from category_export "
                + "where id = ?", String.class, UUID.fromString(id))).contains("Mercado");
        owner.csrf();
        assertThat(owner.patch("wallets/" + walletId + "/categories/" + categoryId,
                "{\"name\":\"Feira\"}", "\"0\"").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select snapshot::text from category_export "
                + "where id = ?", String.class, UUID.fromString(id)))
                .contains("Mercado").doesNotContain("Feira");
        owner.csrf();
        assertThat(owner.delete("wallets/" + walletId + "/category-exports/" + id,
                null).statusCode()).isEqualTo(204);
        assertThat(jdbc.queryForObject("select revoked_at is not null from category_export "
                + "where id = ?", Boolean.class, UUID.fromString(id))).isTrue();
    }

    @Test
    void importUsesNameSnapshotAndPreservesExistingCategory() throws Exception {
        Browser owner = login(user());
        Browser destinationOwner = login(user());
        String source = owner.post("wallets", "{\"name\":\"Origem\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String destination = destinationOwner.post("wallets", "{\"name\":\"Destino\"}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String sourceCategory = owner.post("wallets/" + source + "/categories",
                "{\"name\":\"Mercado\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        var child = owner.post("wallets/" + source + "/categories/" + sourceCategory + "/subcategories",
                "{\"name\":\"Frutas\"}");
        assertThat(child.statusCode()).as(child.body()).isEqualTo(201);
        owner.csrf();
        var export = owner.post("wallets/" + source + "/category-exports",
                "{\"categoryIds\":[\"" + sourceCategory + "\"]}");
        String token = export.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        String exportId = export.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.patch("wallets/" + source + "/categories/" + sourceCategory,
                "{\"name\":\"Feira\"}", "\"0\"").statusCode()).isEqualTo(200);

        String route = "wallets/" + destination + "/category-imports";
        destinationOwner.csrf();
        String importKey = UUID.randomUUID().toString();
        var first = destinationOwner.post(route, "{\"token\":\"" + token + "\"}",
                null, importKey);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).contains("Mercado", "Frutas", "created").doesNotContain("Feira");
        assertThat(first.body()).doesNotContain(sourceCategory);
        destinationOwner.csrf();
        var replay = destinationOwner.post(route, "{\"token\":\"" + token + "\"}",
                null, importKey);
        assertThat(replay.body()).isEqualTo(first.body());
        destinationOwner.csrf();
        var repeated = destinationOwner.post(route, "{\"token\":\"" + token + "\"}");
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(repeated.body()).contains("existing", "Frutas");
        assertThat(destinationOwner.get("wallets/" + destination + "/categories")
                .body()).contains("Mercado").doesNotContain("Feira");

        owner.csrf();
        assertThat(owner.delete("wallets/" + source + "/category-exports/" + exportId,
                null).statusCode()).isEqualTo(204);
        destinationOwner.csrf();
        assertThat(destinationOwner.post(route, "{\"token\":\"" + token + "\"}")
                .statusCode()).isEqualTo(410);
        assertThat(destinationOwner.get("wallets/" + destination + "/categories")
                .body()).contains("Mercado");

        owner.csrf();
        var expiring = owner.post("wallets/" + source + "/category-exports",
                "{\"categoryIds\":[\"" + sourceCategory + "\"],\"expiresInDays\":1}");
        String expiringId = expiring.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String expiringToken = expiring.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        jdbc.update("update category_export set created_at = now() - interval '3 days', "
                + "expires_at = now() - interval '2 days' where id = ?",
                UUID.fromString(expiringId));
        destinationOwner.csrf();
        assertThat(destinationOwner.post(route, "{\"token\":\"" + expiringToken + "\"}")
                .statusCode()).isEqualTo(410);

        UUID memberId = user();
        Browser member = login(memberId);
        destinationOwner.csrf();
        assertThat(destinationOwner.post("wallets/" + destination + "/members",
                "{\"email\":\"" + memberId + "@example.test\"}", "\"0\"")
                .statusCode()).isEqualTo(201);
        member.csrf();
        assertThat(member.post(route, "{\"token\":\"" + token + "\"}")
                .statusCode()).isEqualTo(403);
    }

    @Test
    void hierarchyMergesExistingCategoryAndAcceptsLegacySnapshot() throws Exception {
        Browser owner = login(user());
        String source = owner.post("wallets", "{\"name\":\"Origem\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String destination = owner.post("wallets", "{\"name\":\"Destino\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String sourceId = owner.post("wallets/" + source + "/categories", "{\"name\":\"Mercado\"}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String sourceChildren = "wallets/" + source + "/categories/" + sourceId + "/subcategories";
        owner.csrf();
        assertThat(owner.post(sourceChildren, "{\"name\":\"Frutas\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        assertThat(owner.post(sourceChildren, "{\"name\":\"Bebidas\"}").statusCode()).isEqualTo(201);
        owner.csrf();
        var export = owner.post("wallets/" + source + "/category-exports", "{\"categoryIds\":[\"" + sourceId + "\"]}");
        String token = export.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        String exportId = export.body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        String targetId = owner.post("wallets/" + destination + "/categories", "{\"name\":\"mercado\"}")
                .body().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        String targetChildren = "wallets/" + destination + "/categories/" + targetId + "/subcategories";
        owner.csrf();
        String archived = owner.post(targetChildren, "{\"name\":\"Frutas\"}").body()
                .replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        owner.csrf();
        assertThat(owner.delete(targetChildren + "/" + archived, "\"0\"").statusCode()).isEqualTo(204);
        owner.csrf();
        var imported = owner.post("wallets/" + destination + "/category-imports", "{\"token\":\"" + token + "\"}");
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(imported.body()).contains("existing", "archived", "Bebidas", targetId);
        assertThat(owner.get(targetChildren).body()).contains("Bebidas").doesNotContain("Frutas");
        jdbc.update("update category_export set snapshot = cast(? as jsonb) where id = ?",
                "[\"Legado\"]", UUID.fromString(exportId));
        owner.csrf();
        var legacy = owner.post("wallets/" + destination + "/category-imports", "{\"token\":\"" + token + "\"}");
        assertThat(legacy.statusCode()).as(legacy.body()).isEqualTo(200);
        assertThat(legacy.body()).contains("Legado", "created");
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
            var request = HttpRequest.newBuilder(base.resolve(path))
                    .header("X-XSRF-TOKEN", csrf);
            if (version != null) {
                request.header("If-Match", version);
            }
            return client.send(request.DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
