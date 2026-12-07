package br.com.carteira.overview;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class GoalAllocator {

    static final List<String> ORDER = List.of("FIXED_COSTS", "COMFORT", "GOALS",
            "PLEASURES", "KNOWLEDGE", "FINANCIAL_FREEDOM");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");

    private GoalAllocator() {
    }

    static Map<String, BigDecimal> allocate(BigDecimal amount,
            Map<String, BigDecimal> percentages) {
        if (amount == null || amount.signum() < 0 || amount.scale() > 2
                || percentages == null || percentages.size() != ORDER.size()
                || !percentages.keySet().containsAll(ORDER)
                || percentages.values().stream().anyMatch(value -> value == null
                    || value.signum() < 0 || value.scale() > 2)
                || percentages.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                    .compareTo(HUNDRED) != 0) {
            throw new IllegalArgumentException("Expected a positive BRL amount and six percentages");
        }
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        List<Share> shares = new ArrayList<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (int index = 0; index < ORDER.size(); index++) {
            String code = ORDER.get(index);
            BigDecimal exact = amount.multiply(percentages.get(code)).movePointLeft(2);
            BigDecimal floor = exact.setScale(2, RoundingMode.DOWN);
            result.put(code, floor);
            allocated = allocated.add(floor);
            shares.add(new Share(code, index, exact.subtract(floor)));
        }
        shares.sort(Comparator.comparing(Share::remainder).reversed()
                .thenComparingInt(Share::index));
        int remaining = amount.subtract(allocated).movePointRight(2).intValueExact();
        for (int index = 0; index < remaining; index++) {
            String code = shares.get(index).code();
            result.put(code, result.get(code).add(new BigDecimal("0.01")));
        }
        return result;
    }

    private record Share(String code, int index, BigDecimal remainder) {
    }
}
