package br.com.carteira.accounts;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BankAccountService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    BankAccountService(JdbcTemplate jdbc, WalletAccess access, AuditService audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    AccountView create(UUID actor, UUID walletId, String rawName,
            BigDecimal openingBalance, LocalDate openingDate, boolean confirmed, String rawType) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (!confirmed) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OPENING_NOT_CONFIRMED",
                    "Account opening must be confirmed");
        }
        String name = validateName(rawName);
        String accountType = validateType(rawType == null ? "CHECKING" : rawType);
        BigDecimal balance = openingBalance == null ? new BigDecimal("0.00") : openingBalance;
        if (balance.scale() > 2 || balance.precision() - balance.scale() > 17) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT",
                    "Opening balance must fit BRL with two decimal places");
        }
        LocalDate today = today(walletId);
        LocalDate date = openingDate == null ? today : openingDate;
        if (date.isAfter(today)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OPENING_DATE",
                    "Opening date cannot be in the future");
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into bank_account "
                + "(id, wallet_id, name, opening_balance, opening_date, account_type) "
                + "values (?, ?, ?, ?, ?, ?)", id, walletId, name, balance, date, accountType);
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, 'OPENING', ?, ?, 'ACCOUNT_OPENING', ?, ?)",
                UUID.randomUUID(), walletId, id, balance, date, id, actor);
        audit.record(actor, walletId, "ACCOUNT_OPENED", "bank_account", id, "{}");
        return new AccountView(id, walletId, name, "ACTIVE", balance, date,
                balance, balance.signum() < 0, 0, accountType);
    }

    AccountPage list(UUID actor, UUID walletId, boolean includeArchived, int page, int size) {
        access.requireMember(actor, walletId);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        LocalDate today = today(walletId);
        BigDecimal walletBalance = jdbc.queryForObject("select coalesce(sum(delta), 0) "
                + "from bank_entry where wallet_id = ? and effective_date <= ?",
                BigDecimal.class, walletId, today);
        String where = " from bank_account a where a.wallet_id = ? "
                + "and (? or a.status = 'ACTIVE')";
        Long total = jdbc.queryForObject("select count(*)" + where,
                Long.class, walletId, includeArchived);
        List<AccountView> items = jdbc.query("select a.id, a.wallet_id, a.name, a.status, "
                        + "a.opening_balance, a.opening_date, "
                        + "coalesce((select sum(e.delta) from bank_entry e "
                        + "where e.wallet_id = a.wallet_id and e.account_id = a.id "
                        + "and e.effective_date <= ?), 0), a.version, a.account_type" + where
                        + " order by a.name, a.id limit ? offset ?",
                (rs, row) -> new AccountView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getObject(6, LocalDate.class),
                        rs.getBigDecimal(7), rs.getBigDecimal(7).signum() < 0,
                        rs.getLong(8), rs.getString(9)), today, walletId, includeArchived,
                size, (long) page * size);
        return new AccountPage(items, total == null ? 0 : total, page, size,
                walletBalance == null ? BigDecimal.ZERO : walletBalance);
    }

    AccountView get(UUID actor, UUID walletId, UUID accountId) {
        access.requireMember(actor, walletId);
        LocalDate today = today(walletId);
        List<AccountView> found = jdbc.query("select a.id, a.wallet_id, a.name, a.status, "
                        + "a.opening_balance, a.opening_date, "
                        + "coalesce((select sum(e.delta) from bank_entry e "
                        + "where e.wallet_id = a.wallet_id and e.account_id = a.id "
                        + "and e.effective_date <= ?), 0), a.version, a.account_type "
                        + "from bank_account a where a.wallet_id = ? and a.id = ?",
                (rs, row) -> new AccountView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getObject(6, LocalDate.class),
                        rs.getBigDecimal(7), rs.getBigDecimal(7).signum() < 0,
                        rs.getLong(8), rs.getString(9)), today, walletId, accountId);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                    "Bank account not found");
        }
        return found.getFirst();
    }

    EntryPage entries(UUID actor, UUID walletId, UUID accountId,
            LocalDate from, LocalDate to, int page, int size) {
        get(actor, walletId, accountId);
        if (page < 0 || size < 1 || size > 100 || from != null && to != null
                && from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ENTRY_FILTER",
                    "Use a valid date range, page and size from 1 to 100");
        }
        String where = " from bank_entry where wallet_id = ? and account_id = ? "
                + "and (?::date is null or effective_date >= ?::date) "
                + "and (?::date is null or effective_date <= ?::date)";
        Long total = jdbc.queryForObject("select count(*)" + where,
                Long.class, walletId, accountId, from, from, to, to);
        List<EntryView> items = jdbc.query("select id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id"
                        + where + " order by effective_date, id limit ? offset ?",
                (rs, row) -> new EntryView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3), rs.getBigDecimal(4),
                        rs.getObject(5, LocalDate.class), rs.getString(6),
                        (UUID) rs.getObject(7), (UUID) rs.getObject(8)),
                walletId, accountId, from, from, to, to, size, (long) page * size);
        return new EntryPage(items, total == null ? 0 : total, page, size);
    }

    @Transactional
    AccountView rename(UUID actor, UUID walletId, UUID accountId,
            String rawName, String rawType, String ifMatch) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<AccountState> states = jdbc.query("select version, status from bank_account "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> new AccountState(rs.getLong(1), rs.getString(2)),
                walletId, accountId);
        if (states.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                    "Bank account not found");
        }
        if (!states.getFirst().status().equals("ACTIVE")) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ARCHIVED",
                    "Bank account is archived");
        }
        VersionGuard.check(ifMatch, states.getFirst().version());
        if (rawName == null && rawType == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ACCOUNT", "Provide name or account type");
        }
        String name = rawName == null ? null : validateName(rawName);
        String accountType = rawType == null ? null : validateType(rawType);
        jdbc.update("update bank_account set name = coalesce(?, name), account_type = coalesce(?, account_type), "
                + "version = version + 1 where wallet_id = ? and id = ?", name, accountType, walletId, accountId);
        audit.record(actor, walletId, "ACCOUNT_RENAMED", "bank_account", accountId, "{}");
        return get(actor, walletId, accountId);
    }

    @Transactional
    AdjustmentView adjustBalance(UUID actor, UUID walletId, UUID accountId,
            BigDecimal desired, String rawReason, String ifMatch) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        AccountState state = lockState(walletId, accountId);
        if (!state.status().equals("ACTIVE")) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ARCHIVED", "Bank account is archived");
        }
        VersionGuard.check(ifMatch, state.version());
        if (desired == null || desired.scale() > 2 || desired.precision() - desired.scale() > 17) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT", "Invalid desired balance");
        }
        if (rawReason == null || rawReason.isBlank() || rawReason.trim().length() > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REASON", "Reason must have 1 to 500 characters");
        }
        LocalDate date = today(walletId);
        BigDecimal current = jdbc.queryForObject("select coalesce(sum(delta), 0) from bank_entry "
                + "where wallet_id = ? and account_id = ? and effective_date <= ?", BigDecimal.class,
                walletId, accountId, date);
        BigDecimal delta = desired.subtract(current);
        if (delta.signum() != 0) {
            UUID id = UUID.randomUUID();
            jdbc.update("insert into bank_balance_adjustment (id, wallet_id, account_id, reason) values (?, ?, ?, ?)",
                    id, walletId, accountId, rawReason.trim());
            jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, effective_date, "
                    + "reference_type, reference_id, actor_user_id) values (?, ?, ?, 'ADJUSTMENT', ?, ?, "
                    + "'BALANCE_ADJUSTMENT', ?, ?)", UUID.randomUUID(), walletId, accountId, delta, date, id, actor);
            jdbc.update("update bank_account set version = version + 1 where wallet_id = ? and id = ?",
                    walletId, accountId);
            audit.record(actor, walletId, "ACCOUNT_BALANCE_ADJUSTED", "bank_account", accountId, "{}");
        }
        return new AdjustmentView(delta, desired, state.version() + (delta.signum() == 0 ? 0 : 1));
    }

    @Transactional
    void archive(UUID actor, UUID walletId, UUID accountId, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        AccountState state = lockState(walletId, accountId);
        if (!state.status().equals("ACTIVE")) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ARCHIVED",
                    "Bank account is archived");
        }
        VersionGuard.check(ifMatch, state.version());
        BigDecimal balance = jdbc.queryForObject("select coalesce(sum(delta), 0) "
                        + "from bank_entry where wallet_id = ? and account_id = ? "
                        + "and effective_date <= ?", BigDecimal.class,
                walletId, accountId, today(walletId));
        if (balance != null && balance.signum() != 0) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_BALANCE_NOT_ZERO",
                    "Only zero-balance accounts can be archived");
        }
        jdbc.update("update bank_account set status = 'ARCHIVED', version = version + 1 "
                + "where wallet_id = ? and id = ?", walletId, accountId);
        audit.record(actor, walletId, "ACCOUNT_ARCHIVED", "bank_account", accountId, "{}");
    }

    @Transactional
    AccountView reactivate(UUID actor, UUID walletId, UUID accountId, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        AccountState state = lockState(walletId, accountId);
        if (!state.status().equals("ARCHIVED")) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ACTIVE",
                    "Bank account is already active");
        }
        VersionGuard.check(ifMatch, state.version());
        jdbc.update("update bank_account set status = 'ACTIVE', version = version + 1 "
                + "where wallet_id = ? and id = ?", walletId, accountId);
        audit.record(actor, walletId, "ACCOUNT_REACTIVATED", "bank_account", accountId, "{}");
        return get(actor, walletId, accountId);
    }

    private AccountState lockState(UUID walletId, UUID accountId) {
        List<AccountState> states = jdbc.query("select version, status from bank_account "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> new AccountState(rs.getLong(1), rs.getString(2)),
                walletId, accountId);
        if (states.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                    "Bank account not found");
        }
        return states.getFirst();
    }

    private LocalDate today(UUID walletId) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        return LocalDate.now(clock.withZone(ZoneId.of(zone)));
    }

    private String validateType(String type) {
        if (!List.of("CHECKING", "INVESTMENT", "EMERGENCY_RESERVE").contains(type)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ACCOUNT_TYPE", "Invalid account type");
        }
        return type;
    }

    private String validateName(String rawName) {
        if (rawName == null || rawName.trim().isEmpty() || rawName.trim().length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ACCOUNT_NAME",
                    "Account name must have 1 to 100 characters");
        }
        return rawName.trim();
    }

    record AccountView(UUID id, UUID walletId, String name, String status,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openingBalance,
                       LocalDate openingDate,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentBalance,
                       boolean negativeBalance, long version, String accountType) {
    }

    record AdjustmentView(@JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal adjustment,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal currentBalance, long version) {
    }

    record AccountPage(List<AccountView> items, long total, int page, int size,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal walletBalance) {
    }

    record EntryView(UUID id, UUID accountId, String entryType,
                     @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal delta,
                     LocalDate effectiveDate, String referenceType, UUID referenceId,
                     UUID actorUserId) {
    }

    record EntryPage(List<EntryView> items, long total, int page, int size) {
    }

    private record AccountState(long version, String status) {
    }
}
