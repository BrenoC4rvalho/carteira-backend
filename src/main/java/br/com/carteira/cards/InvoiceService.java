package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.accounts.BankJournal;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class InvoiceService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final Clock clock;
    private final BankJournal journal;
    private final AuditService audit;

    InvoiceService(JdbcTemplate jdbc, WalletAccess access, Clock clock,
            BankJournal journal, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = clock;
        this.journal = journal;
        this.audit = audit;
    }

    List<InvoiceSummary> list(UUID actor, UUID walletId, UUID cardId) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        LocalDate today = today(walletId);
        List<InvoiceSummary> results = new ArrayList<>(jdbc.query("select i.id, "
                        + "i.closing_month, i.closing_date, i.due_date, "
                        + "coalesce(sum(p.amount), 0) from invoice i "
                        + "left join card_purchase p on p.invoice_id = i.id "
                        + "and p.cancelled_at is null "
                        + "where i.wallet_id = ? and i.card_id = ? "
                        + "group by i.id order by i.closing_date, i.id",
                (rs, row) -> summary((UUID) rs.getObject(1), rs.getString(2),
                        rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                        rs.getBigDecimal(5), today), walletId, cardId));
        Days days = config(walletId, cardId, today);
        LocalDate closing = CardCalendar.closingFor(today, days.closingDay());
        String month = YearMonth.from(closing).toString();
        if (results.stream().noneMatch(item -> item.closingMonth().equals(month))) {
            results.add(summary(null, month, closing,
                    CardCalendar.dueFor(closing, days.dueDay()), BigDecimal.ZERO, today));
        }
        return results;
    }

    InvoiceDetail get(UUID actor, UUID walletId, UUID cardId, String closingMonth) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        YearMonth month;
        try {
            month = YearMonth.parse(closingMonth);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_MONTH",
                    "Expected YYYY-MM closing month");
        }
        LocalDate today = today(walletId);
        List<InvoiceSummary> stored = jdbc.query("select i.id, i.closing_month, "
                        + "i.closing_date, i.due_date, coalesce(sum(p.amount), 0) "
                        + "from invoice i left join card_purchase p on p.invoice_id = i.id "
                        + "and p.cancelled_at is null "
                        + "where i.wallet_id = ? and i.card_id = ? and i.closing_month = ? "
                        + "group by i.id",
                (rs, row) -> summary((UUID) rs.getObject(1), rs.getString(2),
                        rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                        rs.getBigDecimal(5), today), walletId, cardId, closingMonth);
        InvoiceSummary summary;
        if (stored.isEmpty()) {
            Days days = config(walletId, cardId, month.atDay(1));
            LocalDate close = month.atDay(Math.min(month.lengthOfMonth(),
                    days.closingDay()));
            summary = summary(null, closingMonth, close,
                    CardCalendar.dueFor(close, days.dueDay()), BigDecimal.ZERO, today);
        } else {
            summary = stored.getFirst();
        }
        List<InvoicePurchase> purchases = summary.id() == null ? List.of()
                : jdbc.query("select id, description, amount, purchase_date, goal_code, "
                                + "category_id, subcategory_id, version, purchase_group_id, "
                                + "installment_number, installment_count, series_id, occurrence_index "
                                + "from card_purchase where wallet_id = ? and invoice_id = ? "
                                + "and cancelled_at is null "
                                + "order by purchase_date, id",
                        (rs, row) -> new InvoicePurchase((UUID) rs.getObject(1),
                                rs.getString(2), rs.getBigDecimal(3),
                                rs.getDate(4).toLocalDate(), rs.getString(5),
                                (UUID) rs.getObject(6), (UUID) rs.getObject(7),
                                rs.getLong(8), (UUID) rs.getObject(9), rs.getInt(10),
                                rs.getInt(11), (UUID) rs.getObject(12), (Integer) rs.getObject(13)), walletId, summary.id());
        List<Payment> payments = summary.id() == null ? List.of()
                : jdbc.query("select id, invoice_id, account_id, amount, effective_date, "
                                + "reversed_at, reversed_effective_date "
                                + "from invoice_payment where wallet_id = ? and invoice_id = ? "
                                + "order by created_at, id",
                        (rs, row) -> new Payment((UUID) rs.getObject(1),
                                (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                                rs.getBigDecimal(4), rs.getDate(5).toLocalDate(),
                                rs.getTimestamp(6) != null,
                                rs.getDate(7) == null ? null
                                        : rs.getDate(7).toLocalDate()),
                        walletId, summary.id());
        return new InvoiceDetail(summary, purchases, payments);
    }

    @Transactional
    Payment pay(UUID actor, UUID walletId, UUID cardId, String closingMonth,
            PaymentInput input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        if (input == null || input.accountId() == null || input.amount() == null
                || input.amount().signum() <= 0 || input.amount().scale() > 2
                || input.effectiveDate() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PAYMENT",
                    "Active account, positive amount and effective date are required");
        }
        List<UUID> ids = jdbc.query("select id from invoice where wallet_id = ? "
                        + "and card_id = ? and closing_month = ? for update",
                (rs, row) -> (UUID) rs.getObject(1), walletId, cardId, closingMonth);
        if (ids.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "INVOICE_NOT_FOUND",
                    "Invoice has no confirmed charges");
        }
        UUID invoiceId = ids.getFirst();
        BigDecimal confirmed = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from card_purchase where wallet_id = ? and invoice_id = ? "
                        + "and cancelled_at is null",
                BigDecimal.class, walletId, invoiceId);
        BigDecimal paid = jdbc.queryForObject("select coalesce(sum(amount), 0) "
                        + "from invoice_payment where wallet_id = ? and invoice_id = ? "
                        + "and reversed_at is null", BigDecimal.class, walletId, invoiceId);
        if (confirmed.subtract(paid).compareTo(input.amount()) < 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PAYMENT_EXCEEDS_BALANCE",
                    "Payment cannot exceed open invoice balance");
        }
        UUID paymentId = UUID.randomUUID();
        journal.postCardPayment(actor, walletId, input.accountId(), paymentId,
                input.amount(), input.effectiveDate());
        jdbc.update("insert into invoice_payment (id, wallet_id, invoice_id, account_id, "
                        + "amount, effective_date) values (?, ?, ?, ?, ?, ?)",
                paymentId, walletId, invoiceId, input.accountId(), input.amount(),
                input.effectiveDate());
        audit.record(actor, walletId, "INVOICE_PAYMENT_CREATED", "invoice_payment",
                paymentId, "{}");
        return new Payment(paymentId, invoiceId, input.accountId(),
                input.amount().setScale(2), input.effectiveDate(), false, null);
    }

    @Transactional
    Payment reverse(UUID actor, UUID walletId, UUID cardId, String closingMonth,
            UUID paymentId, ReverseInput input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        List<Payment> payments = jdbc.query("select p.id, p.invoice_id, p.account_id, "
                        + "p.amount, p.effective_date, p.reversed_at, "
                        + "p.reversed_effective_date from invoice_payment p "
                        + "join invoice i on i.id = p.invoice_id "
                        + "where p.wallet_id = ? and i.card_id = ? and i.closing_month = ? "
                        + "and p.id = ? for update",
                (rs, row) -> new Payment((UUID) rs.getObject(1),
                        (UUID) rs.getObject(2), (UUID) rs.getObject(3),
                        rs.getBigDecimal(4), rs.getDate(5).toLocalDate(),
                        rs.getTimestamp(6) != null,
                        rs.getDate(7) == null ? null : rs.getDate(7).toLocalDate()),
                walletId, cardId, closingMonth, paymentId);
        if (payments.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND",
                    "Invoice payment not found");
        }
        Payment payment = payments.getFirst();
        if (payment.reversed()) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_ALREADY_REVERSED",
                    "Payment was already reversed");
        }
        LocalDate date = input == null ? null : input.effectiveDate();
        journal.reverseCardPayment(actor, walletId, payment.accountId(), paymentId,
                payment.amount(), payment.effectiveDate(), date);
        jdbc.update("update invoice_payment set reversed_at = now(), "
                        + "reversed_effective_date = ?, reversed_by_user_id = ? "
                        + "where wallet_id = ? and id = ?", date, actor, walletId, paymentId);
        audit.record(actor, walletId, "INVOICE_PAYMENT_REVERSED", "invoice_payment",
                paymentId, "{}");
        return new Payment(payment.id(), payment.invoiceId(), payment.accountId(),
                payment.amount(), payment.effectiveDate(), true, date);
    }

    InvoiceSummary current(UUID walletId, UUID cardId, LocalDate closing,
            LocalDate due, LocalDate today) {
        String month = YearMonth.from(closing).toString();
        List<InvoiceSummary> results = jdbc.query("select i.id, i.closing_month, "
                        + "i.closing_date, i.due_date, coalesce(sum(p.amount), 0) "
                        + "from invoice i left join card_purchase p on p.invoice_id = i.id "
                        + "and p.cancelled_at is null "
                        + "where i.wallet_id = ? and i.card_id = ? and i.closing_month = ? "
                        + "group by i.id",
                (rs, row) -> summary((UUID) rs.getObject(1), rs.getString(2),
                        rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                        rs.getBigDecimal(5), today), walletId, cardId, month);
        return results.isEmpty() ? summary(null, month, closing, due,
                BigDecimal.ZERO, today) : results.getFirst();
    }

    private InvoiceSummary summary(UUID id, String month, LocalDate closing,
            LocalDate due, BigDecimal total, LocalDate today) {
        BigDecimal amount = total.setScale(2);
        BigDecimal paid = id == null ? BigDecimal.ZERO : jdbc.queryForObject(
                "select coalesce(sum(amount), 0) from invoice_payment "
                        + "where invoice_id = ? and reversed_at is null",
                BigDecimal.class, id);
        BigDecimal open = amount.subtract(paid).setScale(2);
        String paymentStatus = amount.signum() == 0 ? "EMPTY"
                : open.signum() == 0 ? "PAID" : paid.signum() > 0 ? "PARTIAL" : "UNPAID";
        return new InvoiceSummary(id, month, YearMonth.from(due).toString(), closing, due,
                today.isAfter(closing) ? "CLOSED" : "OPEN",
                paymentStatus, amount, open,
                open.signum() > 0 && today.isAfter(due));
    }

    private void requireCard(UUID walletId, UUID cardId) {
        Integer count = jdbc.queryForObject("select count(*) from payment_card "
                        + "where wallet_id = ? and id = ?", Integer.class,
                walletId, cardId);
        if (count == null || count == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
    }

    private Days config(UUID walletId, UUID cardId, LocalDate date) {
        List<Days> days = jdbc.query("select closing_day, due_day "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and effective_from <= ? order by effective_from desc, "
                        + "card_version desc limit 1",
                (rs, row) -> new Days(rs.getInt(1), rs.getInt(2)), walletId, cardId, date);
        return days.getFirst();
    }

    private LocalDate today(UUID walletId) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        return LocalDate.now(clock.withZone(ZoneId.of(zone)));
    }

    record InvoiceSummary(UUID id, String closingMonth, String dueMonth,
                          LocalDate closingDate,
                          LocalDate dueDate, String cycleStatus, String paymentStatus,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal confirmedTotal,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openBalance,
                          boolean overdue) {
    }

    record InvoicePurchase(UUID id, String description,
                           @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                           LocalDate purchaseDate, String goalCode, UUID categoryId,
                           UUID subcategoryId, long version, UUID purchaseGroupId,
                           int installmentNumber, int installments, UUID seriesId, Integer occurrenceIndex) {
    }

    record InvoiceDetail(InvoiceSummary invoice, List<InvoicePurchase> purchases,
                         List<Payment> payments) {
    }

    record PaymentInput(UUID accountId, BigDecimal amount, LocalDate effectiveDate) {
    }

    record ReverseInput(LocalDate effectiveDate) {
    }

    record Payment(UUID id, UUID invoiceId, UUID accountId,
                   @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                   LocalDate effectiveDate, boolean reversed,
                   LocalDate reversedEffectiveDate) {
    }

    private record Days(int closingDay, int dueDay) {
    }
}
