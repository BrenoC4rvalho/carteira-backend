package br.com.carteira.schedule;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.accounts.BankAccountAccess;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TransactionSeriesService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classifications;
    private final BankAccountAccess accounts;
    private final AuditService audit;

    TransactionSeriesService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classifications, BankAccountAccess accounts,
            AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.classifications = classifications;
        this.accounts = accounts;
        this.audit = audit;
    }

    @Transactional
    View createInstallments(UUID actor, UUID walletId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (!"INSTALLMENTS".equals(input.mode()) || input.description() == null
                || input.description().isBlank() || input.description().length() > 255
                || input.firstDate() == null || input.totalAmount() == null
                || input.count() == null || input.count() < 1 || input.count() > 360
                || (!"INCOME".equals(input.type()) && !"EXPENSE".equals(input.type()))) {
            throw invalid();
        }
        classifications.validate(walletId, input.type(), input.goalCode(),
                input.categoryId(), input.subcategoryId());
        if (input.suggestedAccountId() != null) {
            accounts.requireActive(walletId, input.suggestedAccountId());
        }
        List<BigDecimal> amounts;
        try {
            amounts = SeriesCalendar.installmentAmounts(input.totalAmount(), input.count());
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into transaction_series (id, wallet_id, description, kind, "
                        + "mode, amount, first_date, interval_unit, interval_count, "
                        + "occurrence_count, goal_code, category_id, subcategory_id, "
                        + "suggested_account_id) values (?, ?, ?, ?, 'INSTALLMENTS', ?, ?, "
                        + "'MONTH', 1, ?, ?, ?, ?, ?)",
                id, walletId, input.description().trim(), input.type(), input.totalAmount(),
                input.firstDate(), input.count(), input.goalCode(), input.categoryId(),
                input.subcategoryId(), input.suggestedAccountId());
        for (int index = 1; index <= amounts.size(); index++) {
            jdbc.update("insert into cash_transaction (id, wallet_id, description, kind, "
                            + "amount, planned_date, suggested_account_id, goal_code, "
                            + "category_id, subcategory_id, series_id, occurrence_index) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), walletId, input.description().trim(), input.type(),
                    amounts.get(index - 1), SeriesCalendar.occurrenceDate(input.firstDate(),
                            "MONTH", 1, index), input.suggestedAccountId(), input.goalCode(),
                    input.categoryId(), input.subcategoryId(), id, index);
        }
        audit.record(actor, walletId, "TRANSACTION_SERIES_CREATED", "transaction_series",
                id, "{}");
        return get(actor, walletId, id);
    }

    View get(UUID actor, UUID walletId, UUID id) {
        access.requireMember(actor, walletId);
        List<SeriesRow> rows = jdbc.query("select description, kind, mode, amount, first_date, "
                        + "occurrence_count, version from transaction_series "
                        + "where wallet_id = ? and id = ?",
                (rs, row) -> new SeriesRow(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getBigDecimal(4), rs.getDate(5).toLocalDate(),
                        rs.getInt(6), rs.getLong(7)), walletId, id);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SERIES_NOT_FOUND",
                    "Series not found");
        }
        SeriesRow row = rows.getFirst();
        List<Occurrence> occurrences = jdbc.query("select id, occurrence_index, "
                        + "planned_date, amount from cash_transaction "
                        + "where wallet_id = ? and series_id = ? order by occurrence_index",
                (rs, number) -> new Occurrence((UUID) rs.getObject(1), rs.getInt(2),
                        rs.getDate(3).toLocalDate(), rs.getBigDecimal(4)), walletId, id);
        return new View(id, walletId, row.description(), row.type(), row.mode(),
                row.amount(), row.firstDate(), row.count(), row.version(), occurrences);
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SERIES",
                "Invalid installment series");
    }

    record Input(String mode, String type, String description, BigDecimal totalAmount,
                 Integer count, LocalDate firstDate, String goalCode, UUID categoryId,
                 UUID subcategoryId, UUID suggestedAccountId) {
    }

    record Occurrence(UUID id, int index, LocalDate plannedDate,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount) {
    }

    record View(UUID id, UUID walletId, String description, String type, String mode,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalAmount,
                LocalDate firstDate, int count, long version, List<Occurrence> occurrences) {
    }

    private record SeriesRow(String description, String type, String mode, BigDecimal amount,
                             LocalDate firstDate, int count, long version) {
    }
}
