package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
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
class CardService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;
    private final Clock clock;
    private final InvoiceService invoices;
    private final CardSeriesService series;

    CardService(JdbcTemplate jdbc, WalletAccess access, AuditService audit, Clock clock,
            InvoiceService invoices, CardSeriesService series) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
        this.invoices = invoices;
        this.series = series;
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
        validateMetadata(walletId, input.brand(), input.lastFourDigits(), input.defaultAccountId());
        UUID id = UUID.randomUUID();
        jdbc.update("insert into payment_card(id, wallet_id, name, credit_limit, "
                        + "closing_day, due_day) values (?, ?, ?, ?, ?, ?)",
                id, walletId, input.name().trim(), input.creditLimit(),
                input.closingDay(), input.dueDay());
        jdbc.update("update payment_card set brand = ?, last_four_digits = ?, default_account_id = ? "
                        + "where wallet_id = ? and id = ?",
                input.brand(), input.lastFourDigits(), input.defaultAccountId(), walletId, id);
        jdbc.update("insert into card_cycle_configuration (wallet_id, card_id, "
                        + "card_version, effective_from, closing_day, due_day) "
                        + "values (?, ?, 0, '0001-01-01', ?, ?)",
                walletId, id, input.closingDay(), input.dueDay());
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
                    && input.closingDay() == null && input.dueDay() == null
                    && input.brand() == null && input.lastFourDigits() == null && input.defaultAccountId() == null
                || input.name() != null && (input.name().isBlank()
                    || input.name().length() > 100)
                || input.creditLimit() != null && (input.creditLimit().signum() <= 0
                    || input.creditLimit().scale() > 2)
                || (input.closingDay() == null) != (input.dueDay() == null)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD",
                    "Provide a valid card name or positive limit");
        }
        validateMetadata(walletId, input.brand(), input.lastFourDigits(), input.defaultAccountId());
        ConfigurationPreview preview = input.closingDay() == null ? null
                : preview(actor, walletId, cardId, input.closingDay(), input.dueDay());
        jdbc.update("update payment_card set name = ?, credit_limit = ?, "
                        + "closing_day = ?, due_day = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?",
                input.name() == null ? row.name() : input.name().trim(),
                input.creditLimit() == null ? row.limit() : input.creditLimit(),
                preview == null ? row.closingDay() : input.closingDay(),
                preview == null ? row.dueDay() : input.dueDay(),
                walletId, cardId);
        jdbc.update("update payment_card set brand = coalesce(?, brand), "
                        + "last_four_digits = coalesce(?, last_four_digits), "
                        + "default_account_id = coalesce(?, default_account_id) where wallet_id = ? and id = ?",
                input.brand(), input.lastFourDigits(), input.defaultAccountId(), walletId, cardId);
        if (preview != null) {
            jdbc.update("insert into card_cycle_configuration (wallet_id, card_id, "
                            + "card_version, effective_from, closing_day, due_day) "
                            + "values (?, ?, ?, ?, ?, ?)", walletId, cardId,
                    row.version() + 1, preview.effectiveFrom(), input.closingDay(),
                    input.dueDay());
        }
        audit.record(actor, walletId, "CARD_UPDATED", "payment_card", cardId, "{}");
        return get(actor, walletId, cardId);
    }

    ConfigurationPreview preview(UUID actor, UUID walletId, UUID cardId,
            Integer closingDay, Integer dueDay) {
        access.requireMember(actor, walletId);
        if (closingDay == null || closingDay < 1 || closingDay > 31
                || dueDay == null || dueDay < 1 || dueDay > 31) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CARD_CYCLE",
                    "Closing and due days must be between 1 and 31");
        }
        CardView card = get(actor, walletId, cardId);
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        LocalDate currentClosing = CardCalendar.closingFor(today, card.closingDay());
        LocalDate currentStart = CardCalendar.closingFor(
                currentClosing.minusMonths(1).withDayOfMonth(1), card.closingDay())
                .plusDays(1);
        LocalDate lastPersisted = jdbc.queryForObject("select max(closing_date) "
                        + "from invoice where wallet_id = ? and card_id = ?",
                LocalDate.class, walletId, cardId);
        LocalDate effective = lastPersisted == null ? currentStart
                : currentStart.isAfter(lastPersisted) ? currentStart
                : lastPersisted.plusDays(1);
        LocalDate firstClosing = CardCalendar.closingFor(effective, closingDay);
        return new ConfigurationPreview(effective, firstClosing,
                CardCalendar.dueFor(firstClosing, dueDay));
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
        List<Configuration> active = jdbc.query("select closing_day, due_day "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and effective_from <= ? order by effective_from desc, "
                        + "card_version desc limit 1",
                (rs, number) -> new Configuration(rs.getInt(1), rs.getInt(2)),
                walletId, cardId, today);
        Configuration config = active.isEmpty()
                ? new Configuration(row.closingDay(), row.dueDay()) : active.getFirst();
        LocalDate closing = CardCalendar.closingFor(today, config.closingDay());
        LocalDate due = CardCalendar.dueFor(closing, config.dueDay());
        List<LocalDate> latestConfig = jdbc.query("select effective_from "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and card_version > 0 order by card_version desc limit 1",
                (rs, number) -> rs.getDate(1).toLocalDate(), walletId, cardId);
        BigDecimal charges = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from card_purchase where wallet_id = ? and card_id = ? "
                        + "and cancelled_at is null",
                BigDecimal.class, walletId, cardId);
        BigDecimal payments = jdbc.queryForObject("select coalesce(sum(p.amount), 0) "
                        + "from invoice_payment p join invoice i on i.id = p.invoice_id "
                        + "where i.wallet_id = ? and i.card_id = ? "
                        + "and p.reversed_at is null",
                BigDecimal.class, walletId, cardId);
        BigDecimal used = charges.subtract(payments).setScale(2);
        BigDecimal available = row.limit().subtract(used);
        InvoiceService.InvoiceSummary current = invoices.current(walletId, cardId,
                closing, due, today);
        CardMetadata metadata = jdbc.queryForObject("select brand, last_four_digits, default_account_id "
                        + "from payment_card where wallet_id = ? and id = ?",
                (rs, number) -> new CardMetadata(rs.getString(1), rs.getString(2), (UUID) rs.getObject(3)),
                walletId, cardId);
        return new CardView(cardId, walletId, row.name(), row.limit(),
                config.closingDay(), config.dueDay(), row.version(), used, available,
                available.signum() < 0,
                new Cycle(current.closingMonth(), current.closingDate(),
                        current.dueDate(), current.cycleStatus(), current.paymentStatus(),
                        current.openBalance()),
                latestConfig.isEmpty() ? null : latestConfig.getFirst(), metadata.brand(),
                metadata.lastFourDigits(), metadata.defaultAccountId());
    }

    CardDetail getDetail(UUID actor, UUID walletId, UUID cardId) {
        CardView card = get(actor, walletId, cardId);
        List<InvoiceService.InvoiceDetail> details = invoices.list(actor, walletId, cardId)
                .stream().map(invoice -> invoices.get(actor, walletId, cardId,
                        invoice.closingMonth())).toList();
        return new CardDetail(card.id(), card.walletId(), card.name(),
                card.creditLimit(), card.closingDay(), card.dueDay(), card.version(),
                card.usedLimit(), card.availableLimit(), card.overLimit(),
                card.currentCycle(), card.configurationEffectiveFrom(), details,
                series.forecasts(actor, walletId, cardId), card.brand(), card.lastFourDigits(),
                card.defaultAccountId());
    }

    private void validateMetadata(UUID walletId, String brand, Object digits, UUID accountId) {
        if (brand != null && (brand.isBlank() || brand.length() > 100)
                || digits != null && (!(digits instanceof String text) || !text.matches("[0-9]{4}"))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_METADATA", "Invalid card metadata");
        }
        if (accountId != null) {
            List<UUID> accounts = jdbc.query("select id from bank_account where wallet_id = ? "
                    + "and id = ? and status = 'ACTIVE' for update",
                    (rs, row) -> (UUID) rs.getObject(1), walletId, accountId);
            if (accounts.isEmpty()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE", "Choose an active account");
            }
        }
    }

    record Input(String name, BigDecimal creditLimit, Integer closingDay, Integer dueDay,
                 String brand, Object lastFourDigits, UUID defaultAccountId) {
    }

    record Change(String name, BigDecimal creditLimit, Integer closingDay, Integer dueDay,
                  String brand, Object lastFourDigits, UUID defaultAccountId) {
    }

    record ConfigurationPreview(LocalDate effectiveFrom, LocalDate firstClosingDate,
                                LocalDate firstDueDate) {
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
                    boolean overLimit, Cycle currentCycle,
                    LocalDate configurationEffectiveFrom, String brand, String lastFourDigits,
                    UUID defaultAccountId) {
    }

    record CardDetail(UUID id, UUID walletId, String name,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal creditLimit,
                      int closingDay, int dueDay, long version,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal usedLimit,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal availableLimit,
                      boolean overLimit, Cycle currentCycle,
                      LocalDate configurationEffectiveFrom,
                      List<InvoiceService.InvoiceDetail> invoices,
                      List<CardSeriesService.Forecast> forecasts, String brand, String lastFourDigits,
                      UUID defaultAccountId) {
    }

    private record CardMetadata(String brand, String lastFourDigits, UUID defaultAccountId) {
    }

    private record Configuration(int closingDay, int dueDay) {
    }

    private record CardRow(String name, BigDecimal limit, int closingDay, int dueDay,
                           long version) {
    }
}
