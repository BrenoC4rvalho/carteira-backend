package br.com.carteira.budget;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CategoryService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;

    CategoryService(JdbcTemplate jdbc, WalletAccess access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    @Transactional
    CategoryView create(UUID actor, UUID walletId, String rawName) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        String name = name(rawName);
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("insert into category (id, wallet_id, name, normalized_name) "
                    + "values (?, ?, ?, ?)", id, walletId, name, key(name));
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_EXISTS",
                    "A category with this normalized name already exists");
        }
        audit.record(actor, walletId, "CATEGORY_CREATED", "category", id, "{}");
        return new CategoryView(id, walletId, name, false, 0);
    }

    CategoryPage list(UUID actor, UUID walletId, boolean includeArchived, int page, int size) {
        access.requireMember(actor, walletId);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        String where = " from category where wallet_id = ? and (? or archived_at is null)";
        Long total = jdbc.queryForObject("select count(*)" + where,
                Long.class, walletId, includeArchived);
        List<CategoryView> items = jdbc.query("select id, wallet_id, name, "
                        + "archived_at, version" + where + " order by normalized_name, id "
                        + "limit ? offset ?",
                (rs, row) -> new CategoryView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class) != null, rs.getLong(5)),
                walletId, includeArchived, size, (long) page * size);
        return new CategoryPage(items, total == null ? 0 : total, page, size);
    }

    @Transactional
    CategoryView rename(UUID actor, UUID walletId, UUID categoryId,
            String rawName, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        long version = lockVersion(walletId, categoryId);
        VersionGuard.check(ifMatch, version);
        String name = name(rawName);
        try {
            jdbc.update("update category set name = ?, normalized_name = ?, "
                    + "version = version + 1 where wallet_id = ? and id = ?",
                    name, key(name), walletId, categoryId);
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_EXISTS",
                    "A category with this normalized name already exists");
        }
        audit.record(actor, walletId, "CATEGORY_RENAMED", "category", categoryId, "{}");
        return read(walletId, categoryId);
    }

    @Transactional
    void archive(UUID actor, UUID walletId, UUID categoryId, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        long version = lockVersion(walletId, categoryId);
        VersionGuard.check(ifMatch, version);
        jdbc.update("update category set archived_at = now(), version = version + 1 "
                + "where wallet_id = ? and id = ?", walletId, categoryId);
        audit.record(actor, walletId, "CATEGORY_ARCHIVED", "category", categoryId, "{}");
    }

    private long lockVersion(UUID walletId, UUID categoryId) {
        List<long[]> rows = jdbc.query("select version, archived_at is not null from category "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> new long[]{rs.getLong(1), rs.getBoolean(2) ? 1 : 0},
                walletId, categoryId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND",
                    "Category not found");
        }
        if (rows.getFirst()[1] == 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_ARCHIVED",
                    "Category is archived");
        }
        return rows.getFirst()[0];
    }

    private CategoryView read(UUID walletId, UUID categoryId) {
        return jdbc.queryForObject("select id, wallet_id, name, archived_at is not null, "
                        + "version from category where wallet_id = ? and id = ?",
                (rs, row) -> new CategoryView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getBoolean(4),
                        rs.getLong(5)), walletId, categoryId);
    }

    static String name(String rawName) {
        if (rawName == null) {
            throw invalidName();
        }
        String normalized = Normalizer.normalize(rawName.trim(), Normalizer.Form.NFC);
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw invalidName();
        }
        return normalized;
    }

    static String key(String name) {
        return Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    private static ApiException invalidName() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY_NAME",
                "Category name must have 1 to 100 characters after trimming");
    }

    record CategoryView(UUID id, UUID walletId, String name, boolean archived, long version) {
    }

    record CategoryPage(List<CategoryView> items, long total, int page, int size) {
    }
}
