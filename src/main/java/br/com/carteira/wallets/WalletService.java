package br.com.carteira.wallets;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WalletService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    WalletService(JdbcTemplate jdbc, WalletAccess access, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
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

    @Transactional
    MemberView addMember(UUID actor, UUID walletId, String rawEmail, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        Long version = jdbc.queryForObject("select version from wallet where id = ? for update",
                Long.class, walletId);
        VersionGuard.check(ifMatch, version == null ? -1 : version);
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        List<UUID> ids = jdbc.query("select id from app_user where email = ?",
                (rs, row) -> (UUID) rs.getObject(1), email);
        if (ids.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "USER_NOT_FOUND",
                    "Only a registered user can be added");
        }
        UUID userId = ids.getFirst();
        UUID ownerId = jdbc.queryForObject("select owner_user_id from wallet where id = ?",
                UUID.class, walletId);
        if (userId.equals(ownerId)) {
            throw new ApiException(HttpStatus.CONFLICT, "OWNER_ALREADY_MEMBER",
                    "The owner already has access");
        }
        OffsetDateTime joined = OffsetDateTime.now(clock);
        try {
            jdbc.update("insert into wallet_member (wallet_id, user_id, joined_at) "
                    + "values (?, ?, ?)", walletId, userId, joined);
        } catch (DuplicateKeyException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "MEMBER_EXISTS",
                    "User is already a member");
        }
        jdbc.update("update wallet set version = version + 1 where id = ?", walletId);
        audit.record(actor, walletId, "MEMBER_ADDED", "user", userId, "{}");
        return new MemberView(userId, email, joined, jdbc.queryForObject(
                "select name from app_user where id = ?", String.class, userId), "MEMBER");
    }

    MemberPage listMembers(UUID actor, UUID walletId, int page, int size) {
        access.requireMember(actor, walletId);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        Long total = jdbc.queryForObject("select count(*) + 1 from wallet_member "
                + "where wallet_id = ?", Long.class, walletId);
        List<MemberView> items = jdbc.query("select u.id, u.email, x.joined_at, u.name, x.role from ("
                        + "select owner_user_id as user_id, null::timestamptz as joined_at, 'OWNER' as role "
                        + "from wallet where id = ? union all select user_id, joined_at, 'MEMBER' "
                        + "from wallet_member where wallet_id = ?) x join app_user u on u.id = x.user_id "
                        + "order by u.id limit ? offset ?",
                (rs, row) -> new MemberView((UUID) rs.getObject(1), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class), rs.getString(4), rs.getString(5)),
                walletId, walletId, size, (long) page * size);
        return new MemberPage(items, total == null ? 0 : total, page, size);
    }

    @Transactional
    WalletView transferOwnership(UUID actor, UUID walletId, UUID recipient, String ifMatch) {
        access.requireOwner(actor, walletId);
        VersionGuard.check(ifMatch, lockVersion(walletId));
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        int removed = jdbc.update("delete from wallet_member where wallet_id = ? and user_id = ?", walletId, recipient);
        if (removed != 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "MEMBER_NOT_FOUND", "Recipient must be a member");
        }
        jdbc.update("insert into wallet_member (wallet_id, user_id, joined_at) values (?, ?, ?)",
                walletId, actor, OffsetDateTime.now(clock));
        jdbc.update("update wallet set owner_user_id = ?, version = version + 1 where id = ?", recipient, walletId);
        audit.record(actor, walletId, "OWNERSHIP_TRANSFERRED", "user", recipient, "{}");
        return get(actor, walletId);
    }

    @Transactional
    WalletView rename(UUID actor, UUID walletId, String rawName, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        VersionGuard.check(ifMatch, lockVersion(walletId));
        access.requireOwner(actor, walletId);
        String name = validateName(rawName);
        jdbc.update("update wallet set name = ?, version = version + 1 where id = ?",
                name, walletId);
        audit.record(actor, walletId, "WALLET_RENAMED", "wallet", walletId, "{}");
        return get(actor, walletId);
    }

    @Transactional
    void removeMember(UUID actor, UUID walletId, UUID userId, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        VersionGuard.check(ifMatch, lockVersion(walletId));
        access.requireOwner(actor, walletId);
        UUID ownerId = jdbc.queryForObject("select owner_user_id from wallet where id = ?",
                UUID.class, walletId);
        if (userId.equals(ownerId)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OWNER_CANNOT_BE_REMOVED",
                    "The wallet owner cannot be removed");
        }
        int removed = jdbc.update("delete from wallet_member where wallet_id = ? and user_id = ?",
                walletId, userId);
        if (removed == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND",
                    "Member not found");
        }
        jdbc.update("update wallet set version = version + 1 where id = ?", walletId);
        audit.record(actor, walletId, "MEMBER_REMOVED", "user", userId, "{}");
    }

    @Transactional
    void archive(UUID actor, UUID walletId, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        VersionGuard.check(ifMatch, lockVersion(walletId));
        access.requireOwner(actor, walletId);
        jdbc.update("update wallet set archived_at = ?, version = version + 1 where id = ?",
                OffsetDateTime.now(clock), walletId);
        audit.record(actor, walletId, "WALLET_ARCHIVED", "wallet", walletId, "{}");
    }

    private long lockVersion(UUID walletId) {
        Long version = jdbc.queryForObject("select version from wallet where id = ? for update",
                Long.class, walletId);
        return version == null ? -1 : version;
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

    record MemberView(UUID userId, String email, OffsetDateTime joinedAt, String name, String role) {
    }

    record MemberPage(List<MemberView> items, long total, int page, int size) {
    }
}
