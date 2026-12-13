package br.com.carteira.schedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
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
        materialize(walletId, month, null, null);
    }

    public void materializeOccurrence(UUID walletId, YearMonth month, UUID seriesId, int occurrenceIndex) {
        materialize(walletId, month, seriesId, occurrenceIndex);
    }

    private void materialize(UUID walletId, YearMonth month, UUID selectedSeries, Integer selectedIndex) {
        List<Series> series = jdbc.query("select id, description, kind, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, suggested_account_id "
                        + "from transaction_series where wallet_id = ? and mode = 'RECURRING' "
                        + "and cancelled_at is null "
                        + "and (?::uuid is null or id = ?::uuid) order by id for update",
                (rs, row) -> new Series((UUID) rs.getObject(1), rs.getString(2),
                        rs.getString(3), rs.getBigDecimal(4),
                        rs.getDate(5).toLocalDate(), rs.getString(6), rs.getInt(7),
                        (Integer) rs.getObject(8), rs.getDate(9) == null ? null
                                : rs.getDate(9).toLocalDate(), rs.getString(10),
                        (UUID) rs.getObject(11), (UUID) rs.getObject(12)), walletId, selectedSeries, selectedSeries);
        for (Series item : series) {
            List<SeriesSchedule.Revision> revisions = jdbc.query(
                    "select start_index, action, amount, anchor_date, interval_unit, "
                            + "interval_count from series_revision where wallet_id = ? "
                            + "and series_id = ? order by start_index, revision_number, id",
                    (rs, row) -> new SeriesSchedule.Revision(rs.getInt(1),
                            rs.getString(2), rs.getBigDecimal(3), rs.getDate(4) == null
                                    ? null : rs.getDate(4).toLocalDate(), rs.getString(5),
                            rs.getInt(6)), walletId, item.id());
            Map<Integer, ExceptionRow> exceptions = new HashMap<>();
            jdbc.query("select occurrence_index, action, amount, planned_date "
                            + "from series_exception where wallet_id = ? and series_id = ?",
                    (rs, row) -> Map.entry(rs.getInt(1), new ExceptionRow(rs.getString(2),
                            rs.getBigDecimal(3), rs.getDate(4) == null ? null
                                    : rs.getDate(4).toLocalDate())), walletId, item.id())
                    .forEach(entry -> exceptions.put(entry.getKey(), entry.getValue()));
            int limit = item.count() != null ? item.count() : selectedIndex != null
                    ? selectedIndex : Integer.MAX_VALUE;
            int lastChangedIndex = Math.max(exceptions.keySet().stream().mapToInt(Integer::intValue).max().orElse(0),
                    revisions.stream().mapToInt(SeriesSchedule.Revision::startIndex).max().orElse(0));
            for (int index = 1; index <= limit; index++) {
                SeriesSchedule.Plan plan = SeriesSchedule.resolve(item.firstDate(),
                        item.intervalUnit(), item.intervalCount(), item.amount(), index,
                        revisions);
                if (plan.cancelled()) {
                    if (index >= lastChangedIndex) {
                        break;
                    }
                    continue;
                }
                LocalDate date = plan.date();
                if (date.isAfter(month.atEndOfMonth())
                        || item.untilDate() != null && date.isAfter(item.untilDate())) {
                    if (index >= lastChangedIndex) {
                        break;
                    }
                    continue;
                }
                if (!YearMonth.from(date).equals(month) || exceptions.containsKey(index)
                        || selectedIndex != null && selectedIndex != index) {
                    continue;
                }
                insert(walletId, item, index, date, plan.amount());
            }
            for (var entry : exceptions.entrySet()) {
                if (!"EDIT".equals(entry.getValue().action())
                        || entry.getKey() > limit || selectedIndex != null && !selectedIndex.equals(entry.getKey())) {
                    continue;
                }
                SeriesSchedule.Plan plan = SeriesSchedule.resolve(item.firstDate(),
                        item.intervalUnit(), item.intervalCount(), item.amount(),
                        entry.getKey(), revisions);
                if (plan.cancelled()) {
                    continue;
                }
                LocalDate original = plan.date();
                if (item.untilDate() != null && original.isAfter(item.untilDate())) {
                    continue;
                }
                LocalDate date = entry.getValue().plannedDate() == null
                        ? original : entry.getValue().plannedDate();
                if (YearMonth.from(date).equals(month)) {
                    insert(walletId, item, entry.getKey(), date,
                            entry.getValue().amount() == null
                                    ? plan.amount() : entry.getValue().amount());
                }
            }
        }
    }

    private void insert(UUID walletId, Series item, int index, LocalDate date,
            BigDecimal amount) {
        List<Metadata> revisions = jdbc.query("select description, goal_code, category_id, suggested_account_id "
                        + "from cash_series_metadata_revision where wallet_id = ? and series_id = ? and start_index <= ? "
                        + "order by revision_number desc limit 1", (rs, row) -> new Metadata(rs.getString(1), rs.getString(2),
                        (UUID) rs.getObject(3), (UUID) rs.getObject(4)), walletId, item.id(), index);
        Metadata metadata = revisions.isEmpty() ? new Metadata(item.description(), item.goalCode(), item.categoryId(), item.suggestedAccountId())
                : revisions.getFirst();
        jdbc.update("insert into cash_transaction (id, wallet_id, description, "
                                + "kind, amount, planned_date, suggested_account_id, "
                                + "goal_code, category_id, series_id, "
                                + "occurrence_index) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                                + "on conflict (wallet_id, series_id, occurrence_index) "
                                + "do nothing",
                UUID.randomUUID(), walletId, metadata.description(), item.type(), amount, date,
                metadata.suggestedAccountId(), metadata.goalCode(), metadata.categoryId(),
                item.id(), index);
    }

    private record Metadata(String description, String goalCode, UUID categoryId, UUID suggestedAccountId) {
    }

    private record Series(UUID id, String description, String type, BigDecimal amount,
                          LocalDate firstDate, String intervalUnit, int intervalCount,
                          Integer count, LocalDate untilDate, String goalCode,
                          UUID categoryId, UUID suggestedAccountId) {
    }

    private record ExceptionRow(String action, BigDecimal amount, LocalDate plannedDate) {
    }
}
