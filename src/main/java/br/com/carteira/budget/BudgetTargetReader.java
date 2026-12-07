package br.com.carteira.budget;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class BudgetTargetReader {

    private final JdbcTemplate jdbc;

    public BudgetTargetReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Targets current(UUID walletId) {
        return jdbc.query("select fixed_costs, comfort, goals, pleasures, knowledge, "
                        + "financial_freedom, version from budget_target where wallet_id = ?",
                rs -> {
                    if (!rs.next()) {
                        Map<String, BigDecimal> defaults = new LinkedHashMap<>();
                        defaults.put("FIXED_COSTS", BigDecimal.ZERO);
                        defaults.put("COMFORT", BigDecimal.ZERO);
                        defaults.put("GOALS", BigDecimal.ZERO);
                        defaults.put("PLEASURES", BigDecimal.ZERO);
                        defaults.put("KNOWLEDGE", BigDecimal.ZERO);
                        defaults.put("FINANCIAL_FREEDOM", new BigDecimal("100.00"));
                        return new Targets(defaults, 0);
                    }
                    Map<String, BigDecimal> values = new LinkedHashMap<>();
                    values.put("FIXED_COSTS", rs.getBigDecimal(1));
                    values.put("COMFORT", rs.getBigDecimal(2));
                    values.put("GOALS", rs.getBigDecimal(3));
                    values.put("PLEASURES", rs.getBigDecimal(4));
                    values.put("KNOWLEDGE", rs.getBigDecimal(5));
                    values.put("FINANCIAL_FREEDOM", rs.getBigDecimal(6));
                    return new Targets(values, rs.getLong(7));
                }, walletId);
    }

    public record Targets(Map<String, BigDecimal> percentages, long version) {
    }
}
