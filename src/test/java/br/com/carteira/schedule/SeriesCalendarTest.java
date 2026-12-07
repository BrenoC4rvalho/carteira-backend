package br.com.carteira.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class SeriesCalendarTest {

    @Test
    void installmentCentsAreDistributedToEarliestIndicesWithoutLoss() {
        assertThat(SeriesCalendar.installmentAmounts(new BigDecimal("100.00"), 3))
                .containsExactly(new BigDecimal("33.34"), new BigDecimal("33.33"),
                        new BigDecimal("33.33"));
        assertThatThrownBy(() -> SeriesCalendar.installmentAmounts(new BigDecimal("0.02"), 3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SeriesCalendar.installmentAmounts(new BigDecimal("100"), 361))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(SeriesCalendar.installmentAmounts(new BigDecimal("1.00"), 1))
                .isEqualTo(List.of(new BigDecimal("1.00")));
    }

    @Test
    void calendarAnchorsOriginalDayAcrossShortMonthsAndLeapYears() {
        LocalDate january = LocalDate.of(2027, 1, 31);
        assertThat(SeriesCalendar.occurrenceDate(january, "MONTH", 1, 2))
                .isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(SeriesCalendar.occurrenceDate(january, "MONTH", 1, 3))
                .isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(SeriesCalendar.occurrenceDate(january, "MONTH", 2, 2))
                .isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(SeriesCalendar.occurrenceDate(LocalDate.of(2024, 2, 29),
                "YEAR", 1, 2)).isEqualTo(LocalDate.of(2025, 2, 28));
        assertThat(SeriesCalendar.occurrenceDate(LocalDate.of(2024, 2, 29),
                "YEAR", 1, 5)).isEqualTo(LocalDate.of(2028, 2, 29));
    }
}
