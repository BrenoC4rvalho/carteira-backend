package br.com.carteira.schedule;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

final class SeriesCalendar {

    private SeriesCalendar() {
    }

    static List<BigDecimal> installmentAmounts(BigDecimal total, int count) {
        if (total == null || count < 1 || count > 360) {
            throw new IllegalArgumentException("Invalid installment count or total");
        }
        BigInteger cents;
        try {
            cents = total.movePointRight(2).toBigIntegerExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Amount must have at most two decimals", exception);
        }
        if (cents.compareTo(BigInteger.valueOf(count)) < 0) {
            throw new IllegalArgumentException("Each installment must be positive");
        }
        BigInteger[] quotientAndRemainder = cents.divideAndRemainder(BigInteger.valueOf(count));
        List<BigDecimal> amounts = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            BigInteger part = quotientAndRemainder[0];
            if (index < quotientAndRemainder[1].intValueExact()) {
                part = part.add(BigInteger.ONE);
            }
            amounts.add(new BigDecimal(part, 2));
        }
        return List.copyOf(amounts);
    }

    static LocalDate occurrenceDate(LocalDate first, String unit, int interval, int index) {
        if (first == null || interval < 1 || index < 1
                || (!"MONTH".equals(unit) && !"YEAR".equals(unit))) {
            throw new IllegalArgumentException("Invalid series calendar");
        }
        long step = Math.multiplyExact((long) interval, index - 1L);
        YearMonth month = YearMonth.from(first);
        month = "YEAR".equals(unit) ? month.plusYears(step) : month.plusMonths(step);
        return month.atDay(Math.min(first.getDayOfMonth(), month.lengthOfMonth()));
    }
}
