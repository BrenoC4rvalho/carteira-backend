package br.com.carteira.schedule;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only contract for unmaterialized cash recurrence forecasts. */
@Service
public class MonthlySeriesProjection {

    private final JdbcTemplate jdbc;
    private final TransactionSeriesService series;

    public MonthlySeriesProjection(JdbcTemplate jdbc, TransactionSeriesService series) {
        this.jdbc = jdbc;
        this.series = series;
    }

    public List<Forecast> forecasts(UUID actor, UUID walletId, YearMonth month) {
        List<UUID> rows = jdbc.query("select id from transaction_series "
                        + "where wallet_id = ? and mode = 'RECURRING' order by id",
                (rs, row) -> (UUID) rs.getObject(1),
                walletId);
        List<Forecast> forecasts = new ArrayList<>();
        for (UUID id : rows) {
            var view = series.get(actor, walletId, id, month.atDay(1),
                    month.atEndOfMonth());
            for (var occurrence : view.occurrences()) {
                if (occurrence.projected() && !occurrence.cancelled()) {
                    forecasts.add(new Forecast(id, occurrence.index(),
                            occurrence.description(), view.type(), occurrence.goalCode(),
                            occurrence.plannedDate(), occurrence.amount()));
                }
            }
        }
        return List.copyOf(forecasts);
    }

    public List<Occurrence> occurrences(UUID actor, UUID walletId, YearMonth month) {
        List<Occurrence> result = new ArrayList<>();
        List<UUID> ids = jdbc.query("select id from transaction_series where wallet_id = ? and mode = 'RECURRING' "
                + "order by id", (rs, row) -> (UUID) rs.getObject(1), walletId);
        for (UUID id : ids) {
            var view = series.get(actor, walletId, id, month.atDay(1), month.atEndOfMonth());
            for (var occurrence : view.occurrences()) {
                String state = occurrence.cancelled() ? "CANCELLED" : "TO_CONFIRM";
                if (occurrence.id() != null && !occurrence.cancelled()) {
                    BigDecimal settled = jdbc.queryForObject("select coalesce(sum(amount), 0) from cash_settlement "
                            + "where wallet_id = ? and transaction_id = ? and reversed_at is null", BigDecimal.class,
                            walletId, occurrence.id());
                    if (settled.compareTo(occurrence.amount()) >= 0) {
                        state = "CONFIRMED";
                    }
                }
                result.add(new Occurrence("CASH", id, occurrence.index(), occurrence.description(), view.type(),
                        occurrence.plannedDate(), occurrence.amount(), state, occurrence.id(),
                        occurrence.suggestedAccountId(), occurrence.goalCode(), occurrence.categoryId(),
                        occurrence.intervalUnit(), occurrence.intervalCount()));
            }
        }
        return List.copyOf(result);
    }

    public record Occurrence(String origin, UUID seriesId, int occurrenceIndex, String description, String type,
                             LocalDate plannedDate, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount, String state,
                             UUID transactionId, UUID suggestedAccountId, String goalCode, UUID categoryId,
                             String intervalUnit, Integer intervalCount) {
    }

    public record Forecast(UUID seriesId, int occurrenceIndex, String description,
                           String type, String goalCode, LocalDate plannedDate,
                           BigDecimal amount) {
    }
}
