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
class WalletForeignKeysIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void databaseRejectsReferencesToAnotherWallet() {
        UUID owner = UUID.randomUUID();
        UUID walletA = UUID.randomUUID();
        UUID walletB = UUID.randomUUID();
        UUID accountA = UUID.randomUUID();
        UUID categoryA = UUID.randomUUID();
        UUID cardA = UUID.randomUUID();
        UUID cardB = UUID.randomUUID();
        UUID invoiceA = UUID.randomUUID();

        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, ?)",
                walletA, owner, "A");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, ?)",
                walletB, owner, "B");
        jdbc.update("insert into bank_account(id, wallet_id, name) values (?, ?, ?)",
                accountA, walletA, "Conta A");
        jdbc.update("insert into category(id, wallet_id, name, normalized_name) values (?, ?, ?, ?)",
                categoryA, walletA, "Casa", "casa");
        jdbc.update("insert into payment_card(id, wallet_id, name, credit_limit, closing_day, due_day) "
                        + "values (?, ?, ?, 1000, 3, 10)", cardA, walletA, "Cartão A");
        jdbc.update("insert into payment_card(id, wallet_id, name, credit_limit, closing_day, due_day) "
                        + "values (?, ?, ?, 1000, 3, 10)", cardB, walletB, "Cartão B");
        jdbc.update("insert into invoice(id, wallet_id, card_id, closing_month, closing_date, "
                        + "due_date) values (?, ?, ?, '2026-12', '2026-12-03', '2026-12-10')",
                invoiceA, walletA, cardA);

        assertThatThrownBy(() -> jdbc.update(
                "insert into cash_transaction(id, wallet_id, description, kind, amount, "
                        + "planned_date, suggested_account_id) "
                        + "values (?, ?, 'Despesa', 'EXPENSE', 10, '2026-12-06', ?)",
                UUID.randomUUID(), walletB, accountA))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into cash_transaction(id, wallet_id, description, kind, amount, "
                        + "planned_date, category_id) "
                        + "values (?, ?, 'Despesa', 'EXPENSE', 10, '2026-12-06', ?)",
                UUID.randomUUID(), walletB, categoryA))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into card_purchase(id, wallet_id, card_id, invoice_id, description, amount, "
                        + "purchase_date) values (?, ?, ?, ?, 'Compra', 10, '2026-12-06')",
                UUID.randomUUID(), walletB, cardB, invoiceA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
