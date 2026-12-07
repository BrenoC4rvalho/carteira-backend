package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CardService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;

    CardService(JdbcTemplate jdbc, WalletAccess access, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    CardView create(UUID actor, UUID walletId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (input == null || input.name() == null || input.name().isBlank()
                || input.name().length() > 100 || input.creditLimit() == null
                || input.creditLimit().signum() <= 0 || input.creditLimit().scale() > 2
                || input.closingDay() == null || input.closingDay() < 1
                || input.closingDay() > 31 || input.dueDay() == null
                || input.dueDay() < 1 || input.dueDay() > 31) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD",
                    "Card name, positive limit and cycle days are required");
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into payment_card(id, wallet_id, name, credit_limit, "
                        + "closing_day, due_day) values (?, ?, ?, ?, ?, ?)",
                id, walletId, input.name().trim(), input.creditLimit(),
                input.closingDay(), input.dueDay());
        audit.record(actor, walletId, "CARD_CREATED", "payment_card", id, "{}");
        return get(actor, walletId, id);
    }

    @Transactional
    CardView change(UUID actor, UUID walletId, UUID cardId, String ifMatch,
            Change input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<CardRow> rows = jdbc.query("select name, credit_limit, closing_day, due_day, "
                        + "version from payment_card where wallet_id = ? and id = ? for update",
                (rs, row) -> new CardRow(rs.getString(1), rs.getBigDecimal(2),
                        rs.getInt(3), rs.getInt(4), rs.getLong(5)), walletId, cardId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        CardRow row = rows.getFirst();
        VersionGuard.check(ifMatch, row.version());
        if (input == null || input.name() == null && input.creditLimit() == null
                || input.closingDay() != null || input.dueDay() != null
                || input.name() != null && (input.name().isBlank()
                    || input.name().length() > 100)
                || input.creditLimit() != null && (input.creditLimit().signum() <= 0
                    || input.creditLimit().scale() > 2)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD",
                    "Provide a valid card name or positive limit");
        }
        jdbc.update("update payment_card set name = ?, credit_limit = ?, "
                        + "version = version + 1 where wallet_id = ? and id = ?",
                input.name() == null ? row.name() : input.name().trim(),
                input.creditLimit() == null ? row.limit() : input.creditLimit(),
                walletId, cardId);
        audit.record(actor, walletId, "CARD_UPDATED", "payment_card", cardId, "{}");
        return get(actor, walletId, cardId);
    }

    List<CardView> list(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        return jdbc.query("select id from payment_card where wallet_id = ? order by name, id",
                (rs, row) -> (UUID) rs.getObject(1), walletId)
                .stream().map(id -> get(actor, walletId, id)).toList();
    }

    CardView get(UUID actor, UUID walletId, UUID cardId) {
        access.requireMember(actor, walletId);
        List<CardRow> rows = jdbc.query("select name, credit_limit, closing_day, due_day, "
                        + "version from payment_card where wallet_id = ? and id = ?",
                (rs, row) -> new CardRow(rs.getString(1), rs.getBigDecimal(2),
                        rs.getInt(3), rs.getInt(4), rs.getLong(5)), walletId, cardId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND",
                    "Card not found");
        }
        CardRow row = rows.getFirst();
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        LocalDate closing = CardCalendar.closingFor(today, row.closingDay());
        LocalDate due = CardCalendar.dueFor(closing, row.dueDay());
        BigDecimal used = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from card_purchase where wallet_id = ? and card_id = ?",
                BigDecimal.class, walletId, cardId).setScale(2);
        BigDecimal available = row.limit().subtract(used);
        return new CardView(cardId, walletId, row.name(), row.limit(),
                row.closingDay(), row.dueDay(), row.version(), used, available,
                available.signum() < 0,
                new Cycle(YearMonth.from(closing).toString(), closing, due,
                        today.isAfter(closing) ? "CLOSED" : "OPEN", "EMPTY",
                        BigDecimal.ZERO.setScale(2)));
    }

    record Input(String name, BigDecimal creditLimit, Integer closingDay, Integer dueDay) {
    }

    record Change(String name, BigDecimal creditLimit, Integer closingDay, Integer dueDay) {
    }

    record Cycle(String closingMonth, LocalDate closingDate, LocalDate dueDate,
                 String cycleStatus, String paymentStatus,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openBalance) {
    }

    record CardView(UUID id, UUID walletId, String name,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal creditLimit,
                    int closingDay, int dueDay, long version,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal usedLimit,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal availableLimit,
                    boolean overLimit, Cycle currentCycle) {
    }

    private record CardRow(String name, BigDecimal limit, int closingDay, int dueDay,
                           long version) {
    }
}
