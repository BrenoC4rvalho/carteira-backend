package br.com.carteira.cards;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.HashMap;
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
                    cardId, month.minusMonths(2).atDay(1), month.atEndOfMonth())) {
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
                    cardId, month.minusMonths(2).atDay(1), month.atEndOfMonth())) {
                if (forecast.dueMonth().equals(month.toString())) {
                    projected.merge(forecast.goalCode(), forecast.amount(), BigDecimal::add);
                }
            }
        }
        return new GoalTotals(confirmed, projected);
    }

    public record Totals(BigDecimal confirmed, BigDecimal projected,
                         BigDecimal open) {
    }

    public record GoalTotals(Map<String, BigDecimal> confirmed,
                             Map<String, BigDecimal> projected) {
    }
}
