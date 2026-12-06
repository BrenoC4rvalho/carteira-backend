package br.com.carteira.wallets;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WalletService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;

    WalletService(JdbcTemplate jdbc, WalletAccess access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    @Transactional
    WalletView create(UUID actor, String rawName, String requestedZone) {
        String name = validateName(rawName);
        String zone = validateZone(requestedZone);
        UUID id = UUID.randomUUID();
        jdbc.update("insert into wallet (id, owner_user_id, name, zone_id) "
                + "values (?, ?, ?, ?)", id, actor, name, zone);
        audit.record(actor, id, "WALLET_CREATED", "wallet", id, "{}");
        return new WalletView(id, actor, name, zone, false, 0);
    }

    WalletView get(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        return jdbc.queryForObject("select id, owner_user_id, name, zone_id, "
                        + "archived_at is not null, version from wallet where id = ?",
                (rs, row) -> new WalletView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getLong(6)), walletId);
    }

    WalletPage list(UUID actor, boolean includeArchived, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        String where = " from wallet w where (w.owner_user_id = ? or exists "
                + "(select 1 from wallet_member m where m.wallet_id = w.id and m.user_id = ?)) "
                + "and (? or w.archived_at is null)";
        Long total = jdbc.queryForObject("select count(*)" + where,
                Long.class, actor, actor, includeArchived);
        List<WalletView> items = jdbc.query("select w.id, w.owner_user_id, w.name, w.zone_id, "
                        + "w.archived_at is not null, w.version" + where
                        + " order by w.id limit ? offset ?",
                (rs, row) -> new WalletView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getLong(6)),
                actor, actor, includeArchived, size, (long) page * size);
        return new WalletPage(items, total == null ? 0 : total, page, size);
    }

    private String validateName(String rawName) {
        String name = rawName.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_NAME",
                    "Wallet name must have 1 to 100 characters");
        }
        return name;
    }

    private String validateZone(String requestedZone) {
        String zone = requestedZone == null ? "America/Sao_Paulo" : requestedZone;
        try {
            return ZoneId.of(zone).getId();
        } catch (DateTimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ZONE",
                    "A valid IANA time zone is required");
        }
    }

    record WalletView(UUID id, UUID ownerId, String name, String zoneId,
                      boolean archived, long version) {
    }

    record WalletPage(List<WalletView> items, long total, int page, int size) {
    }
}
