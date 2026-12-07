package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest
class SeriesSchemaIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void occurrenceIndexIsUniqueAndCannotReferenceAnotherWallet() {
        UUID owner = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID series = UUID.randomUUID();
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, ?)",
                wallet, owner, "A");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, ?)",
                other, owner, "B");
        jdbc.update("insert into transaction_series(id, wallet_id, description, kind, mode, "
                        + "amount, first_date, interval_unit, interval_count, occurrence_count, "
                        + "goal_code) "
                        + "values (?, ?, 'Aluguel', 'EXPENSE', 'INSTALLMENTS', 100, "
                        + "'2026-01-31', 'MONTH', 1, 3, 'FIXED_COSTS')", series, wallet);
        jdbc.update("insert into cash_transaction(id, wallet_id, description, kind, amount, "
                        + "planned_date, goal_code, series_id, occurrence_index) "
                        + "values (?, ?, 'Aluguel', 'EXPENSE', 33.34, '2026-01-31', "
                        + "'FIXED_COSTS', ?, 1)", UUID.randomUUID(), wallet, series);
        assertThatThrownBy(() -> jdbc.update("insert into cash_transaction(id, wallet_id, "
                        + "description, kind, amount, planned_date, goal_code, series_id, "
                        + "occurrence_index) values (?, ?, 'Duplicada', 'EXPENSE', 33.34, "
                        + "'2026-01-31', 'FIXED_COSTS', ?, 1)",
                UUID.randomUUID(), wallet, series))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into cash_transaction(id, wallet_id, "
                        + "description, kind, amount, planned_date, goal_code, series_id, "
                        + "occurrence_index) values (?, ?, 'Estranha', 'EXPENSE', 33.34, "
                        + "'2026-01-31', 'FIXED_COSTS', ?, 2)",
                UUID.randomUUID(), other, series))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
