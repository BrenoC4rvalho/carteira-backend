package br.com.carteira.accounts;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TransferService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    TransferService(JdbcTemplate jdbc, WalletAccess access, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    TransferView create(UUID actor, UUID walletId, UUID sourceId, UUID destinationId,
            BigDecimal amount, LocalDate date, String rawDescription) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (sourceId == null || destinationId == null || sourceId.equals(destinationId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TRANSFER_ACCOUNTS",
                    "Source and destination must be distinct accounts");
        }
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
                || amount.precision() - amount.scale() > 17) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT",
                    "Transfer amount must be positive BRL with two decimal places");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (date != null && !date.equals(today)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EFFECTIVE_DATE",
                    "Transfer date must be wallet-local today");
        }
        date = today;
        String description = rawDescription == null || rawDescription.isBlank()
                ? "Transferência" : rawDescription.trim();
        if (description.length() > 255) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DESCRIPTION", "Description is too long");
        }
        List<AccountState> accounts = jdbc.query("select id, opening_date, status "
                        + "from bank_account where wallet_id = ? and id in (?, ?) "
                        + "order by id for update",
                (rs, row) -> new AccountState((UUID) rs.getObject(1),
                        rs.getObject(2, LocalDate.class), rs.getString(3)),
                walletId, sourceId, destinationId);
        if (accounts.size() != 2) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                    "Both accounts must belong to the wallet");
        }
        for (AccountState account : accounts) {
            if (!account.status().equals("ACTIVE")) {
                throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ARCHIVED",
                        "Both accounts must be active");
            }
            if (date.isBefore(account.openingDate())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "EFFECT_BEFORE_OPENING", "Transfer precedes account opening");
            }
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into bank_transfer (id, wallet_id, source_account_id, "
                        + "destination_account_id, amount, effective_date, actor_user_id, description) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?)", id, walletId,
                sourceId, destinationId, amount, date, actor, description);
        postLeg(walletId, sourceId, id, "TRANSFER_OUT", amount.negate(), date, actor);
        postLeg(walletId, destinationId, id, "TRANSFER_IN", amount, date, actor);
        audit.record(actor, walletId, "TRANSFER_CREATED", "bank_transfer", id, "{}");
        return new TransferView(id, walletId, sourceId, destinationId, amount, date,
                false, null, description);
    }

    TransferPage list(UUID actor, UUID walletId, int page, int size) {
        access.requireMember(actor, walletId);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        Long total = jdbc.queryForObject("select count(*) from bank_transfer "
                + "where wallet_id = ?", Long.class, walletId);
        List<TransferView> items = jdbc.query("select id, wallet_id, source_account_id, "
                        + "destination_account_id, amount, effective_date, "
                        + "reversed_at is not null, reversal_date, description from bank_transfer "
                        + "where wallet_id = ? order by effective_date, id limit ? offset ?",
                (rs, row) -> new TransferView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        (UUID) rs.getObject(4), rs.getBigDecimal(5),
                        rs.getObject(6, LocalDate.class), rs.getBoolean(7),
                        rs.getObject(8, LocalDate.class), rs.getString(9)), walletId, size, (long) page * size);
        return new TransferPage(items, total == null ? 0 : total, page, size);
    }

    @Transactional
    TransferView reverse(UUID actor, UUID walletId, UUID transferId, LocalDate reversalDate) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<TransferView> found = jdbc.query("select id, wallet_id, source_account_id, "
                        + "destination_account_id, amount, effective_date, "
                        + "reversed_at is not null, reversal_date, description from bank_transfer "
                        + "where wallet_id = ? and id = ? for update",
                (rs, row) -> new TransferView((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        (UUID) rs.getObject(4), rs.getBigDecimal(5),
                        rs.getObject(6, LocalDate.class), rs.getBoolean(7),
                        rs.getObject(8, LocalDate.class), rs.getString(9)), walletId, transferId);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND",
                    "Transfer not found");
        }
        TransferView transfer = found.getFirst();
        if (transfer.reversed()) {
            throw new ApiException(HttpStatus.CONFLICT, "TRANSFER_ALREADY_REVERSED",
                    "Transfer was already reversed");
        }
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        if (reversalDate == null || reversalDate.isBefore(transfer.effectiveDate())
                || reversalDate.isAfter(today)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REVERSAL_DATE",
                    "Reversal date must be between transfer date and wallet-local today");
        }
        List<String> statuses = jdbc.query("select status from bank_account where "
                        + "wallet_id = ? and id in (?, ?) order by id for update",
                (rs, row) -> rs.getString(1), walletId,
                transfer.sourceAccountId(), transfer.destinationAccountId());
        if (statuses.size() != 2 || statuses.stream().anyMatch(s -> !s.equals("ACTIVE"))) {
            throw new ApiException(HttpStatus.CONFLICT, "ACCOUNT_ARCHIVED",
                    "Reactivate both accounts before reversing");
        }
        postLeg(walletId, transfer.sourceAccountId(), transferId,
                "TRANSFER_REVERSAL_IN", transfer.amount(), reversalDate, actor);
        postLeg(walletId, transfer.destinationAccountId(), transferId,
                "TRANSFER_REVERSAL_OUT", transfer.amount().negate(), reversalDate, actor);
        jdbc.update("update bank_transfer set reversed_at = now(), reversal_date = ? "
                + "where wallet_id = ? and id = ?", reversalDate, walletId, transferId);
        audit.record(actor, walletId, "TRANSFER_REVERSED", "bank_transfer", transferId, "{}");
        return new TransferView(transferId, walletId, transfer.sourceAccountId(),
                transfer.destinationAccountId(), transfer.amount(),
                transfer.effectiveDate(), true, reversalDate, transfer.description());
    }

    private void postLeg(UUID walletId, UUID accountId, UUID transferId,
            String type, BigDecimal delta, LocalDate date, UUID actor) {
        jdbc.update("insert into bank_entry (id, wallet_id, account_id, entry_type, delta, "
                        + "effective_date, reference_type, reference_id, actor_user_id) "
                        + "values (?, ?, ?, ?, ?, ?, 'TRANSFER', ?, ?)",
                UUID.randomUUID(), walletId, accountId, type, delta, date,
                transferId, actor);
    }

    private record AccountState(UUID id, LocalDate openingDate, String status) {
    }

    record TransferView(UUID id, UUID walletId, UUID sourceAccountId,
                        UUID destinationAccountId,
                        @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                        LocalDate effectiveDate, boolean reversed,
                        LocalDate reversalDate, String description) {
    }

    record TransferPage(List<TransferView> items, long total, int page, int size) {
    }
}
