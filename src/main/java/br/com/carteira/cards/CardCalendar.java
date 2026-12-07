package br.com.carteira.cards;

import java.time.LocalDate;
import java.time.YearMonth;

final class CardCalendar {

    private CardCalendar() {
    }

    static LocalDate closingFor(LocalDate purchaseDate, int closingDay) {
        if (purchaseDate == null || closingDay < 1 || closingDay > 31) {
            throw new IllegalArgumentException("Invalid purchase date or closing day");
        }
        YearMonth month = YearMonth.from(purchaseDate);
        LocalDate candidate = adjusted(month, closingDay);
        return purchaseDate.isAfter(candidate)
                ? adjusted(month.plusMonths(1), closingDay) : candidate;
    }

    static LocalDate dueFor(LocalDate closingDate, int dueDay) {
        if (closingDate == null || dueDay < 1 || dueDay > 31) {
            throw new IllegalArgumentException("Invalid closing date or due day");
        }
        YearMonth month = YearMonth.from(closingDate);
        LocalDate candidate = adjusted(month, dueDay);
        return candidate.isAfter(closingDate)
                ? candidate : adjusted(month.plusMonths(1), dueDay);
    }

    private static LocalDate adjusted(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }
}
