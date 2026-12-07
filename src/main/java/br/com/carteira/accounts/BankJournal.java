package br.com.carteira.accounts;

import br.com.carteira.ApiException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class BankJournal {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BankJournal(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void postSettlement(UUID actor, UUID walletId, UUID accountId,
            UUID settlementId, BigDecimal amount, LocalDate date, boolean income) {
        List<LocalDate> openingDates = jdbc.query("select opening_date from bank_account "
                        + "where wallet_id = ? and id = ? and status = 'ACTIVE' for update",
                (rs, row) -> rs.getObject(1, LocalDate.class), walletId, accountId);
        if (openingDates.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE",
                    "Choose an active account in this wallet");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (date == null || date.isBefore(openingDates.getFirst()) || date.isAfter(today)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_SETTLEMENT_DATE", "Settlement date must be between opening and today");
        }
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, ?, ?, ?, 'CASH_SETTLEMENT', ?, ?)",
                UUID.randomUUID(), walletId, accountId,
                income ? "SETTLEMENT_IN" : "SETTLEMENT_OUT",
                income ? amount : amount.negate(), date, settlementId, actor);
    }

    public void postCardPayment(UUID actor, UUID walletId, UUID accountId,
            UUID paymentId, BigDecimal amount, LocalDate date) {
        List<LocalDate> openingDates = jdbc.query("select opening_date from bank_account "
                        + "where wallet_id = ? and id = ? and status = 'ACTIVE' for update",
                (rs, row) -> rs.getObject(1, LocalDate.class), walletId, accountId);
        if (openingDates.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE",
                    "Choose an active account in this wallet");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (date == null || date.isBefore(openingDates.getFirst()) || date.isAfter(today)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_PAYMENT_DATE", "Payment date must be between opening and today");
        }
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, 'CARD_PAYMENT_OUT', ?, ?, 'CARD_PAYMENT', ?, ?)",
                UUID.randomUUID(), walletId, accountId, amount.negate(), date,
                paymentId, actor);
    }

    public void reverseCardPayment(UUID actor, UUID walletId, UUID accountId,
            UUID paymentId, BigDecimal amount, LocalDate originalDate,
            LocalDate reversalDate) {
        List<LocalDate> openingDates = jdbc.query("select opening_date from bank_account "
                        + "where wallet_id = ? and id = ? and status = 'ACTIVE' for update",
                (rs, row) -> rs.getObject(1, LocalDate.class), walletId, accountId);
        if (openingDates.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE",
                    "Reactivate the account before reversing the payment");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (reversalDate == null || reversalDate.isBefore(originalDate)
                || reversalDate.isBefore(openingDates.getFirst()) || reversalDate.isAfter(today)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_REVERSAL_DATE", "Reversal must follow the payment date");
        }
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, 'CARD_PAYMENT_REVERSE', ?, ?, "
                        + "'CARD_PAYMENT_REVERSAL', ?, ?)",
                UUID.randomUUID(), walletId, accountId, amount, reversalDate,
                paymentId, actor);
    }

    public void reverseSettlement(UUID actor, UUID walletId, UUID accountId,
            UUID settlementId, BigDecimal amount, LocalDate originalDate,
            LocalDate reversalDate, boolean originalIncome) {
        List<LocalDate> openingDates = jdbc.query("select opening_date from bank_account "
                        + "where wallet_id = ? and id = ? and status = 'ACTIVE' for update",
                (rs, row) -> rs.getObject(1, LocalDate.class), walletId, accountId);
        if (openingDates.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE",
                    "Reactivate the account before reversing this settlement");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (reversalDate == null || reversalDate.isBefore(originalDate)
                || reversalDate.isBefore(openingDates.getFirst()) || reversalDate.isAfter(today)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_REVERSAL_DATE", "Reversal date must follow the original effect");
        }
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, ?, ?, ?, 'CASH_SETTLEMENT_REVERSAL', ?, ?)",
                UUID.randomUUID(), walletId, accountId,
                originalIncome ? "SETTLEMENT_REVERSAL_OUT" : "SETTLEMENT_REVERSAL_IN",
                originalIncome ? amount.negate() : amount, reversalDate, settlementId, actor);
    }
}
