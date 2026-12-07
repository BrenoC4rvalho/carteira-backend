package br.com.carteira.schedule;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DailySeriesProcessor {

    private static final int MAX_DAYS_PER_BLOCK = 31;
    private final JdbcTemplate jdbc;
    private final SeriesAlertService alerts;
    private final Clock clock;

    public DailySeriesProcessor(JdbcTemplate jdbc, SeriesAlertService alerts, Clock clock) {
        this.jdbc = jdbc;
        this.alerts = alerts;
        this.clock = clock;
    }

    @Transactional
    public boolean processWallet(UUID walletId) {
        List<String> zones = jdbc.query("select zone_id from wallet where id = ? "
                        + "and archived_at is null",
                (rs, row) -> rs.getString(1), walletId);
        if (zones.isEmpty()) {
            return false;
        }
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zones.getFirst())));
        jdbc.update("insert into wallet_processing_cursor(wallet_id, last_processed_date) "
                        + "values (?, ?) on conflict do nothing",
                walletId, today.minusDays(1));
        LocalDate cursor = jdbc.queryForObject("select last_processed_date "
                        + "from wallet_processing_cursor where wallet_id = ? for update",
                LocalDate.class, walletId);
        LocalDate day = cursor.plusDays(1);
        int processed = 0;
        while (!day.isAfter(today) && processed < MAX_DAYS_PER_BLOCK) {
            alerts.generateEligible(walletId, day);
            cursor = day;
            day = day.plusDays(1);
            processed++;
        }
        if (processed > 0) {
            jdbc.update("update wallet_processing_cursor set last_processed_date = ? "
                    + "where wallet_id = ?", cursor, walletId);
        }
        return cursor.isBefore(today);
    }
}
