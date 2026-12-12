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
        List<SeriesInfo> rows = jdbc.query("select id, goal_code from transaction_series "
                        + "where wallet_id = ? and mode = 'RECURRING' order by id",
                (rs, row) -> new SeriesInfo((UUID) rs.getObject(1), rs.getString(2)),
                walletId);
        List<Forecast> forecasts = new ArrayList<>();
        for (SeriesInfo info : rows) {
            var view = series.get(actor, walletId, info.id(), month.atDay(1),
                    month.atEndOfMonth());
            for (var occurrence : view.occurrences()) {
                if (occurrence.projected() && !occurrence.cancelled()) {
                    List<ForecastMetadata> revisions = jdbc.query("select description, goal_code "
                                    + "from cash_series_metadata_revision where wallet_id = ? and series_id = ? "
                                    + "and start_index <= ? order by revision_number desc limit 1",
                            (rs, row) -> new ForecastMetadata(rs.getString(1), rs.getString(2)),
                            walletId, info.id(), occurrence.index());
                    ForecastMetadata metadata = revisions.isEmpty()
                            ? new ForecastMetadata(view.description(), info.goalCode()) : revisions.getFirst();
                    forecasts.add(new Forecast(info.id(), occurrence.index(),
                            metadata.description(), view.type(), metadata.goalCode(),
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
            UUID suggested = jdbc.queryForObject("select suggested_account_id from transaction_series where id = ?",
                    UUID.class, id);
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
                String description;
                if (occurrence.id() == null) {
                    List<String> revisions = jdbc.query("select description from cash_series_metadata_revision "
                                    + "where wallet_id = ? and series_id = ? and start_index <= ? "
                                    + "order by revision_number desc limit 1", (rs, row) -> rs.getString(1),
                            walletId, id, occurrence.index());
                    description = revisions.isEmpty() ? view.description() : revisions.getFirst();
                } else {
                    description = jdbc.queryForObject("select description from cash_transaction where wallet_id = ? and id = ?",
                            String.class, walletId, occurrence.id());
                }
                UUID occurrenceAccount = occurrence.id() == null ? suggested : jdbc.queryForObject(
                        "select suggested_account_id from cash_transaction where wallet_id = ? and id = ?", UUID.class,
                        walletId, occurrence.id());
                result.add(new Occurrence("CASH", id, occurrence.index(), description, view.type(),
                        occurrence.plannedDate(), occurrence.amount(), state, occurrence.id(), occurrenceAccount));
            }
        }
        return List.copyOf(result);
    }

    public record Occurrence(String origin, UUID seriesId, int occurrenceIndex, String description, String type,
                             LocalDate plannedDate, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount, String state,
                             UUID transactionId, UUID suggestedAccountId) {
    }

    private record ForecastMetadata(String description, String goalCode) {
    }

    private record SeriesInfo(UUID id, String goalCode) {
    }

    public record Forecast(UUID seriesId, int occurrenceIndex, String description,
                           String type, String goalCode, LocalDate plannedDate,
                           BigDecimal amount) {
    }
}
