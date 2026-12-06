package br.com.carteira.budget;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SubcategoryService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;

    SubcategoryService(JdbcTemplate jdbc, WalletAccess access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    @Transactional
    View create(UUID actor, UUID walletId, UUID categoryId, String rawName) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        requireCategory(walletId, categoryId, true);
        String name = CategoryService.name(rawName);
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("insert into subcategory (id, wallet_id, category_id, name, "
                    + "normalized_name) values (?, ?, ?, ?, ?)", id, walletId,
                    categoryId, name, CategoryService.key(name));
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "SUBCATEGORY_EXISTS",
                    "A subcategory with this normalized name already exists");
        }
        audit.record(actor, walletId, "SUBCATEGORY_CREATED", "subcategory", id, "{}");
        return new View(id, walletId, categoryId, name, false, 0);
    }

    Page list(UUID actor, UUID walletId, UUID categoryId, boolean includeArchived,
            int page, int size) {
        access.requireMember(actor, walletId);
        requireCategory(walletId, categoryId, false);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        String where = " from subcategory where wallet_id = ? and category_id = ? "
                + "and (? or archived_at is null)";
        Long total = jdbc.queryForObject("select count(*)" + where,
                Long.class, walletId, categoryId, includeArchived);
        List<View> items = jdbc.query("select id, wallet_id, category_id, name, "
                        + "archived_at is not null, version" + where
                        + " order by normalized_name, id limit ? offset ?",
                (rs, row) -> new View((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                        (UUID) rs.getObject(3), rs.getString(4), rs.getBoolean(5),
                        rs.getLong(6)), walletId, categoryId, includeArchived,
                size, (long) page * size);
        return new Page(items, total == null ? 0 : total, page, size);
    }

    @Transactional
    View rename(UUID actor, UUID walletId, UUID categoryId, UUID subcategoryId,
            String rawName, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        requireCategory(walletId, categoryId, true);
        long version = lockVersion(walletId, categoryId, subcategoryId);
        VersionGuard.check(ifMatch, version);
        String name = CategoryService.name(rawName);
        try {
            jdbc.update("update subcategory set name = ?, normalized_name = ?, "
                    + "version = version + 1 where wallet_id = ? and category_id = ? "
                    + "and id = ?", name, CategoryService.key(name),
                    walletId, categoryId, subcategoryId);
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "SUBCATEGORY_EXISTS",
                    "A subcategory with this normalized name already exists");
        }
        audit.record(actor, walletId, "SUBCATEGORY_RENAMED", "subcategory",
                subcategoryId, "{}");
        return read(walletId, categoryId, subcategoryId);
    }

    @Transactional
    void archive(UUID actor, UUID walletId, UUID categoryId, UUID subcategoryId,
            String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        requireCategory(walletId, categoryId, true);
        long version = lockVersion(walletId, categoryId, subcategoryId);
        VersionGuard.check(ifMatch, version);
        jdbc.update("update subcategory set archived_at = now(), version = version + 1 "
                + "where wallet_id = ? and category_id = ? and id = ?",
                walletId, categoryId, subcategoryId);
        audit.record(actor, walletId, "SUBCATEGORY_ARCHIVED", "subcategory",
                subcategoryId, "{}");
    }

    private long lockVersion(UUID walletId, UUID categoryId, UUID subcategoryId) {
        List<long[]> rows = jdbc.query("select version, archived_at is not null from "
                        + "subcategory where wallet_id = ? and category_id = ? and id = ? "
                        + "for update",
                (rs, row) -> new long[]{rs.getLong(1), rs.getBoolean(2) ? 1 : 0},
                walletId, categoryId, subcategoryId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SUBCATEGORY_NOT_FOUND",
                    "Subcategory not found");
        }
        if (rows.getFirst()[1] == 1) {
            throw new ApiException(HttpStatus.CONFLICT, "SUBCATEGORY_ARCHIVED",
                    "Subcategory is archived");
        }
        return rows.getFirst()[0];
    }

    private View read(UUID walletId, UUID categoryId, UUID subcategoryId) {
        return jdbc.queryForObject("select id, wallet_id, category_id, name, "
                        + "archived_at is not null, version from subcategory "
                        + "where wallet_id = ? and category_id = ? and id = ?",
                (rs, row) -> new View((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                        (UUID) rs.getObject(3), rs.getString(4), rs.getBoolean(5),
                        rs.getLong(6)), walletId, categoryId, subcategoryId);
    }

    private void requireCategory(UUID walletId, UUID categoryId, boolean requireActive) {
        List<Boolean> archived = jdbc.query("select archived_at is not null from category "
                        + "where wallet_id = ? and id = ?",
                (rs, row) -> rs.getBoolean(1), walletId, categoryId);
        if (archived.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND",
                    "Category not found");
        }
        if (requireActive && archived.getFirst()) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_ARCHIVED",
                    "Category is archived");
        }
    }

    record View(UUID id, UUID walletId, UUID categoryId, String name,
                boolean archived, long version) {
    }

    record Page(List<View> items, long total, int page, int size) {
    }
}
