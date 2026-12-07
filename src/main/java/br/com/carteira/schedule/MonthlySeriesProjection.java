package br.com.carteira.schedule;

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
                    forecasts.add(new Forecast(info.id(), occurrence.index(),
                            view.description(), view.type(), info.goalCode(),
                            occurrence.plannedDate(), occurrence.amount()));
                }
            }
        }
        return List.copyOf(forecasts);
    }

    private record SeriesInfo(UUID id, String goalCode) {
    }

    public record Forecast(UUID seriesId, int occurrenceIndex, String description,
                           String type, String goalCode, LocalDate plannedDate,
                           BigDecimal amount) {
    }
}
