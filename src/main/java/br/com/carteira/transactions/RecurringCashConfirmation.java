package br.com.carteira.transactions;

import br.com.carteira.ApiException;
import br.com.carteira.schedule.SeriesMaterializer;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class RecurringCashConfirmation {
    private final JdbcTemplate jdbc;
    private final SeriesMaterializer materializer;
    private final CashTransactionService transactions;

    RecurringCashConfirmation(JdbcTemplate jdbc, SeriesMaterializer materializer, CashTransactionService transactions) {
        this.jdbc = jdbc;
        this.materializer = materializer;
        this.transactions = transactions;
    }

    public Confirmed confirm(UUID actor, UUID walletId, YearMonth month, UUID seriesId, int index,
            UUID accountId, LocalDate date) {
        materializer.materializeOccurrence(walletId, month, seriesId, index);
        List<UUID> ids = jdbc.query("select id from cash_transaction where wallet_id = ? and series_id = ? "
                        + "and occurrence_index = ? and planned_date >= ? and planned_date < ? and cancelled_at is null "
                        + "for update", (rs, row) -> (UUID) rs.getObject(1), walletId, seriesId, index,
                month.atDay(1), month.plusMonths(1).atDay(1));
        if (ids.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OCCURRENCE_UNAVAILABLE", "Occurrence is unavailable");
        }
        var current = transactions.get(actor, walletId, ids.getFirst());
        if (current.remainingAmount().signum() <= 0) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_ALREADY_CONFIRMED", "Occurrence already confirmed");
        }
        UUID chosen = accountId == null ? current.suggestedAccountId() : accountId;
        var settlement = transactions.settle(actor, walletId, current.id(), chosen, current.remainingAmount(), date);
        return new Confirmed(current.id(), settlement.id(), current.remainingAmount());
    }

    public record Confirmed(UUID transactionId, UUID settlementId, BigDecimal amount) {
    }
}
