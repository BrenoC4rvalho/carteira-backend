package br.com.carteira.cards;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MonthlyCardProjection {

    private final JdbcTemplate jdbc;
    private final CardSeriesService series;

    public MonthlyCardProjection(JdbcTemplate jdbc, CardSeriesService series) {
        this.jdbc = jdbc;
        this.series = series;
    }

    public List<RecurringOccurrence> occurrences(UUID actor, UUID walletId, YearMonth month, UUID cardFilter) {
        List<RecurringOccurrence> result = new ArrayList<>();
        List<CardSeriesId> ids = jdbc.query("select id, card_id from card_purchase_series "
                        + "where wallet_id = ? and mode = 'RECURRING' and (?::uuid is null or card_id = ?::uuid) order by id",
                (rs, row) -> new CardSeriesId((UUID) rs.getObject(1), (UUID) rs.getObject(2)),
                walletId, cardFilter, cardFilter);
        for (CardSeriesId id : ids) {
            var view = series.get(actor, walletId, id.cardId(), id.seriesId(), month.atDay(1), month.atEndOfMonth());
            for (var item : view.occurrences()) {
                List<String[]> cycle = jdbc.query("select closing_day::text, due_day::text from card_cycle_configuration "
                                + "where wallet_id = ? and card_id = ? and effective_from <= ? "
                                + "order by effective_from desc, card_version desc limit 1",
                        (rs, row) -> new String[]{rs.getString(1), rs.getString(2)}, walletId, id.cardId(),
                        item.targetClosingMonth() == null ? item.purchaseDate()
                                : YearMonth.parse(item.targetClosingMonth()).atEndOfMonth());
                YearMonth target = item.targetClosingMonth() == null ? null : YearMonth.parse(item.targetClosingMonth());
                LocalDate closing = target == null
                        ? CardCalendar.closingFor(item.purchaseDate(), Integer.parseInt(cycle.getFirst()[0]))
                        : target.atDay(Math.min(target.lengthOfMonth(), Integer.parseInt(cycle.getFirst()[0])));
                LocalDate due = CardCalendar.dueFor(closing, Integer.parseInt(cycle.getFirst()[1]));
                if (item.purchaseId() != null) {
                    List<LocalDate[]> persisted = jdbc.query("select i.closing_date, i.due_date from card_purchase p "
                                    + "join invoice i on i.id = p.invoice_id where p.id = ? and p.wallet_id = ?",
                            (rs, row) -> new LocalDate[]{rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class)},
                            item.purchaseId(), walletId);
                    if (!persisted.isEmpty()) {
                        closing = persisted.getFirst()[0];
                        due = persisted.getFirst()[1];
                    }
                }
                result.add(new RecurringOccurrence("CARD", "EXPENSE", id.seriesId(), item.index(), id.cardId(), item.description(),
                        item.purchaseDate(), item.amount(), item.status().equals("PREDICTED") ? "TO_CONFIRM" : item.status(),
                        item.purchaseId(), YearMonth.from(closing).toString(), YearMonth.from(due).toString(),
                        item.goalCode(), item.categoryId(), item.intervalUnit(), item.intervalCount()));
            }
        }
        return List.copyOf(result);
    }

    private record CardSeriesId(UUID seriesId, UUID cardId) {
    }

    public record RecurringOccurrence(String origin, String type, UUID seriesId, int occurrenceIndex, UUID cardId, String description,
                                      LocalDate plannedDate, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                                      String state, UUID purchaseId,
                                      String closingMonth, String dueMonth, String goalCode, UUID categoryId,
                                      String intervalUnit, int intervalCount) {
    }

    public ConfirmedOccurrence confirm(UUID actor, UUID walletId, UUID cardId, UUID seriesId, int index) {
        var purchase = series.confirm(actor, walletId, cardId, seriesId, index);
        BigDecimal total = jdbc.queryForObject("select coalesce(sum(amount), 0) from card_purchase "
                        + "where wallet_id = ? and purchase_group_id = ?", BigDecimal.class,
                walletId, purchase.purchaseGroupId());
        return new ConfirmedOccurrence(purchase.id(), total.setScale(2));
    }

    public record ConfirmedOccurrence(UUID purchaseId, BigDecimal amount) {
    }

    public Totals totals(UUID actor, UUID walletId, YearMonth month) {
        BigDecimal confirmed = jdbc.queryForObject("select coalesce(sum(p.amount), 0) "
                        + "from card_purchase p join invoice i on i.id = p.invoice_id "
                        + "where i.wallet_id = ? and i.due_date >= ? and i.due_date < ? "
                        + "and p.cancelled_at is null", BigDecimal.class,
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        BigDecimal paid = jdbc.queryForObject("select coalesce(sum(p.amount), 0) "
                        + "from invoice_payment p join invoice i on i.id = p.invoice_id "
                        + "where i.wallet_id = ? and i.due_date >= ? and i.due_date < ? "
                        + "and p.reversed_at is null", BigDecimal.class,
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ?",
                (rs, row) -> (UUID) rs.getObject(1), walletId);
        BigDecimal projected = BigDecimal.ZERO;
        for (UUID cardId : cards) {
            for (CardSeriesService.Forecast forecast : series.forecasts(actor, walletId,
                    cardId, month.minusMonths(121).atDay(1), month.atEndOfMonth())) {
                if (forecast.dueMonth().equals(month.toString())) {
                    projected = projected.add(forecast.amount());
                }
            }
        }
        return new Totals(confirmed.setScale(2), projected.setScale(2),
                confirmed.subtract(paid).setScale(2));
    }

    public GoalTotals byGoal(UUID actor, UUID walletId, YearMonth month) {
        Map<String, BigDecimal> confirmed = new HashMap<>();
        jdbc.query("select p.goal_code, sum(p.amount) from card_purchase p "
                        + "join invoice i on i.id = p.invoice_id "
                        + "where i.wallet_id = ? and i.due_date >= ? and i.due_date < ? "
                        + "and p.cancelled_at is null group by p.goal_code",
                (rs, row) -> confirmed.put(rs.getString(1), rs.getBigDecimal(2)),
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        Map<String, BigDecimal> projected = new HashMap<>();
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ?",
                (rs, row) -> (UUID) rs.getObject(1), walletId);
        for (UUID cardId : cards) {
            for (CardSeriesService.Forecast forecast : series.forecasts(actor, walletId,
                    cardId, month.minusMonths(121).atDay(1), month.atEndOfMonth())) {
                if (forecast.dueMonth().equals(month.toString())) {
                    projected.merge(forecast.goalCode(), forecast.amount(), BigDecimal::add);
                }
            }
        }
        return new GoalTotals(confirmed, projected);
    }

    public List<InvoiceItem> items(UUID actor, UUID walletId, YearMonth month) {
        Map<String, InvoiceBuilder> lines = new LinkedHashMap<>();
        List<InvoiceBuilder> stored = jdbc.query("select i.id, i.card_id, i.closing_month, "
                        + "i.due_date, coalesce((select sum(p.amount) "
                        + "from card_purchase p where p.invoice_id = i.id "
                        + "and p.cancelled_at is null), 0), "
                        + "coalesce((select sum(p.amount) from invoice_payment p "
                        + "where p.invoice_id = i.id and p.reversed_at is null), 0) "
                        + "from invoice i where i.wallet_id = ? and i.due_date >= ? "
                        + "and i.due_date < ? order by i.due_date, i.id",
                (rs, row) -> new InvoiceBuilder((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), rs.getString(3),
                        rs.getDate(4).toLocalDate(), rs.getBigDecimal(5),
                        rs.getBigDecimal(6)), walletId, month.atDay(1),
                month.plusMonths(1).atDay(1));
        stored.forEach(item -> lines.put(item.cardId + ":" + item.closingMonth, item));
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ?",
                (rs, row) -> (UUID) rs.getObject(1), walletId);
        for (UUID cardId : cards) {
            for (CardSeriesService.Forecast forecast : series.forecasts(actor, walletId,
                    cardId, month.minusMonths(121).atDay(1), month.atEndOfMonth())) {
                if (!forecast.dueMonth().equals(month.toString())) {
                    continue;
                }
                String key = cardId + ":" + forecast.closingMonth();
                InvoiceBuilder line = lines.get(key);
                if (line == null) {
                    UUID id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
                    line = new InvoiceBuilder(id, cardId, forecast.closingMonth(),
                            forecast.dueDate(), BigDecimal.ZERO, BigDecimal.ZERO);
                    lines.put(key, line);
                }
                line.projected = line.projected.add(forecast.amount());
            }
        }
        List<InvoiceItem> items = new ArrayList<>();
        for (InvoiceBuilder line : lines.values()) {
            if (line.confirmed.signum() > 0 || line.projected.signum() > 0) {
                items.add(new InvoiceItem(line.id, line.cardId, line.closingMonth,
                        line.dueDate, line.confirmed.setScale(2),
                        line.projected.setScale(2),
                        line.confirmed.subtract(line.paid).setScale(2)));
            }
        }
        return items;
    }

    public record Totals(BigDecimal confirmed, BigDecimal projected,
                         BigDecimal open) {
    }

    public record GoalTotals(Map<String, BigDecimal> confirmed,
                             Map<String, BigDecimal> projected) {
    }

    public record InvoiceItem(UUID id, UUID cardId, String closingMonth,
                              LocalDate dueDate, BigDecimal confirmedAmount,
                              BigDecimal projectedAdditional, BigDecimal openAmount) {
    }

    private static final class InvoiceBuilder {
        private final UUID id;
        private final UUID cardId;
        private final String closingMonth;
        private final LocalDate dueDate;
        private final BigDecimal confirmed;
        private final BigDecimal paid;
        private BigDecimal projected = BigDecimal.ZERO;

        private InvoiceBuilder(UUID id, UUID cardId, String closingMonth,
                LocalDate dueDate, BigDecimal confirmed, BigDecimal paid) {
            this.id = id;
            this.cardId = cardId;
            this.closingMonth = closingMonth;
            this.dueDate = dueDate;
            this.confirmed = confirmed;
            this.paid = paid;
        }
    }
}
