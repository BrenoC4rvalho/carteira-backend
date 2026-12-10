package br.com.carteira.budget;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CategoryExportService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    CategoryExportService(JdbcTemplate jdbc, WalletAccess access,
            AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    ExportView create(UUID actor, UUID walletId, List<UUID> ids, Integer requestedDays) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        int days = requestedDays == null ? 7 : requestedDays;
        if (days < 1 || days > 30 || ids == null || ids.isEmpty()
                || ids.size() != new HashSet<>(ids).size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EXPORT",
                    "Select unique active categories and 1 to 30 days of validity");
        }
        List<SnapshotCategory> names = jdbc.query("select id, name from category where wallet_id = ? "
                        + "and archived_at is null and id = any(?) order by normalized_name",
                (rs, row) -> new SnapshotCategory(rs.getString(2), jdbc.query(
                        "select name from subcategory where wallet_id = ? and category_id = ? "
                                + "and archived_at is null order by normalized_name",
                        (child, index) -> child.getString(1), walletId, rs.getObject(1))),
                walletId, ids.toArray(UUID[]::new));
        if (names.size() != ids.size()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "CATEGORY_UNAVAILABLE", "Every selected category must be active in the source wallet");
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        UUID id = UUID.randomUUID();
        OffsetDateTime created = OffsetDateTime.now(clock);
        OffsetDateTime expires = created.plusDays(days);
        try {
            String snapshot = JSON.writeValueAsString(names);
            jdbc.update("insert into category_export (id, source_wallet_id, author_user_id, "
                    + "token_hash, snapshot, created_at, expires_at) "
                    + "values (?, ?, ?, ?, cast(? as jsonb), ?, ?)", id, walletId, actor,
                    hash(token), snapshot, created, expires);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode category names", exception);
        }
        audit.record(actor, walletId, "CATEGORY_EXPORT_CREATED", "category_export", id, "{}");
        return new ExportView(id, walletId, token, expires);
    }

    @Transactional
    void revoke(UUID actor, UUID walletId, UUID exportId) {
        access.requireOwner(actor, walletId);
        int updated = jdbc.update("update category_export set revoked_at = ? "
                        + "where id = ? and source_wallet_id = ? and revoked_at is null",
                OffsetDateTime.now(clock), exportId, walletId);
        if (updated == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "EXPORT_NOT_FOUND",
                    "Active export not found");
        }
        audit.record(actor, walletId, "CATEGORY_EXPORT_REVOKED",
                "category_export", exportId, "{}");
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    record SnapshotCategory(String name, List<String> subcategories) {
    }

    record ExportView(UUID id, UUID sourceWalletId, String token,
                      OffsetDateTime expiresAt) {
    }
}
