package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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

    @Test
    void upgradesExistingUsersAccountsAndCardsFromVersion30() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("30").load().migrate();
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        var old = new JdbcTemplate(source);
        UUID user = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)",
                user, user + "@example.test", "old-hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".bank_account(id,wallet_id,name) values (?,?,?)", account, wallet, "Old");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) "
                + "values (?,?,?,100,10,20)", card, wallet, "Old");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).load().migrate();
        assertThat(old.queryForObject("select name from " + schema + ".app_user where id = ?", String.class, user))
                .isNull();
        assertThat(old.queryForObject("select account_type from " + schema + ".bank_account where id = ?",
                String.class, account)).isEqualTo("CHECKING");
        assertThat(old.queryForObject("select brand from " + schema + ".payment_card where id = ?", String.class, card))
                .isNull();
    }
}
