package br.com.carteira.transactions;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.accounts.BankAccountAccess;
import br.com.carteira.budget.ClassificationAccess;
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
class CashTransactionService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classifications;
    private final BankAccountAccess accounts;
    private final AuditService audit;
    private final Clock clock;

    CashTransactionService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classifications, BankAccountAccess accounts,
            AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.classifications = classifications;
        this.accounts = accounts;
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
        audit.record(actor, walletId, "TRANSACTION_CREATED", "cash_transaction", id, "{}");
        return new View(id, walletId, input.description().trim(), input.type(),
                input.amount(), input.plannedDate(), input.suggestedAccountId(),
                input.goalCode(), input.categoryId(), input.subcategoryId(),
                "PENDING", BigDecimal.ZERO.setScale(2), input.amount(),
                input.plannedDate().isBefore(today(walletId)), false, null, null, 0);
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
        String where = " from cash_transaction t where t.wallet_id = ? "
                + "and (?::date is null or t.planned_date >= ?::date) "
                + "and (?::date is null or t.planned_date <= ?::date) "
                + "and (?::text is null or t.kind = ?::text) "
                + "and (?::uuid is null or t.suggested_account_id = ?::uuid) "
                + "and (?::text is null or ?::text = 'PENDING') "
                + "and t.cancelled_at is null";
        Object[] args = {walletId, plannedFrom, plannedFrom, plannedTo, plannedTo,
                type, type, suggestedAccountId, suggestedAccountId, status, status};
        Long total = jdbc.queryForObject("select count(*)" + where, Long.class, args);
        Object[] pageArgs = {walletId, plannedFrom, plannedFrom, plannedTo, plannedTo,
                type, type, suggestedAccountId, suggestedAccountId, status, status,
                size, (long) page * size};
        LocalDate today = today(walletId);
        List<View> items = jdbc.query("select t.id, t.wallet_id, t.description, t.kind, "
                        + "t.amount, t.planned_date, t.suggested_account_id, t.goal_code, "
                        + "t.category_id, t.subcategory_id, t.version" + where
                        + " order by t.planned_date, t.id limit ? offset ?",
                (rs, row) -> new View((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                        rs.getString(3), rs.getString(4), rs.getBigDecimal(5),
                        rs.getObject(6, LocalDate.class), (UUID) rs.getObject(7),
                        rs.getString(8), (UUID) rs.getObject(9), (UUID) rs.getObject(10),
                        "PENDING", BigDecimal.ZERO.setScale(2), rs.getBigDecimal(5),
                        rs.getObject(6, LocalDate.class).isBefore(today), false,
                        null, null, rs.getLong(11)), pageArgs);
        return new Page(items, total == null ? 0 : total, page, size);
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
                 UUID categoryId, UUID subcategoryId) {
    }

    record View(UUID id, UUID walletId, String description, String type,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                LocalDate plannedDate, UUID suggestedAccountId, String goalCode,
                UUID categoryId, UUID subcategoryId, String status,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal settledAmount,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal remainingAmount,
                boolean overdue, boolean settledLate, LocalDate lastSettlementDate,
                LocalDate settledDate, long version) {
    }

    record Page(List<View> items, long total, int page, int size) {
    }
}
