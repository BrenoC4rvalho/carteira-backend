package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CardSeriesService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classification;
    private final AuditService audit;

    CardSeriesService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classification, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.classification = classification;
        this.audit = audit;
    }

    @Transactional
    View create(UUID actor, UUID walletId, UUID cardId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        requireCard(walletId, cardId);
        if (input == null || !"RECURRING".equals(input.mode())
                || input.description() == null || input.description().isBlank()
                || input.description().length() > 255 || input.amount() == null
                || input.amount().signum() <= 0 || input.amount().scale() > 2
                || input.firstDate() == null || !validInterval(input.intervalUnit())
                || input.intervalCount() == null || input.intervalCount() < 1
                || input.intervalCount() > 120 || input.count() != null
                    && (input.count() < 1 || input.count() > 360)
                || input.untilDate() != null
                    && input.untilDate().isBefore(input.firstDate())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_SERIES",
                    "Valid recurrence, amount, first date and interval are required");
        }
        classification.validate(walletId, "EXPENSE", input.goalCode(),
                input.categoryId(), input.subcategoryId());
        UUID id = UUID.randomUUID();
        jdbc.update("insert into card_purchase_series (id, wallet_id, card_id, mode, "
                        + "description, amount, first_date, interval_unit, interval_count, "
                        + "occurrence_count, until_date, goal_code, category_id, "
                        + "subcategory_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, walletId, cardId, input.mode(), input.description().trim(),
                input.amount(), input.firstDate(), input.intervalUnit(),
                input.intervalCount(), input.count(), input.untilDate(),
                input.goalCode(), input.categoryId(), input.subcategoryId());
        audit.record(actor, walletId, "CARD_SERIES_CREATED", "card_purchase_series",
                id, "{}");
        return get(actor, walletId, cardId, id, null, null);
    }

    View get(UUID actor, UUID walletId, UUID cardId, UUID seriesId,
            LocalDate from, LocalDate to) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        List<Row> rows = jdbc.query("select description, mode, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, subcategory_id, version "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ?",
                (rs, number) -> new Row(rs.getString(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getInt(6), rs.getObject(7, Integer.class),
                        rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate(),
                        rs.getString(9), (UUID) rs.getObject(10),
                        (UUID) rs.getObject(11), rs.getLong(12)),
                walletId, cardId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_SERIES_NOT_FOUND",
                    "Card purchase series not found");
        }
        Row row = rows.getFirst();
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SERIES_RANGE",
                    "From must not follow to");
        }
        int max = row.count() == null ? 360 : row.count();
        List<Occurrence> occurrences = new ArrayList<>();
        for (int index = 1; index <= max; index++) {
            LocalDate date = date(row.firstDate(), row.intervalUnit(),
                    row.intervalCount(), index);
            if (row.untilDate() != null && date.isAfter(row.untilDate())) {
                break;
            }
            if (to == null && row.count() == null && index > 12) {
                break;
            }
            if (from != null && date.isBefore(from)) {
                continue;
            }
            if (to != null && date.isAfter(to)) {
                break;
            }
            occurrences.add(new Occurrence(index, date, row.amount().setScale(2),
                    "PREDICTED", null));
        }
        return new View(seriesId, cardId, row.description(), row.mode(),
                row.amount().setScale(2), row.firstDate(), row.intervalUnit(),
                row.intervalCount(), row.count(), row.untilDate(), row.goalCode(),
                row.categoryId(), row.subcategoryId(), row.version(), occurrences);
    }

    private void requireCard(UUID walletId, UUID cardId) {
        Integer count = jdbc.queryForObject("select count(*) from payment_card "
                        + "where wallet_id = ? and id = ?", Integer.class,
                walletId, cardId);
        if (count == null || count == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
    }

    private static boolean validInterval(String unit) {
        return "MONTH".equals(unit) || "YEAR".equals(unit);
    }

    private static LocalDate date(LocalDate first, String unit, int interval, int index) {
        long distance = (long) (index - 1) * interval;
        return "MONTH".equals(unit) ? first.plus(distance, ChronoUnit.MONTHS)
                : first.plus(distance, ChronoUnit.YEARS);
    }

    record Input(String mode, String description, BigDecimal amount, LocalDate firstDate,
                 String intervalUnit, Integer intervalCount, Integer count,
                 LocalDate untilDate, String goalCode, UUID categoryId,
                 UUID subcategoryId) {
    }

    record Occurrence(int index, LocalDate purchaseDate,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                      String status, UUID purchaseId) {
    }

    record View(UUID id, UUID cardId, String description, String mode,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                LocalDate firstDate, String intervalUnit, int intervalCount,
                Integer count, LocalDate untilDate, String goalCode, UUID categoryId,
                UUID subcategoryId, long version, List<Occurrence> occurrences) {
    }

    private record Row(String description, String mode, BigDecimal amount,
                       LocalDate firstDate, String intervalUnit, int intervalCount,
                       Integer count, LocalDate untilDate, String goalCode,
                       UUID categoryId, UUID subcategoryId, long version) {
    }
}
