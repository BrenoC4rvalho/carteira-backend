package br.com.carteira.schedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SeriesMaterializer {

    private final JdbcTemplate jdbc;

    public SeriesMaterializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void materializeMonth(UUID walletId, YearMonth month) {
        List<Series> series = jdbc.query("select id, description, kind, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, subcategory_id, suggested_account_id "
                        + "from transaction_series where wallet_id = ? and mode = 'RECURRING' "
                        + "and cancelled_at is null and first_date < ? "
                        + "order by id for update",
                (rs, row) -> new Series((UUID) rs.getObject(1), rs.getString(2),
                        rs.getString(3), rs.getBigDecimal(4),
                        rs.getDate(5).toLocalDate(), rs.getString(6), rs.getInt(7),
                        (Integer) rs.getObject(8), rs.getDate(9) == null ? null
                                : rs.getDate(9).toLocalDate(), rs.getString(10),
                        (UUID) rs.getObject(11), (UUID) rs.getObject(12),
                        (UUID) rs.getObject(13)), walletId, month.plusMonths(1).atDay(1));
        for (Series item : series) {
            int limit = item.count() == null ? 10000 : item.count();
            for (int index = 1; index <= limit; index++) {
                LocalDate date = SeriesCalendar.occurrenceDate(item.firstDate(),
                        item.intervalUnit(), item.intervalCount(), index);
                if (date.isAfter(month.atEndOfMonth())
                        || item.untilDate() != null && date.isAfter(item.untilDate())) {
                    break;
                }
                if (!YearMonth.from(date).equals(month)) {
                    continue;
                }
                jdbc.update("insert into cash_transaction (id, wallet_id, description, "
                                + "kind, amount, planned_date, suggested_account_id, "
                                + "goal_code, category_id, subcategory_id, series_id, "
                                + "occurrence_index) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                                + "on conflict (wallet_id, series_id, occurrence_index) "
                                + "do nothing",
                        UUID.randomUUID(), walletId, item.description(), item.type(),
                        item.amount(), date, item.suggestedAccountId(), item.goalCode(),
                        item.categoryId(), item.subcategoryId(), item.id(), index);
            }
        }
    }

    private record Series(UUID id, String description, String type, BigDecimal amount,
                          LocalDate firstDate, String intervalUnit, int intervalCount,
                          Integer count, LocalDate untilDate, String goalCode,
                          UUID categoryId, UUID subcategoryId, UUID suggestedAccountId) {
    }
}
