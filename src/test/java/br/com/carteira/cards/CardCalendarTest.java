package br.com.carteira.cards;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class CardCalendarTest {

    @Test
    void purchaseOnClosingDayStaysAndNextDayMovesToNextCycle() {
        assertThat(CardCalendar.closingFor(LocalDate.of(2026, 9, 2), 3))
                .isEqualTo(LocalDate.of(2026, 9, 3));
        assertThat(CardCalendar.closingFor(LocalDate.of(2026, 9, 3), 3))
                .isEqualTo(LocalDate.of(2026, 9, 3));
        assertThat(CardCalendar.closingFor(LocalDate.of(2026, 9, 4), 3))
                .isEqualTo(LocalDate.of(2026, 10, 3));
        assertThat(CardCalendar.closingFor(LocalDate.of(2027, 2, 28), 31))
                .isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(CardCalendar.closingFor(LocalDate.of(2024, 2, 29), 31))
                .isEqualTo(LocalDate.of(2024, 2, 29));
    }

    @Test
    void dueDateIsFirstAdjustedConfiguredDayStrictlyAfterClosing() {
        assertThat(CardCalendar.dueFor(LocalDate.of(2026, 9, 3), 10))
                .isEqualTo(LocalDate.of(2026, 9, 10));
        assertThat(CardCalendar.dueFor(LocalDate.of(2026, 9, 20), 5))
                .isEqualTo(LocalDate.of(2026, 10, 5));
        assertThat(CardCalendar.dueFor(LocalDate.of(2027, 2, 28), 31))
                .isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(CardCalendar.dueFor(LocalDate.of(2024, 2, 29), 31))
                .isEqualTo(LocalDate.of(2024, 3, 31));
    }
}
