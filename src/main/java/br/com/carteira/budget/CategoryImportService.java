package br.com.carteira.budget;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CategoryImportService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    CategoryImportService(JdbcTemplate jdbc, WalletAccess access, AuditService audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    ImportView importNames(UUID actor, UUID destinationId, String token) {
        access.requireOwner(actor, destinationId);
        access.requireActive(destinationId);
        if (token == null || token.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EXPORT_TOKEN",
                    "An export token is required");
        }
        List<ExportData> found = jdbc.query("select e.source_wallet_id, e.snapshot::text, "
                        + "e.expires_at, e.revoked_at is not null, w.archived_at is not null "
                        + "from category_export e join wallet w on w.id = e.source_wallet_id "
                        + "where e.token_hash = ?",
                (rs, row) -> new ExportData((UUID) rs.getObject(1), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class), rs.getBoolean(4),
                        rs.getBoolean(5)), CategoryExportService.hash(token));
        if (found.isEmpty()) {
            throw unavailable();
        }
        ExportData export = found.getFirst();
        if (export.revoked() || export.sourceArchived()
                || !export.expiresAt().isAfter(OffsetDateTime.now(clock))) {
            throw unavailable();
        }
        if (export.sourceId().equals(destinationId)) {
            throw new ApiException(HttpStatus.CONFLICT, "SAME_WALLET_IMPORT",
                    "Source and destination wallets must differ");
        }
        JsonNode names;
        try {
            names = JSON.readTree(export.snapshot());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Invalid stored category snapshot", exception);
        }
        // Serialize imports into the same wallet, including a first import of a name.
        jdbc.queryForObject("select version from wallet where id = ? for update",
                Long.class, destinationId);
        List<ImportedCategory> created = new ArrayList<>();
        List<ImportedCategory> ignored = new ArrayList<>();
        List<ImportedSubcategory> subcategories = new ArrayList<>();
        for (JsonNode node : names) {
            String name = node.isTextual() ? node.asText() : node.path("name").asText();
            String key = CategoryService.key(name);
            UUID proposed = UUID.randomUUID();
            List<UUID> inserted = jdbc.query("insert into category "
                            + "(id, wallet_id, name, normalized_name) values (?, ?, ?, ?) "
                            + "on conflict (wallet_id, normalized_name) do nothing returning id",
                    (rs, row) -> (UUID) rs.getObject(1), proposed, destinationId, name, key);
            ImportedCategory category;
            if (!inserted.isEmpty()) {
                category = new ImportedCategory(proposed, name, "created");
                created.add(category);
            } else {
                ImportedCategory existing = jdbc.queryForObject("select id, name, "
                                + "archived_at is not null from category "
                                + "where wallet_id = ? and normalized_name = ?",
                        (rs, row) -> new ImportedCategory((UUID) rs.getObject(1),
                                rs.getString(2), rs.getBoolean(3) ? "archived" : "existing"),
                        destinationId, key);
                ignored.add(existing);
                category = existing;
            }
            if (!category.status().equals("archived")) {
                for (JsonNode child : node.path("subcategories")) {
                    String childName = child.asText();
                    String childKey = CategoryService.key(childName);
                    UUID childId = UUID.randomUUID();
                    List<UUID> childInserted = jdbc.query("insert into subcategory "
                                    + "(id, wallet_id, category_id, name, normalized_name) values (?, ?, ?, ?, ?) "
                                    + "on conflict (wallet_id, category_id, normalized_name) do nothing returning id",
                            (rs, row) -> (UUID) rs.getObject(1), childId, destinationId,
                            category.id(), childName, childKey);
                    if (!childInserted.isEmpty()) {
                        subcategories.add(new ImportedSubcategory(childId, category.id(), childName, "created"));
                    } else {
                        subcategories.add(jdbc.queryForObject("select id, name, archived_at is not null "
                                        + "from subcategory where wallet_id = ? and category_id = ? "
                                        + "and normalized_name = ?",
                                (rs, row) -> new ImportedSubcategory((UUID) rs.getObject(1), category.id(),
                                        rs.getString(2), rs.getBoolean(3) ? "archived" : "existing"),
                                destinationId, category.id(), childKey));
                    }
                }
            }
        }
        audit.record(actor, destinationId, "CATEGORY_IMPORT_COMPLETED", "wallet",
                destinationId, "{}");
        return new ImportView(created, ignored, subcategories);
    }

    private ApiException unavailable() {
        return new ApiException(HttpStatus.GONE, "EXPORT_UNAVAILABLE",
                "Export is invalid, expired, revoked, or its source wallet is archived");
    }

    private record ExportData(UUID sourceId, String snapshot, OffsetDateTime expiresAt,
                              boolean revoked, boolean sourceArchived) {
    }

    record ImportedCategory(UUID id, String name, String status) {
    }

    record ImportedSubcategory(UUID id, UUID categoryId, String name, String status) {
    }

    record ImportView(List<ImportedCategory> created, List<ImportedCategory> ignored,
                      List<ImportedSubcategory> subcategories) {
    }
}
