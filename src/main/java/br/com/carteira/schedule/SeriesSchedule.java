package br.com.carteira.schedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

final class SeriesSchedule {

    private SeriesSchedule() {
    }

    static Plan resolve(LocalDate firstDate, String unit, int interval,
            BigDecimal amount, int index, List<Revision> revisions) {
        Revision applicable = null;
        for (Revision revision : revisions) {
            if (revision.startIndex() <= index) {
                applicable = revision;
            }
        }
        if (applicable == null) {
            return new Plan(SeriesCalendar.occurrenceDate(firstDate, unit, interval, index),
                    amount, false, unit, interval);
        }
        if ("CANCEL".equals(applicable.action())) {
            return new Plan(null, null, true, null, 0);
        }
        return new Plan(SeriesCalendar.occurrenceDate(applicable.anchorDate(),
                applicable.intervalUnit(), applicable.intervalCount(),
                index - applicable.startIndex() + 1), applicable.amount(), false,
                applicable.intervalUnit(), applicable.intervalCount());
    }

    record Revision(int startIndex, String action, BigDecimal amount, LocalDate anchorDate,
                    String intervalUnit, int intervalCount) {
    }

    record Plan(LocalDate date, BigDecimal amount, boolean cancelled,
                String intervalUnit, int intervalCount) {
    }
}
