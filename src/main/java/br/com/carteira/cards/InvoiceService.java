package br.com.carteira.cards;

import br.com.carteira.ApiException;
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

@Service
class InvoiceService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final Clock clock;

    InvoiceService(JdbcTemplate jdbc, WalletAccess access, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = clock;
    }

    List<InvoiceSummary> list(UUID actor, UUID walletId, UUID cardId) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        LocalDate today = today(walletId);
        List<InvoiceSummary> results = new ArrayList<>(jdbc.query("select i.id, "
                        + "i.closing_month, i.closing_date, i.due_date, "
                        + "coalesce(sum(p.amount), 0) from invoice i "
                        + "left join card_purchase p on p.invoice_id = i.id "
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
                                + "installment_number, installment_count "
                                + "from card_purchase where wallet_id = ? and invoice_id = ? "
                                + "order by purchase_date, id",
                        (rs, row) -> new InvoicePurchase((UUID) rs.getObject(1),
                                rs.getString(2), rs.getBigDecimal(3),
                                rs.getDate(4).toLocalDate(), rs.getString(5),
                                (UUID) rs.getObject(6), (UUID) rs.getObject(7),
                                rs.getLong(8), (UUID) rs.getObject(9), rs.getInt(10),
                                rs.getInt(11)), walletId, summary.id());
        return new InvoiceDetail(summary, purchases);
    }

    InvoiceSummary current(UUID walletId, UUID cardId, LocalDate closing,
            LocalDate due, LocalDate today) {
        String month = YearMonth.from(closing).toString();
        List<InvoiceSummary> results = jdbc.query("select i.id, i.closing_month, "
                        + "i.closing_date, i.due_date, coalesce(sum(p.amount), 0) "
                        + "from invoice i left join card_purchase p on p.invoice_id = i.id "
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
        return new InvoiceSummary(id, month, closing, due,
                today.isAfter(closing) ? "CLOSED" : "OPEN",
                amount.signum() == 0 ? "EMPTY" : "UNPAID", amount, amount,
                amount.signum() > 0 && today.isAfter(due));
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

    record InvoiceSummary(UUID id, String closingMonth, LocalDate closingDate,
                          LocalDate dueDate, String cycleStatus, String paymentStatus,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal confirmedTotal,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openBalance,
                          boolean overdue) {
    }

    record InvoicePurchase(UUID id, String description,
                           @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                           LocalDate purchaseDate, String goalCode, UUID categoryId,
                           UUID subcategoryId, long version, UUID purchaseGroupId,
                           int installmentNumber, int installments) {
    }

    record InvoiceDetail(InvoiceSummary invoice, List<InvoicePurchase> purchases) {
    }

    private record Days(int closingDay, int dueDay) {
    }
}
