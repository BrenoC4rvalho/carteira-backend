package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        assertThat(jdbc.queryForObject("select to_regclass('public.subcategory')", String.class)).isNull();
    }

    @Test
    void cardAlertMigrationPreservesLegacySeriesAndCashAlerts() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).schemas(schema).target("47").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID user = UUID.randomUUID(), wallet = UUID.randomUUID(), card = UUID.randomUUID(), other = UUID.randomUUID(), series = UUID.randomUUID(), cash = UUID.randomUUID(), alert = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)", user, user + "@example.test", "hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) values (?,?,?,100,10,20)", other, wallet, "Other");
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,first_date,interval_unit,interval_count,goal_code,installments) values (?,?,?,'RECURRING','Legacy',300,'2027-01-01','MONTH',1,'COMFORT',3)", series, wallet, card);
        old.update("insert into " + schema + ".transaction_series(id,wallet_id,description,kind,mode,amount,first_date,interval_unit,interval_count,goal_code) values (?,?,'Cash','EXPENSE','RECURRING',100,'2027-01-01','MONTH',1,'COMFORT')", cash, wallet);
        old.update("insert into " + schema + ".series_alert(id,wallet_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount,difference) values (?,?,?,1,1,'2027-01-01',100,120,20)", alert, wallet, cash);
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).schemas(schema).load().migrate();
        assertThat(old.queryForObject("select installments from " + schema + ".card_purchase_series where id = ?", Integer.class, series)).isEqualTo(3);
        assertThat(old.queryForObject("select count(*) from " + schema + ".series_alert where id = ?", Integer.class, alert)).isEqualTo(1);
        assertThatThrownBy(() -> old.update("insert into " + schema + ".card_series_price_change(wallet_id,card_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount) values (?,?,?,1,1,'2027-01-01',100,120)", wallet, other, series)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void upgradesLegacyTransfersWithEstimatedAccountTypes() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("46").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID user = UUID.randomUUID(), wallet = UUID.randomUUID(), checking = UUID.randomUUID(), investment = UUID.randomUUID(), transfer = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)", user, user + "@example.test", "hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".bank_account(id,wallet_id,name,account_type) values (?,?,?,'CHECKING')", checking, wallet, "Checking");
        old.update("insert into " + schema + ".bank_account(id,wallet_id,name,account_type) values (?,?,?,'INVESTMENT')", investment, wallet, "Investment");
        old.update("insert into " + schema + ".bank_transfer(id,wallet_id,source_account_id,destination_account_id,amount,effective_date,actor_user_id) values (?,?,?,?,20,'2026-12-01',?)", transfer, wallet, checking, investment, user);
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).schemas(schema).load().migrate();
        assertThat(old.queryForObject("select classification_estimated from " + schema + ".bank_transfer where id = ?", Boolean.class, transfer)).isTrue();
        old.update("update " + schema + ".bank_account set account_type = 'CHECKING' where id = ?", investment);
        assertThat(old.queryForObject("select destination_account_type from " + schema + ".bank_transfer where id = ?", String.class, transfer)).isEqualTo("INVESTMENT");
    }

    @Test
    void upgradesCardRecurrenceToOneInstallmentWithoutChangingExistingPurchases() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("44").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        UUID user = UUID.randomUUID(), wallet = UUID.randomUUID(), card = UUID.randomUUID(), series = UUID.randomUUID();
        UUID invoice = UUID.randomUUID(), purchase = UUID.randomUUID(), group = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)", user, user + "@example.test", "hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,first_date,interval_unit,interval_count,goal_code) values (?,?,?,'RECURRING','Old',20,'2027-01-01','MONTH',1,'COMFORT')", series, wallet, card);
        old.update("insert into " + schema + ".invoice(id,wallet_id,card_id,closing_month,closing_date,due_date) values (?,?,?,'2027-01','2027-01-10','2027-01-20')", invoice, wallet, card);
        old.update("insert into " + schema + ".card_purchase(id,wallet_id,card_id,invoice_id,description,amount,purchase_date,goal_code,purchase_group_id,series_id,occurrence_index) values (?,?,?,?,'Old',20,'2027-01-01','COMFORT',?,?,1)", purchase, wallet, card, invoice, group, series);
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).schemas(schema).load().migrate();
        assertThat(old.queryForObject("select purchase_group_id from " + schema + ".card_purchase where id = ?", UUID.class, purchase)).isEqualTo(group);
        assertThat(old.queryForObject("select amount from " + schema + ".card_purchase where id = ?", java.math.BigDecimal.class, purchase)).isEqualByComparingTo("20.00");
        assertThat(old.queryForObject("select installments from " + schema + ".card_purchase_series where id = ?", Integer.class, series)).isEqualTo(1);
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

    @Test
    void upgradesLegacySubcategoryReferencesWithoutLosingTransactions() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("41").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        UUID user = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        UUID transaction = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        UUID cashSeries = UUID.randomUUID();
        UUID cardSeries = UUID.randomUUID();
        UUID cashRevision = UUID.randomUUID();
        UUID cardRevision = UUID.randomUUID();
        UUID audit = UUID.randomUUID();
        UUID export = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)",
                user, user + "@example.test", "old-hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                category, wallet, "Food", "food");
        old.update("insert into " + schema + ".subcategory(id,wallet_id,category_id,name,normalized_name) "
                + "values (?,?,?,?,?)", child, wallet, category, "Market", "market");
        old.update("insert into " + schema + ".cash_transaction(id,wallet_id,description,kind,amount,planned_date,"
                + "goal_code,category_id,subcategory_id) values (?,?,'Market','EXPENSE',25,'2027-01-01',"
                + "'COMFORT',?,?)", transaction, wallet, category, child);
        old.update("insert into " + schema + ".bank_account(id,wallet_id,name) values (?,?,?)", account, wallet, "Bank");
        old.update("insert into " + schema + ".cash_settlement(id,wallet_id,transaction_id,account_id,amount,"
                + "effective_date,actor_user_id) values (?,?,?,?,25,'2027-01-01',?)",
                UUID.randomUUID(), wallet, transaction, account, user);
        old.update("insert into " + schema + ".bank_entry(id,wallet_id,account_id,entry_type,delta,effective_date,"
                + "reference_type,reference_id,actor_user_id) values (?,?,?,'TEST',-25,'2027-01-01','TEST',?,?)",
                UUID.randomUUID(), wallet, account, transaction, user);
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) "
                + "values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".invoice(id,wallet_id,card_id,closing_month,closing_date,due_date) "
                + "values (?,?,?,'2027-01','2027-01-10','2027-01-20')", invoice, wallet, card);
        old.update("insert into " + schema + ".card_purchase(id,wallet_id,card_id,invoice_id,description,amount,"
                + "purchase_date,goal_code,category_id,subcategory_id) values (?,?,?,?,'Market',30,'2027-01-01',"
                + "'COMFORT',?,?)", purchase, wallet, card, invoice, category, child);
        old.update("insert into " + schema + ".transaction_series(id,wallet_id,description,kind,mode,amount,first_date,"
                + "interval_unit,interval_count,goal_code,category_id,subcategory_id) values "
                + "(?,?,'Cash series','EXPENSE','RECURRING',10,'2027-01-01','MONTH',1,'COMFORT',?,?)",
                cashSeries, wallet, category, child);
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,"
                + "first_date,interval_unit,interval_count,goal_code,subcategory_id) values "
                + "(?,?,?,'RECURRING','Card series',20,'2027-01-01','MONTH',1,'COMFORT',?)",
                cardSeries, wallet, card, child);
        old.update("insert into " + schema + ".cash_series_metadata_revision(id,wallet_id,series_id,start_index,"
                + "revision_number,description,goal_code,category_id,subcategory_id) values "
                + "(?,?,?,1,1,'Cash revision','COMFORT',?,?)", cashRevision, wallet, cashSeries, category, child);
        old.update("insert into " + schema + ".card_series_metadata_revision(id,wallet_id,series_id,start_index,"
                + "revision_number,individual,description,goal_code,category_id,subcategory_id) values "
                + "(?,?,?,1,1,false,'Card revision','COMFORT',?,?)", cardRevision, wallet, cardSeries, category, child);
        old.update("insert into " + schema + ".audit_event(id,actor_user_id,wallet_id,action,target_type,target_id,"
                + "changes,occurred_at) values (?,?,?,'TEST','transaction',?,cast(? as jsonb),now())",
                audit, user, wallet, transaction, "{\"subcategoryName\":\"Market\"}");
        old.update("insert into " + schema + ".category_export(id,source_wallet_id,author_user_id,token_hash,snapshot,"
                + "created_at,expires_at) values (?,?,?, ?,cast(? as jsonb),now(),now() + interval '1 day')",
                export, wallet, user, "a".repeat(64), "[{\"name\":\"Food\",\"subcategories\":[\"Market\"]}]");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).load().migrate();
        assertThat(old.queryForObject("select category_id from " + schema + ".cash_transaction where id = ?",
                UUID.class, transaction)).isEqualTo(category);
        assertThat(old.queryForObject("select amount from " + schema + ".cash_transaction where id = ?",
                java.math.BigDecimal.class, transaction)).isEqualByComparingTo("25.00");
        for (String table : new String[] {"transaction_series", "card_purchase", "card_purchase_series",
                "cash_series_metadata_revision", "card_series_metadata_revision"}) {
            assertThat(old.queryForObject("select category_id from " + schema + "." + table,
                    UUID.class)).isEqualTo(category);
        }
        assertThat(old.queryForObject("select sum(delta) from " + schema + ".bank_entry where wallet_id = ?",
                java.math.BigDecimal.class, wallet)).isEqualByComparingTo("-25.00");
        assertThat(old.queryForObject("select sum(amount) from " + schema + ".cash_settlement where transaction_id = ?",
                java.math.BigDecimal.class, transaction)).isEqualByComparingTo("25.00");
        assertThat(old.queryForObject("select sum(amount) from " + schema + ".card_purchase where invoice_id = ?",
                java.math.BigDecimal.class, invoice)).isEqualByComparingTo("30.00");
        assertThat(old.queryForObject("select changes::text from " + schema + ".audit_event where id = ?",
                String.class, audit)).contains("subcategoryName", "Market");
        assertThat(old.queryForObject("select snapshot::text from " + schema + ".category_export where id = ?",
                String.class, export)).contains("Market", "subcategories");
        assertThat(old.queryForObject("select to_regclass(?)", String.class, schema + ".subcategory")).isNull();
    }

    @Test
    void preflightMapsMissingCardCategoryToSameWalletParent() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("41").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        UUID user = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UUID series = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)",
                user, user + "@example.test", "old-hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                category, wallet, "Food", "food");
        old.update("insert into " + schema + ".subcategory(id,wallet_id,category_id,name,normalized_name) "
                + "values (?,?,?,?,?)", child, wallet, category, "Market", "market");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) "
                + "values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,"
                + "first_date,interval_unit,interval_count,goal_code,subcategory_id) values "
                + "(?,?,?,'RECURRING','Series',20,'2027-01-01','MONTH',1,'COMFORT',?)",
                series, wallet, card, child);
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("42").load().migrate();
        assertThat(old.queryForObject("select category_id from " + schema + ".card_purchase_series where id = ?",
                UUID.class, series)).isEqualTo(category);
        assertThat(old.queryForObject("select subcategory_id from " + schema + ".card_purchase_series where id = ?",
                UUID.class, series)).isEqualTo(child);
    }

    @Test
    void migrationRejectsIncompatibleSubcategoryBeforeDroppingData() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("41").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        UUID user = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UUID series = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)",
                user, user + "@example.test", "old-hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                category, wallet, "Food", "food");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                other, wallet, "Other", "other");
        old.update("insert into " + schema + ".subcategory(id,wallet_id,category_id,name,normalized_name) "
                + "values (?,?,?,?,?)", child, wallet, category, "Market", "market");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) "
                + "values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,"
                + "first_date,interval_unit,interval_count,goal_code,category_id,subcategory_id) values "
                + "(?,?,?,'RECURRING','Series',20,'2027-01-01','MONTH',1,'COMFORT',?,?)",
                series, wallet, card, other, child);
        assertThatThrownBy(() -> Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).load().migrate()).hasMessageContaining("subcategory");
        assertThat(old.queryForObject("select to_regclass(?)", String.class, schema + ".subcategory"))
                .isNotNull();
        assertThat(old.queryForObject("select category_id from " + schema + ".card_purchase_series where id = ?",
                UUID.class, series)).isEqualTo(other);
    }

    @Test
    void destructiveMigrationRechecksWritesAfterPreflight() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).target("42").load().migrate();
        var old = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()));
        UUID user = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        UUID parent = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        UUID card = UUID.randomUUID();
        UUID series = UUID.randomUUID();
        old.update("insert into " + schema + ".app_user(id,email,password_hash) values (?,?,?)",
                user, user + "@example.test", "old-hash");
        old.update("insert into " + schema + ".wallet(id,owner_user_id,name) values (?,?,?)", wallet, user, "Old");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                parent, wallet, "Food", "food");
        old.update("insert into " + schema + ".category(id,wallet_id,name,normalized_name) values (?,?,?,?)",
                other, wallet, "Other", "other");
        old.update("insert into " + schema + ".subcategory(id,wallet_id,category_id,name,normalized_name) "
                + "values (?,?,?,?,?)", child, wallet, parent, "Market", "market");
        old.update("insert into " + schema + ".payment_card(id,wallet_id,name,credit_limit,closing_day,due_day) "
                + "values (?,?,?,100,10,20)", card, wallet, "Card");
        old.update("insert into " + schema + ".card_purchase_series(id,wallet_id,card_id,mode,description,amount,"
                + "first_date,interval_unit,interval_count,goal_code,category_id,subcategory_id) values "
                + "(?,?,?,'RECURRING','Series',20,'2027-01-01','MONTH',1,'COMFORT',?,?)",
                series, wallet, card, other, child);
        assertThatThrownBy(() -> Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas(schema).load().migrate()).hasMessageContaining("subcategory");
        assertThat(old.queryForObject("select to_regclass(?)", String.class, schema + ".subcategory")).isNotNull();
        assertThat(old.queryForObject("select subcategory_id from " + schema + ".card_purchase_series where id = ?",
                UUID.class, series)).isEqualTo(child);
    }
}
