package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.carteira.schedule.DailySeriesProcessor;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

@Testcontainers
@SpringBootTest
@Import(DailyProcessingIT.FixedClock.class)
class DailyProcessingIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DailySeriesProcessor processor;

    @Test
    void missedDaysResumeInBoundedBlocksAndCreateOneEligibleAlert() {
        UUID owner = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID series = UUID.randomUUID();
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, ?)",
                wallet, owner, "Casa");
        jdbc.update("insert into transaction_series(id, wallet_id, description, kind, mode, "
                        + "amount, first_date, interval_unit, interval_count, goal_code, "
                        + "version) values (?, ?, 'Plano', 'EXPENSE', 'RECURRING', 20, "
                        + "'2026-01-10', 'MONTH', 1, 'COMFORT', 1)", series, wallet);
        jdbc.update("insert into series_revision(id, wallet_id, series_id, start_index, "
                        + "action, amount, anchor_date, interval_unit, interval_count, "
                        + "revision_number) values (?, ?, ?, 15, 'EDIT', 100, "
                        + "'2027-03-10', 'MONTH', 1, 1)", UUID.randomUUID(), wallet, series);
        jdbc.update("insert into series_price_change(wallet_id, series_id, "
                        + "revision_number, first_occurrence_index, first_occurrence_date, "
                        + "previous_amount, new_amount) values (?, ?, 1, 15, "
                        + "'2027-03-10', 20, 100)", wallet, series);
        jdbc.update("insert into wallet_processing_cursor(wallet_id, last_processed_date) "
                + "values (?, '2027-01-01')", wallet);

        assertThat(processor.processWallet(wallet)).isTrue();
        assertThat(jdbc.queryForObject("select last_processed_date "
                + "from wallet_processing_cursor where wallet_id = ?", String.class,
                wallet)).isEqualTo("2027-02-01");
        assertThat(processor.processWallet(wallet)).isFalse();
        assertThat(jdbc.queryForObject("select last_processed_date "
                + "from wallet_processing_cursor where wallet_id = ?", String.class,
                wallet)).isEqualTo("2027-02-15");
        assertThat(processor.processWallet(wallet)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from series_alert "
                + "where wallet_id = ? and series_id = ?", Integer.class, wallet, series))
                .isEqualTo(1);
    }

    @TestConfiguration
    static class FixedClock {

        @Bean
        @Primary
        Clock dailyTestClock() {
            return Clock.fixed(Instant.parse("2027-02-15T12:00:00Z"), ZoneOffset.UTC);
        }
    }
}
