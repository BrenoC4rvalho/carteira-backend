package br.com.carteira.schedule;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class DailySeriesScheduler {

    private final JdbcTemplate jdbc;
    private final DailySeriesProcessor processor;

    DailySeriesScheduler(JdbcTemplate jdbc, DailySeriesProcessor processor) {
        this.jdbc = jdbc;
        this.processor = processor;
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "UTC")
    void processActiveWallets() {
        for (UUID walletId : jdbc.query("select id from wallet where archived_at is null "
                        + "order by id", (rs, row) -> (UUID) rs.getObject(1))) {
            int blocks = 0;
            while (blocks++ < 24 && processor.processWallet(walletId)) {
                // The next scheduled run resumes any remaining dates.
            }
        }
    }
}
