package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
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
                input.categoryId(), input.subcategoryId());
        List<Days> configs = jdbc.query("select closing_day, due_day "
                        + "from card_cycle_configuration where wallet_id = ? and card_id = ? "
                        + "and effective_from <= ? order by effective_from desc, "
                        + "card_version desc limit 1",
                (rs, row) -> new Days(rs.getInt(1), rs.getInt(2)),
                walletId, cardId, input.purchaseDate());
        if (configs.isEmpty()) {
            throw new IllegalStateException("Card cycle configuration missing");
        }
        Days days = configs.getFirst();
        LocalDate firstClosing = CardCalendar.closingFor(input.purchaseDate(),
                days.closingDay());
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
            UUID id = UUID.randomUUID();
            jdbc.update("insert into card_purchase (id, wallet_id, card_id, invoice_id, "
                            + "description, amount, purchase_date, goal_code, category_id, "
                            + "subcategory_id, purchase_group_id, installment_number, "
                            + "installment_count) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, walletId, cardId, invoice, input.description().trim(),
                    amounts.get(index), input.purchaseDate(), input.goalCode(),
                    input.categoryId(), input.subcategoryId(), group, index + 1, count);
            audit.record(actor, walletId, "CARD_PURCHASE_CREATED", "card_purchase", id, "{}");
            if (first == null) {
                first = new Purchase(id, cardId, invoice, input.description().trim(),
                        amounts.get(index), input.purchaseDate(), closingMonth,
                        closing, due, input.goalCode(), input.categoryId(),
                        input.subcategoryId(), 0, group, index + 1, count);
            }
        }
        return first;
    }

    record Input(String description, BigDecimal amount, LocalDate purchaseDate,
                 String goalCode, UUID categoryId, UUID subcategoryId,
                 Integer installments) {
    }

    record Purchase(UUID id, UUID cardId, UUID invoiceId, String description,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                    LocalDate purchaseDate, String closingMonth, LocalDate closingDate,
                    LocalDate dueDate, String goalCode, UUID categoryId,
                    UUID subcategoryId, long version, UUID purchaseGroupId,
                    int installmentNumber, int installments) {
    }

    private record Days(int closingDay, int dueDay) {
    }

    private static List<BigDecimal> split(BigDecimal total, int count) {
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
