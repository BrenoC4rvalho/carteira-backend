package br.com.carteira.overview;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;

class GoalAllocatorTest {

    @Test
    void largestRemainderAllocatesEveryCentAndBreaksTiesByGoalOrder() {
        var percentages = new LinkedHashMap<String, BigDecimal>();
        percentages.put("FIXED_COSTS", new BigDecimal("16.67"));
        percentages.put("COMFORT", new BigDecimal("16.67"));
        percentages.put("GOALS", new BigDecimal("16.67"));
        percentages.put("PLEASURES", new BigDecimal("16.67"));
        percentages.put("KNOWLEDGE", new BigDecimal("16.67"));
        percentages.put("FINANCIAL_FREEDOM", new BigDecimal("16.65"));

        var result = GoalAllocator.allocate(new BigDecimal("0.03"), percentages);

        assertThat(result.values()).containsExactly(new BigDecimal("0.01"),
                new BigDecimal("0.01"), new BigDecimal("0.01"),
                new BigDecimal("0.00"), new BigDecimal("0.00"),
                new BigDecimal("0.00"));
        assertThat(result.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add))
                .hasToString("0.03");
    }
}
