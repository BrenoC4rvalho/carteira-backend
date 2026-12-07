package br.com.carteira.transactions;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MonthlyCashProjection {

    private final JdbcTemplate jdbc;

    public MonthlyCashProjection(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Totals totals(UUID walletId, YearMonth month) {
        BigDecimal income = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from cash_transaction where wallet_id = ? and kind = 'INCOME' "
                        + "and cancelled_at is null and planned_date >= ? "
                        + "and planned_date < ?", BigDecimal.class,
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        BigDecimal expense = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from cash_transaction where wallet_id = ? and kind = 'EXPENSE' "
                        + "and cancelled_at is null and planned_date >= ? "
                        + "and planned_date < ?", BigDecimal.class,
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        BigDecimal open = jdbc.queryForObject("select coalesce(sum(t.amount - "
                        + "coalesce((select sum(s.amount) from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                        + "and s.reversed_at is null), 0)), 0) "
                        + "from cash_transaction t where t.wallet_id = ? "
                        + "and t.kind = 'EXPENSE' and t.cancelled_at is null "
                        + "and t.planned_date >= ? and t.planned_date < ?",
                BigDecimal.class, walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        return new Totals(income.setScale(2), expense.setScale(2), open.setScale(2));
    }

    public Map<String, BigDecimal> expenseByGoal(UUID walletId, YearMonth month) {
        Map<String, BigDecimal> values = new HashMap<>();
        jdbc.query("select goal_code, sum(amount) from cash_transaction "
                        + "where wallet_id = ? and kind = 'EXPENSE' "
                        + "and cancelled_at is null and planned_date >= ? "
                        + "and planned_date < ? group by goal_code",
                (rs, row) -> values.put(rs.getString(1), rs.getBigDecimal(2)),
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        return values;
    }

    public List<CashItem> items(UUID walletId, YearMonth month) {
        return jdbc.query("select t.id, t.description, t.kind, t.planned_date, t.amount, "
                        + "coalesce((select sum(s.amount) from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                        + "and s.reversed_at is null), 0) "
                        + "from cash_transaction t where t.wallet_id = ? "
                        + "and t.cancelled_at is null and t.planned_date >= ? "
                        + "and t.planned_date < ? order by t.planned_date, t.id",
                (rs, row) -> new CashItem((UUID) rs.getObject(1), rs.getString(2),
                        rs.getString(3), rs.getDate(4).toLocalDate(),
                        rs.getBigDecimal(5).setScale(2),
                        rs.getBigDecimal(5).subtract(rs.getBigDecimal(6)).setScale(2)),
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
    }

    public record Totals(BigDecimal plannedIncome, BigDecimal plannedCashExpense,
                         BigDecimal openCashExpense) {
    }

    public record CashItem(UUID id, String description, String type,
                           LocalDate plannedDate, BigDecimal amount,
                           BigDecimal openAmount) {
    }
}
