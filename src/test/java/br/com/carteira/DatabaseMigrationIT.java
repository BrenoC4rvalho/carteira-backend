package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest
class DatabaseMigrationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void newDatabaseReceivesAuditSchema() {
        assertThat(jdbc.queryForObject("select count(*) from audit_event", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '1' "
                        + "and success = true", Integer.class))
                .isEqualTo(1);
    }
}
