package br.com.carteira.transactions;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.accounts.BankAccountAccess;
import br.com.carteira.accounts.BankJournal;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CashTransactionService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classifications;
    private final BankAccountAccess accounts;
    private final BankJournal journal;
    private final AuditService audit;
    private final Clock clock;

    CashTransactionService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classifications, BankAccountAccess accounts,
            BankJournal journal,
            AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.classifications = classifications;
        this.accounts = accounts;
        this.journal = journal;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    View create(UUID actor, UUID walletId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        validate(input);
        classifications.validate(walletId, input.type(), input.goalCode(),
                input.categoryId(), input.subcategoryId());
        if (input.suggestedAccountId() != null) {
            accounts.requireActive(walletId, input.suggestedAccountId());
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into cash_transaction (id, wallet_id, description, kind, "
                        + "amount, planned_date, suggested_account_id, goal_code, category_id, "
                        + "subcategory_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, walletId, input.description().trim(), input.type(), input.amount(),
                input.plannedDate(), input.suggestedAccountId(), input.goalCode(),
                input.categoryId(), input.subcategoryId());
        BigDecimal settled = BigDecimal.ZERO.setScale(2);
        LocalDate lastDate = null;
        if (input.initialSettlement() != null) {
            InitialSettlement initial = input.initialSettlement();
            if (initial.accountId() == null || initial.amount() == null
                    || initial.amount().signum() <= 0 || initial.amount().scale() > 2
                    || initial.amount().compareTo(input.amount()) > 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_SETTLEMENT_AMOUNT",
                        "Initial settlement must be positive and not exceed the transaction");
            }
            UUID settlementId = UUID.randomUUID();
            journal.postSettlement(actor, walletId, initial.accountId(), settlementId,
                    initial.amount(), initial.effectiveDate(), "INCOME".equals(input.type()));
            jdbc.update("insert into cash_settlement (id, wallet_id, transaction_id, "
                            + "account_id, amount, effective_date, actor_user_id) "
                            + "values (?, ?, ?, ?, ?, ?, ?)", settlementId, walletId, id,
                    initial.accountId(), initial.amount(), initial.effectiveDate(), actor);
            settled = initial.amount();
            lastDate = initial.effectiveDate();
        }
        audit.record(actor, walletId, "TRANSACTION_CREATED", "cash_transaction", id, "{}");
        BigDecimal remaining = input.amount().subtract(settled);
        String status = remaining.signum() == 0 ? "SETTLED"
                : settled.signum() > 0 ? "PARTIAL" : "PENDING";
        return new View(id, walletId, input.description().trim(), input.type(),
                input.amount(), input.plannedDate(), input.suggestedAccountId(),
                input.goalCode(), input.categoryId(), input.subcategoryId(),
                status, settled, remaining,
                remaining.signum() > 0 && input.plannedDate().isBefore(today(walletId)),
                remaining.signum() == 0 && lastDate != null
                        && lastDate.isAfter(input.plannedDate()),
                lastDate, remaining.signum() == 0 ? lastDate : null, 0, null, null, null, null);
    }

    Page list(UUID actor, UUID walletId, LocalDate plannedFrom, LocalDate plannedTo,
            String type, String status, UUID suggestedAccountId, int page, int size) {
        access.requireMember(actor, walletId);
        if (page < 0 || size < 1 || size > 100 || plannedFrom != null
                && plannedTo != null && plannedFrom.isAfter(plannedTo)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER",
                    "Invalid pagination or planned date range");
        }
        if (type != null && !type.equals("INCOME") && !type.equals("EXPENSE")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TYPE", "Unknown transaction type");
        }
        if (status != null && !List.of("PENDING", "PARTIAL", "SETTLED", "CANCELLED")
                .contains(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS",
                    "Unknown transaction status");
        }
        String where = " from cash_transaction t left join lateral "
                + "(select coalesce(sum(s.amount), 0) settled, "
                + "max(s.effective_date) last_date from cash_settlement s "
                + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                + "and s.reversed_at is null) agg on true where t.wallet_id = ? "
                + "and (?::date is null or t.planned_date >= ?::date) "
                + "and (?::date is null or t.planned_date <= ?::date) "
                + "and (?::text is null or t.kind = ?::text) "
                + "and (?::uuid is null or t.suggested_account_id = ?::uuid) "
                + "and (?::text is null or case "
                + "when t.cancelled_at is not null then 'CANCELLED' "
                + "when agg.settled = t.amount then 'SETTLED' "
                + "when agg.settled > 0 then 'PARTIAL' else 'PENDING' "
                + "end = ?::text)";
        Object[] args = {walletId, plannedFrom, plannedFrom, plannedTo, plannedTo,
                type, type, suggestedAccountId, suggestedAccountId, status, status};
        Long total = jdbc.queryForObject("select count(*)" + where, Long.class, args);
        Object[] pageArgs = {walletId, plannedFrom, plannedFrom, plannedTo, plannedTo,
                type, type, suggestedAccountId, suggestedAccountId, status, status,
                size, (long) page * size};
        LocalDate today = today(walletId);
        List<View> items = jdbc.query("select t.id, t.wallet_id, t.description, t.kind, "
                        + "t.amount, t.planned_date, t.suggested_account_id, t.goal_code, "
                        + "t.category_id, t.subcategory_id, t.version, "
                        + "agg.settled, agg.last_date, t.cancelled_at is not null, t.reversal_of_id, t.series_id, t.occurrence_index, "
                        + "(select case when s.mode = 'INSTALLMENTS' then s.occurrence_count end "
                        + "from transaction_series s where s.wallet_id = t.wallet_id and s.id = t.series_id)" + where
                        + " order by t.planned_date, t.id limit ? offset ?",
                (rs, row) -> map(rs, today), pageArgs);
        return new Page(items, total == null ? 0 : total, page, size);
    }

    View get(UUID actor, UUID walletId, UUID transactionId) {
        access.requireMember(actor, walletId);
        LocalDate today = today(walletId);
        List<View> found = jdbc.query("select t.id, t.wallet_id, t.description, t.kind, "
                        + "t.amount, t.planned_date, t.suggested_account_id, t.goal_code, "
                        + "t.category_id, t.subcategory_id, t.version, "
                        + "agg.settled, agg.last_date, t.cancelled_at is not null, t.reversal_of_id, t.series_id, t.occurrence_index, "
                        + "(select case when s.mode = 'INSTALLMENTS' then s.occurrence_count end "
                        + "from transaction_series s where s.wallet_id = t.wallet_id and s.id = t.series_id) "
                        + "from cash_transaction t left join lateral "
                        + "(select coalesce(sum(s.amount), 0) settled, "
                        + "max(s.effective_date) last_date from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                        + "and s.reversed_at is null) agg on true "
                        + "where t.wallet_id = ? and t.id = ?",
                (rs, row) -> map(rs, today), walletId, transactionId);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                    "Transaction not found");
        }
        return found.getFirst();
    }

    @Transactional
    View reverseTransaction(UUID actor, UUID walletId, UUID transactionId, LocalDate reversalDate) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> locked = jdbc.query("select id from cash_transaction where wallet_id = ? and id = ? "
                        + "and cancelled_at is null for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, transactionId);
        if (locked.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "Transaction not found");
        }
        View original = get(actor, walletId, transactionId);
        if (!original.status().equals("SETTLED")) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSACTION_NOT_SETTLED", "Transaction must be settled");
        }
        Integer previous = jdbc.queryForObject("select count(*) from cash_transaction "
                + "where wallet_id = ? and reversal_of_id = ?", Integer.class, walletId, transactionId);
        if (previous != null && previous > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSACTION_ALREADY_REVERSED", "Transaction already reversed");
        }
        if (reversalDate == null || reversalDate.isBefore(original.lastSettlementDate())
                || reversalDate.isAfter(today(walletId))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_REVERSAL_DATE", "Invalid reversal date");
        }
        String opposite = original.type().equals("INCOME") ? "EXPENSE" : "INCOME";
        UUID id = UUID.randomUUID();
        UUID category = original.categoryId();
        UUID subcategory = original.subcategoryId();
        if (category != null) {
            try {
                classifications.validate(walletId, "INCOME", null, category, subcategory);
            } catch (ApiException exception) {
                category = null;
                subcategory = null;
            }
        }
        jdbc.update("insert into cash_transaction (id, wallet_id, description, kind, amount, planned_date, "
                        + "reversal_of_id, goal_code, category_id, subcategory_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, walletId, "Estorno - " + original.description(), opposite, original.amount(), reversalDate,
                transactionId, original.goalCode(), category, subcategory);
        List<SettlementView> settlements = jdbc.query("select id, transaction_id, account_id, amount, effective_date, "
                        + "false, null::date from cash_settlement where wallet_id = ? and transaction_id = ? "
                        + "and reversed_at is null order by account_id, id",
                (rs, row) -> new SettlementView((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                        (UUID) rs.getObject(3), rs.getBigDecimal(4), rs.getObject(5, LocalDate.class), false, null),
                walletId, transactionId);
        for (SettlementView settlement : settlements) {
            UUID settlementId = UUID.randomUUID();
            journal.postSettlement(actor, walletId, settlement.accountId(), settlementId, settlement.amount(),
                    reversalDate, opposite.equals("INCOME"));
            jdbc.update("insert into cash_settlement (id, wallet_id, transaction_id, account_id, amount, "
                    + "effective_date, actor_user_id) values (?, ?, ?, ?, ?, ?, ?)", settlementId,
                    walletId, id, settlement.accountId(), settlement.amount(), reversalDate, actor);
        }
        audit.record(actor, walletId, "TRANSACTION_REVERSED", "cash_transaction", id, "{}");
        return get(actor, walletId, id);
    }

    @Transactional
    SettlementView settle(UUID actor, UUID walletId, UUID transactionId,
            UUID accountId, BigDecimal amount, LocalDate effectiveDate) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<String> states = jdbc.query("select kind from cash_transaction "
                        + "where wallet_id = ? and id = ? and cancelled_at is null for update",
                (rs, row) -> rs.getString(1), walletId, transactionId);
        if (states.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                    "Active transaction not found");
        }
        View current = get(actor, walletId, transactionId);
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
                || amount.compareTo(current.remainingAmount()) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_SETTLEMENT_AMOUNT", "Settlement exceeds remaining amount");
        }
        if (accountId == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "ACCOUNT_UNAVAILABLE", "Choose an active account in this wallet");
        }
        UUID settlementId = UUID.randomUUID();
        journal.postSettlement(actor, walletId, accountId, settlementId, amount,
                effectiveDate, states.getFirst().equals("INCOME"));
        jdbc.update("insert into cash_settlement (id, wallet_id, transaction_id, "
                        + "account_id, amount, effective_date, actor_user_id) "
                        + "values (?, ?, ?, ?, ?, ?, ?)", settlementId, walletId,
                transactionId, accountId, amount, effectiveDate, actor);
        jdbc.update("update cash_transaction set version = version + 1 "
                + "where wallet_id = ? and id = ?", walletId, transactionId);
        audit.record(actor, walletId, "TRANSACTION_SETTLED", "cash_settlement",
                settlementId, "{}");
        return new SettlementView(settlementId, transactionId, accountId, amount,
                effectiveDate, false, null);
    }

    @Transactional
    SettlementView reverse(UUID actor, UUID walletId, UUID transactionId,
            UUID settlementId, LocalDate reversalDate) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<String> types = jdbc.query("select kind from cash_transaction "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> rs.getString(1), walletId, transactionId);
        if (types.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                    "Transaction not found");
        }
        List<SettlementView> found = jdbc.query("select id, transaction_id, account_id, "
                        + "amount, effective_date, reversed_at is not null, reversal_date "
                        + "from cash_settlement where wallet_id = ? and transaction_id = ? "
                        + "and id = ? for update",
                (rs, row) -> new SettlementView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        rs.getBigDecimal(4), rs.getObject(5, LocalDate.class),
                        rs.getBoolean(6), rs.getObject(7, LocalDate.class)),
                walletId, transactionId, settlementId);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SETTLEMENT_NOT_FOUND",
                    "Settlement not found");
        }
        SettlementView original = found.getFirst();
        if (original.reversed()) {
            throw new ApiException(HttpStatus.CONFLICT, "SETTLEMENT_ALREADY_REVERSED",
                    "Settlement was already reversed");
        }
        journal.reverseSettlement(actor, walletId, original.accountId(), settlementId,
                original.amount(), original.effectiveDate(), reversalDate,
                types.getFirst().equals("INCOME"));
        jdbc.update("update cash_settlement set reversed_at = now(), reversal_date = ? "
                + "where wallet_id = ? and id = ?", reversalDate, walletId, settlementId);
        jdbc.update("update cash_transaction set version = version + 1 "
                + "where wallet_id = ? and id = ?", walletId, transactionId);
        audit.record(actor, walletId, "SETTLEMENT_REVERSED", "cash_settlement",
                settlementId, "{}");
        return new SettlementView(settlementId, transactionId, original.accountId(),
                original.amount(), original.effectiveDate(), true, reversalDate);
    }

    @Transactional
    View edit(UUID actor, UUID walletId, UUID transactionId,
            Map<String, Object> changes, String ifMatch) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (changes == null || changes.isEmpty() || !Set.of("description", "plannedDate",
                "suggestedAccountId", "goalCode", "categoryId", "subcategoryId",
                "amount", "settlementCorrection")
                .containsAll(changes.keySet())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Unsupported transaction edit fields");
        }
        List<Long> versions = jdbc.query("select version from cash_transaction "
                        + "where wallet_id = ? and id = ? and cancelled_at is null for update",
                (rs, row) -> rs.getLong(1), walletId, transactionId);
        if (versions.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                    "Active transaction not found");
        }
        VersionGuard.check(ifMatch, versions.getFirst());
        View current = get(actor, walletId, transactionId);
        String description = changes.containsKey("description")
                ? string(changes.get("description")) : current.description();
        LocalDate planned = changes.containsKey("plannedDate")
                ? date(changes.get("plannedDate")) : current.plannedDate();
        UUID suggested = changes.containsKey("suggestedAccountId")
                ? uuid(changes.get("suggestedAccountId")) : current.suggestedAccountId();
        String goal = changes.containsKey("goalCode")
                ? string(changes.get("goalCode")) : current.goalCode();
        UUID category = changes.containsKey("categoryId")
                ? uuid(changes.get("categoryId")) : current.categoryId();
        UUID subcategory = changes.containsKey("subcategoryId")
                ? uuid(changes.get("subcategoryId")) : current.subcategoryId();
        BigDecimal amount = changes.containsKey("amount")
                ? decimal(changes.get("amount")) : current.amount();
        Correction correction = changes.containsKey("settlementCorrection")
                ? correction(changes.get("settlementCorrection")) : null;
        validate(new Input(description, current.type(), amount, planned,
                suggested, goal, category, subcategory, null));
        if (changes.containsKey("goalCode") || changes.containsKey("categoryId")
                || changes.containsKey("subcategoryId")) {
            if (current.reversalOfId() != null && goal == null && "EXPENSE".equals(current.type())) {
                classifications.validate(walletId, "INCOME", null, category, subcategory);
            } else {
                classifications.validate(walletId, current.type(), goal, category, subcategory);
            }
        }
        if (changes.containsKey("suggestedAccountId") && suggested != null) {
            accounts.requireActive(walletId, suggested);
        }
        BigDecimal activeTotal = current.settledAmount();
        SettlementView original = null;
        if (correction != null) {
            List<SettlementView> found = jdbc.query("select id, transaction_id, account_id, "
                            + "amount, effective_date, false, null::date "
                            + "from cash_settlement where wallet_id = ? and transaction_id = ? "
                            + "and id = ? and reversed_at is null for update",
                    (rs, row) -> new SettlementView((UUID) rs.getObject(1),
                            (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                            rs.getBigDecimal(4), rs.getObject(5, LocalDate.class), false, null),
                    walletId, transactionId, correction.settlementId());
            if (found.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "SETTLEMENT_NOT_FOUND",
                        "Active settlement not found");
            }
            original = found.getFirst();
            if (correction.accountId() == null || correction.amount() == null
                    || correction.amount().signum() <= 0
                    || correction.amount().scale() > 2) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_SETTLEMENT_AMOUNT", "Corrected settlement must be positive");
            }
            activeTotal = activeTotal.subtract(original.amount()).add(correction.amount());
        }
        if (activeTotal.compareTo(amount) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "SETTLEMENTS_EXCEED_AMOUNT", "Active settlements exceed the final amount");
        }
        if (correction != null) {
            journal.reverseSettlement(actor, walletId, original.accountId(), original.id(),
                    original.amount(), original.effectiveDate(), original.effectiveDate(),
                    current.type().equals("INCOME"));
            UUID replacementId = UUID.randomUUID();
            journal.postSettlement(actor, walletId, correction.accountId(), replacementId,
                    correction.amount(), correction.effectiveDate(),
                    current.type().equals("INCOME"));
            jdbc.update("update cash_settlement set reversed_at = now(), reversal_date = ? "
                    + "where wallet_id = ? and id = ?", original.effectiveDate(),
                    walletId, original.id());
            jdbc.update("insert into cash_settlement (id, wallet_id, transaction_id, "
                            + "account_id, amount, effective_date, actor_user_id, "
                            + "replacement_for_id) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    replacementId, walletId, transactionId, correction.accountId(),
                    correction.amount(), correction.effectiveDate(), actor, original.id());
        }
        jdbc.update("update cash_transaction set description = ?, amount = ?, planned_date = ?, "
                        + "suggested_account_id = ?, goal_code = ?, category_id = ?, "
                        + "subcategory_id = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?", description.trim(), amount, planned,
                suggested, goal, category, subcategory, walletId, transactionId);
        audit.record(actor, walletId, "TRANSACTION_EDITED", "cash_transaction",
                transactionId, "{}");
        return get(actor, walletId, transactionId);
    }

    @Transactional
    void cancel(UUID actor, UUID walletId, UUID transactionId,
            LocalDate cancellationDate, String ifMatch) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<CancellationState> states = jdbc.query("select version, kind, "
                        + "cancelled_at is not null from cash_transaction "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> new CancellationState(rs.getLong(1), rs.getString(2),
                        rs.getBoolean(3)), walletId, transactionId);
        if (states.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND",
                    "Transaction not found");
        }
        CancellationState state = states.getFirst();
        if (state.cancelled()) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSACTION_CANCELLED",
                    "Transaction is already cancelled");
        }
        VersionGuard.check(ifMatch, state.version());
        if (cancellationDate == null || cancellationDate.isAfter(today(walletId))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_CANCELLATION_DATE", "Cancellation date must not be in the future");
        }
        List<SettlementView> active = jdbc.query("select id, transaction_id, account_id, "
                        + "amount, effective_date, false, null::date "
                        + "from cash_settlement where wallet_id = ? and transaction_id = ? "
                        + "and reversed_at is null order by id for update",
                (rs, row) -> new SettlementView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        rs.getBigDecimal(4), rs.getObject(5, LocalDate.class), false, null),
                walletId, transactionId);
        for (SettlementView settlement : active) {
            journal.reverseSettlement(actor, walletId, settlement.accountId(),
                    settlement.id(), settlement.amount(), settlement.effectiveDate(),
                    cancellationDate, state.type().equals("INCOME"));
            jdbc.update("update cash_settlement set reversed_at = now(), reversal_date = ? "
                    + "where wallet_id = ? and id = ?", cancellationDate,
                    walletId, settlement.id());
        }
        jdbc.update("update cash_transaction set cancelled_at = now(), "
                        + "cancellation_date = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?", cancellationDate,
                walletId, transactionId);
        audit.record(actor, walletId, "TRANSACTION_CANCELLED", "cash_transaction",
                transactionId, "{}");
    }

    private String string(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Edited fields must have the documented types");
        }
        return text;
    }

    private UUID uuid(Object value) {
        String text = string(value);
        try {
            return text == null ? null : UUID.fromString(text);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Invalid UUID in edit request");
        }
    }

    private LocalDate date(Object value) {
        String text = string(value);
        try {
            return text == null ? null : LocalDate.parse(text);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Invalid planned date in edit request");
        }
    }

    private BigDecimal decimal(Object value) {
        try {
            return value == null ? null : new BigDecimal(string(value));
        } catch (NumberFormatException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Invalid decimal amount in edit request");
        }
    }

    private Correction correction(Object value) {
        if (!(value instanceof Map<?, ?> fields)
                || !fields.keySet().equals(Set.of("settlementId", "accountId",
                        "amount", "effectiveDate"))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EDIT",
                    "Settlement correction requires four fields");
        }
        return new Correction(uuid(fields.get("settlementId")),
                uuid(fields.get("accountId")), decimal(fields.get("amount")),
                date(fields.get("effectiveDate")));
    }

    private View map(ResultSet rs, LocalDate today) throws SQLException {
        BigDecimal amount = rs.getBigDecimal(5);
        BigDecimal settled = rs.getBigDecimal(12);
        BigDecimal remaining = rs.getBoolean(14) ? BigDecimal.ZERO.setScale(2)
                : amount.subtract(settled);
        LocalDate planned = rs.getObject(6, LocalDate.class);
        LocalDate last = rs.getObject(13, LocalDate.class);
        String state = rs.getBoolean(14) ? "CANCELLED"
                : remaining.signum() == 0 ? "SETTLED"
                : settled.signum() > 0 ? "PARTIAL" : "PENDING";
        return new View((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                rs.getString(3), rs.getString(4), amount, planned,
                (UUID) rs.getObject(7), rs.getString(8),
                (UUID) rs.getObject(9), (UUID) rs.getObject(10), state,
                settled, remaining, remaining.signum() > 0 && planned.isBefore(today),
                remaining.signum() == 0 && last != null && last.isAfter(planned),
                last, remaining.signum() == 0 ? last : null, rs.getLong(11), (UUID) rs.getObject(15), (UUID) rs.getObject(16),
                (Integer) rs.getObject(17), (Integer) rs.getObject(18));
    }

    private void validate(Input input) {
        if (input.description() == null || input.description().trim().isEmpty()
                || input.description().trim().length() > 255) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DESCRIPTION",
                    "Description must have 1 to 255 characters");
        }
        if (!"INCOME".equals(input.type()) && !"EXPENSE".equals(input.type())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TYPE",
                    "Type must be INCOME or EXPENSE");
        }
        if (input.amount() == null || input.amount().signum() <= 0
                || input.amount().scale() > 2
                || input.amount().precision() - input.amount().scale() > 17) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT",
                    "Amount must be positive BRL with two decimal places");
        }
        if (input.plannedDate() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PLANNED_DATE",
                    "Planned date is required");
        }
    }

    private LocalDate today(UUID walletId) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        return LocalDate.now(clock.withZone(ZoneId.of(zone)));
    }

    record Input(String description, String type, BigDecimal amount,
                 LocalDate plannedDate, UUID suggestedAccountId, String goalCode,
                 UUID categoryId, UUID subcategoryId, InitialSettlement initialSettlement) {
    }

    record InitialSettlement(UUID accountId, BigDecimal amount, LocalDate effectiveDate) {
    }

    record View(UUID id, UUID walletId, String description, String type,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                LocalDate plannedDate, UUID suggestedAccountId, String goalCode,
                UUID categoryId, UUID subcategoryId, String status,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal settledAmount,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal remainingAmount,
                boolean overdue, boolean settledLate, LocalDate lastSettlementDate,
                LocalDate settledDate, long version, UUID reversalOfId, UUID seriesId,
                Integer occurrenceIndex, Integer installmentCount) {
    }

    record Page(List<View> items, long total, int page, int size) {
    }

    record SettlementView(UUID id, UUID transactionId, UUID accountId,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                          LocalDate effectiveDate, boolean reversed,
                          LocalDate reversalDate) {
    }

    private record CancellationState(long version, String type, boolean cancelled) {
    }

    private record Correction(UUID settlementId, UUID accountId,
                              BigDecimal amount, LocalDate effectiveDate) {
    }
}
