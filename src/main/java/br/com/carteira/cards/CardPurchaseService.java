package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CardPurchaseService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classification;
    private final AuditService audit;

    CardPurchaseService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classification, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.classification = classification;
        this.audit = audit;
    }

    @Transactional
    Purchase create(UUID actor, UUID walletId, UUID cardId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        if (input != null && input.installments() != null && input.installments() > 1
                && (Boolean.TRUE.equals(input.recurring()) || "RECURRING".equals(input.mode()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_MODALITY", "Recurring card purchases cannot be combined with installments");
        }
        if (input != null && (Boolean.TRUE.equals(input.recurring()) || "RECURRING".equals(input.mode()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE", "Use the card recurring series endpoint");
        }
        if (input == null || input.description() == null
                || input.description().isBlank() || input.description().length() > 255
                || input.amount() == null || input.amount().signum() <= 0
                || input.amount().scale() > 2 || input.purchaseDate() == null
                || input.installments() != null && (input.installments() < 1
                    || input.installments() > 120)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE",
                    "Description, positive amount and purchase date are required");
        }
        classification.validate(walletId, "EXPENSE", input.goalCode(),
                input.categoryId());
        YearMonth selectedMonth = null;
        if (input.targetClosingMonth() != null) {
            try {
                selectedMonth = YearMonth.parse(input.targetClosingMonth());
            } catch (RuntimeException exception) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_MONTH",
                        "Expected YYYY-MM closing month");
            }
        }
        LocalDate configurationDate = selectedMonth == null ? input.purchaseDate()
                : selectedMonth.atEndOfMonth();
        List<Days> configs = jdbc.query("select closing_day, due_day "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and effective_from <= ? order by effective_from desc, "
                        + "card_version desc limit 1",
                (rs, row) -> new Days(rs.getInt(1), rs.getInt(2)),
                walletId, cardId, configurationDate);
        if (configs.isEmpty()) {
            throw new IllegalStateException("Card cycle configuration missing");
        }
        Days days = configs.getFirst();
        LocalDate firstClosing = selectedMonth == null
                ? CardCalendar.closingFor(input.purchaseDate(), days.closingDay())
                : selectedMonth.atDay(Math.min(selectedMonth.lengthOfMonth(),
                        days.closingDay()));
        int count = input.installments() == null ? 1 : input.installments();
        List<BigDecimal> amounts = split(input.amount(), count);
        UUID group = UUID.randomUUID();
        Purchase first = null;
        for (int index = 0; index < count; index++) {
            YearMonth month = YearMonth.from(firstClosing).plusMonths(index);
            LocalDate closing = month.atDay(Math.min(month.lengthOfMonth(),
                    days.closingDay()));
            LocalDate due = CardCalendar.dueFor(closing, days.dueDay());
            String closingMonth = month.toString();
            jdbc.update("insert into invoice (id, wallet_id, card_id, closing_month, "
                            + "closing_date, due_date) values (?, ?, ?, ?, ?, ?) "
                            + "on conflict (wallet_id, card_id, closing_month) do nothing",
                    UUID.randomUUID(), walletId, cardId, closingMonth, closing, due);
            UUID invoice = jdbc.queryForObject("select id from invoice where wallet_id = ? "
                            + "and card_id = ? and closing_month = ?", UUID.class,
                    walletId, cardId, closingMonth);
            if (selectedMonth != null) {
                ensureUnpaid(walletId, invoice);
            }
            InvoiceDates dates = invoiceDates(walletId, invoice);
            UUID id = UUID.randomUUID();
            jdbc.update("insert into card_purchase (id, wallet_id, card_id, invoice_id, "
                            + "description, amount, purchase_date, goal_code, category_id, "
                            + "purchase_group_id, installment_number, "
                            + "installment_count) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, walletId, cardId, invoice, input.description().trim(),
                    amounts.get(index), input.purchaseDate(), input.goalCode(),
                    input.categoryId(), group, index + 1, count);
            audit.record(actor, walletId, "CARD_PURCHASE_CREATED", "card_purchase", id, "{}");
            if (first == null) {
                first = new Purchase(id, cardId, invoice, input.description().trim(),
                        amounts.get(index), input.purchaseDate(), closingMonth,
                        dates.closingDate(), dates.dueDate(), input.goalCode(),
                        input.categoryId(), 0, group, index + 1, count);
            }
        }
        return first;
    }

    @Transactional
    Purchase move(UUID actor, UUID walletId, UUID cardId, UUID purchaseId,
            MoveInput input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        if (input == null || input.version() == null || input.reason() == null
                || input.reason().isBlank() || input.reason().length() > 255) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ALLOCATION",
                    "Target month, reason and version are required");
        }
        YearMonth targetMonth;
        try {
            targetMonth = YearMonth.parse(input.targetClosingMonth());
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_MONTH",
                    "Expected YYYY-MM closing month");
        }
        List<PurchaseRow> rows = jdbc.query("select p.invoice_id, p.description, p.amount, "
                        + "p.purchase_date, p.goal_code, p.category_id, "
                        + "p.version, p.purchase_group_id, p.installment_number, "
                        + "p.installment_count, i.closing_month "
                        + "from card_purchase p join invoice i on i.id = p.invoice_id "
                        + "where p.wallet_id = ? and p.card_id = ? and p.id = ? "
                        + "and p.cancelled_at is null for update of p",
                (rs, row) -> new PurchaseRow((UUID) rs.getObject(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        (UUID) rs.getObject(6), rs.getLong(7),
                        (UUID) rs.getObject(8), rs.getInt(9), rs.getInt(10),
                        rs.getString(11)), walletId, cardId, purchaseId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PURCHASE_NOT_FOUND",
                    "Purchase not found");
        }
        PurchaseRow row = rows.getFirst();
        VersionGuard.check("\"" + input.version() + "\"", row.version());
        String target = targetMonth.toString();
        if (target.equals(row.closingMonth())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ALLOCATION",
                    "Target invoice must differ from the current invoice");
        }
        List<Days> configs = jdbc.query("select closing_day, due_day "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and effective_from <= ? order by effective_from desc, "
                        + "card_version desc limit 1",
                (rs, number) -> new Days(rs.getInt(1), rs.getInt(2)),
                walletId, cardId, targetMonth.atEndOfMonth());
        Days days = configs.getFirst();
        LocalDate close = targetMonth.atDay(Math.min(targetMonth.lengthOfMonth(),
                days.closingDay()));
        LocalDate due = CardCalendar.dueFor(close, days.dueDay());
        jdbc.update("insert into invoice (id, wallet_id, card_id, closing_month, "
                        + "closing_date, due_date) values (?, ?, ?, ?, ?, ?) "
                        + "on conflict (wallet_id, card_id, closing_month) do nothing",
                UUID.randomUUID(), walletId, cardId, target, close, due);
        UUID targetId = jdbc.queryForObject("select id from invoice where wallet_id = ? "
                        + "and card_id = ? and closing_month = ?", UUID.class,
                walletId, cardId, target);
        List<InvoiceDates> targetDates = jdbc.query("select closing_date, due_date "
                        + "from invoice where wallet_id = ? and id = ?",
                (rs, number) -> new InvoiceDates(rs.getDate(1).toLocalDate(),
                        rs.getDate(2).toLocalDate()), walletId, targetId);
        jdbc.query("select id from invoice where wallet_id = ? and id in (?, ?) "
                        + "order by id for update", (rs, number) -> (UUID) rs.getObject(1),
                walletId, row.invoiceId(), targetId);
        Integer activePayments = jdbc.queryForObject("select count(*) from invoice_payment "
                        + "where wallet_id = ? and invoice_id in (?, ?) "
                        + "and reversed_at is null", Integer.class,
                walletId, row.invoiceId(), targetId);
        if (activePayments != null && activePayments > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INVOICE_HAS_PAYMENTS",
                    "Source and target invoices must have no active payments");
        }
        jdbc.update("update card_purchase set invoice_id = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?",
                targetId, walletId, purchaseId);
        jdbc.update("insert into card_purchase_allocation (id, wallet_id, purchase_id, "
                        + "source_invoice_id, target_invoice_id, reason, actor_user_id) "
                        + "values (?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID(), walletId,
                purchaseId, row.invoiceId(), targetId, input.reason().trim(), actor);
        audit.record(actor, walletId, "CARD_PURCHASE_MOVED", "card_purchase",
                purchaseId, "{}");
        return new Purchase(purchaseId, cardId, targetId, row.description(),
                row.amount(), row.purchaseDate(), target,
                targetDates.getFirst().closingDate(), targetDates.getFirst().dueDate(),
                row.goalCode(),
                row.categoryId(), row.version() + 1,
                row.groupId(), row.installmentNumber(), row.installments());
    }

    @Transactional
    Purchase change(UUID actor, UUID walletId, UUID cardId, UUID purchaseId,
            String ifMatch, ChangeInput input, boolean categoryPresent) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        PurchaseRow row = lockActivePurchase(walletId, cardId, purchaseId);
        VersionGuard.check(ifMatch, row.version());
        Integer recurringCount = jdbc.queryForObject("select count(*) from card_purchase where wallet_id = ? and card_id = ? and id = ? and series_id is not null",
                Integer.class, walletId, cardId, purchaseId);
        if (input != null && ((Boolean.TRUE.equals(input.recurring()) || "RECURRING".equals(input.mode()))
                && (row.installments() > 1 || input.installments() != null && input.installments() > 1)
                || input.installments() != null && input.installments() > 1 && recurringCount != null && recurringCount > 0)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_MODALITY", "Recurring card purchases cannot be combined with installments");
        }
        if (input != null && (Boolean.TRUE.equals(input.recurring()) || "RECURRING".equals(input.mode()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE", "A purchase cannot be converted into a recurring series");
        }
        if (input != null && input.installments() != null && input.installments() != row.installments()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE", "Installments cannot be changed by purchase edit");
        }
        if (input == null || input.description() == null && input.amount() == null
                && input.goalCode() == null && !categoryPresent
                || input.description() != null && (input.description().isBlank()
                    || input.description().length() > 255)
                || input.amount() != null && (input.amount().signum() <= 0
                    || input.amount().scale() > 2)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE",
                    "Provide valid purchase fields");
        }
        ensureUnpaid(walletId, row.invoiceId());
        String description = input.description() == null ? row.description()
                : input.description().trim();
        BigDecimal amount = input.amount() == null ? row.amount() : input.amount();
        String goal = input.goalCode() == null ? row.goalCode() : input.goalCode();
        UUID category = categoryPresent ? input.categoryId() : row.categoryId();
        classification.validate(walletId, "EXPENSE", goal, category);
        jdbc.update("update card_purchase set description = ?, amount = ?, goal_code = ?, "
                        + "category_id = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?",
                description, amount, goal, category, walletId, purchaseId);
        audit.record(actor, walletId, "CARD_PURCHASE_UPDATED", "card_purchase",
                purchaseId, "{}");
        InvoiceDates dates = invoiceDates(walletId, row.invoiceId());
        return new Purchase(purchaseId, cardId, row.invoiceId(), description,
                amount.setScale(2), row.purchaseDate(), row.closingMonth(),
                dates.closingDate(), dates.dueDate(), goal, category,
                row.version() + 1, row.groupId(), row.installmentNumber(),
                row.installments());
    }

    @Transactional
    void cancel(UUID actor, UUID walletId, UUID cardId, UUID purchaseId,
            String ifMatch) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        PurchaseRow row = lockActivePurchase(walletId, cardId, purchaseId);
        VersionGuard.check(ifMatch, row.version());
        ensureUnpaid(walletId, row.invoiceId());
        jdbc.update("update card_purchase set cancelled_at = now(), "
                        + "cancelled_by_user_id = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?",
                actor, walletId, purchaseId);
        audit.record(actor, walletId, "CARD_PURCHASE_CANCELLED", "card_purchase",
                purchaseId, "{}");
    }

    private PurchaseRow lockActivePurchase(UUID walletId, UUID cardId,
            UUID purchaseId) {
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, number) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        List<PurchaseRow> rows = jdbc.query("select p.invoice_id, p.description, p.amount, "
                        + "p.purchase_date, p.goal_code, p.category_id, "
                        + "p.version, p.purchase_group_id, p.installment_number, "
                        + "p.installment_count, i.closing_month "
                        + "from card_purchase p join invoice i on i.id = p.invoice_id "
                        + "where p.wallet_id = ? and p.card_id = ? and p.id = ? "
                        + "and p.cancelled_at is null for update of p",
                (rs, number) -> new PurchaseRow((UUID) rs.getObject(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        (UUID) rs.getObject(6), rs.getLong(7),
                        (UUID) rs.getObject(8), rs.getInt(9), rs.getInt(10),
                        rs.getString(11)), walletId, cardId, purchaseId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PURCHASE_NOT_FOUND",
                    "Purchase not found");
        }
        return rows.getFirst();
    }

    private void ensureUnpaid(UUID walletId, UUID invoiceId) {
        Integer payments = jdbc.queryForObject("select count(*) from invoice_payment "
                        + "where wallet_id = ? and invoice_id = ? and reversed_at is null",
                Integer.class, walletId, invoiceId);
        if (payments != null && payments > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INVOICE_HAS_PAYMENTS",
                    "Purchase cannot change while invoice has active payments");
        }
    }

    private InvoiceDates invoiceDates(UUID walletId, UUID invoiceId) {
        return jdbc.query("select closing_date, due_date from invoice "
                        + "where wallet_id = ? and id = ?",
                (rs, number) -> new InvoiceDates(rs.getDate(1).toLocalDate(),
                        rs.getDate(2).toLocalDate()), walletId, invoiceId).getFirst();
    }

    record Input(String description, BigDecimal amount, LocalDate purchaseDate,
                 String goalCode, UUID categoryId,
                 Integer installments, String targetClosingMonth, Boolean recurring, String mode) {
    }

    record MoveInput(String targetClosingMonth, String reason, Long version) {
    }

    record ChangeInput(String description, BigDecimal amount, String goalCode,
                       UUID categoryId, Integer installments, Boolean recurring, String mode) {
    }

    record Purchase(UUID id, UUID cardId, UUID invoiceId, String description,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                    LocalDate purchaseDate, String closingMonth, LocalDate closingDate,
                    LocalDate dueDate, String goalCode, UUID categoryId,
                    long version, UUID purchaseGroupId,
                    int installmentNumber, int installments) {
    }

    private record Days(int closingDay, int dueDay) {
    }

    private record PurchaseRow(UUID invoiceId, String description, BigDecimal amount,
                               LocalDate purchaseDate, String goalCode, UUID categoryId,
                               long version, UUID groupId,
                               int installmentNumber, int installments,
                               String closingMonth) {
    }

    private record InvoiceDates(LocalDate closingDate, LocalDate dueDate) {
    }

    static List<BigDecimal> split(BigDecimal total, int count) {
        BigInteger cents = total.movePointRight(2).toBigIntegerExact();
        if (cents.compareTo(BigInteger.valueOf(count)) < 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PURCHASE",
                    "Each installment must be positive");
        }
        BigInteger[] divided = cents.divideAndRemainder(BigInteger.valueOf(count));
        List<BigDecimal> amounts = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            BigInteger part = divided[0].add(BigInteger.valueOf(index
                    < divided[1].intValueExact() ? 1 : 0));
            amounts.add(new BigDecimal(part, 2));
        }
        return amounts;
    }
}
