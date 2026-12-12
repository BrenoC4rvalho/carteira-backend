package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final CardPurchaseService purchases;

    CardSeriesService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classification, AuditService audit,
            CardPurchaseService purchases) {
        this.jdbc = jdbc;
        this.access = access;
        this.classification = classification;
        this.audit = audit;
        this.purchases = purchases;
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
        Map<Integer, Confirmed> confirmed = new HashMap<>();
        List<Confirmed> charges = jdbc.query("select occurrence_index, id, cancelled_at is not null, "
                        + "purchase_date, amount, description, goal_code, category_id, subcategory_id "
                        + "from card_purchase where wallet_id = ? and series_id = ?",
                (rs, number) -> new Confirmed(rs.getInt(1), (UUID) rs.getObject(2), rs.getBoolean(3),
                        rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getString(6), rs.getString(7),
                        (UUID) rs.getObject(8), (UUID) rs.getObject(9)),
                walletId, seriesId);
        charges.forEach(charge -> confirmed.put(charge.index(), charge));
        Map<Integer, ExceptionRow> exceptions = new HashMap<>();
        List<ExceptionRow> edits = jdbc.query("select occurrence_index, amount, "
                        + "purchase_date, cancelled, target_closing_month from card_series_exception "
                        + "where wallet_id = ? and series_id = ?",
                (rs, number) -> new ExceptionRow(rs.getInt(1), rs.getBigDecimal(2),
                        rs.getDate(3) == null ? null : rs.getDate(3).toLocalDate(),
                        rs.getBoolean(4), rs.getString(5)), walletId, seriesId);
        edits.forEach(edit -> exceptions.put(edit.index(), edit));
        List<Revision> revisions = jdbc.query("select from_index, start_date, amount, "
                        + "interval_unit, interval_count, cancelled, series_version "
                        + "from card_series_revision where wallet_id = ? and series_id = ? "
                        + "order by series_version",
                (rs, number) -> new Revision(rs.getInt(1),
                        rs.getDate(2).toLocalDate(), rs.getBigDecimal(3),
                        rs.getString(4), rs.getInt(5), rs.getBoolean(6),
                        rs.getLong(7)), walletId, seriesId);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SERIES_RANGE",
                    "From must not follow to");
        }
        int max = row.count() == null ? 360 : row.count();
        List<Occurrence> occurrences = new ArrayList<>();
        for (int index = 1; index <= max; index++) {
            LocalDate baseDate = date(row.firstDate(), row.intervalUnit(),
                    row.intervalCount(), index);
            if (row.untilDate() != null && baseDate.isAfter(row.untilDate())) {
                break;
            }
            if (to == null && row.count() == null && index > 12) {
                break;
            }
            Revision revision = null;
            for (Revision candidate : revisions) {
                if (candidate.fromIndex() <= index) {
                    revision = candidate;
                }
            }
            ExceptionRow edit = exceptions.get(index);
            LocalDate revisedDate = revision == null ? baseDate
                    : date(revision.startDate(), revision.intervalUnit(),
                            revision.intervalCount(), index - revision.fromIndex() + 1);
            LocalDate date = edit == null || edit.purchaseDate() == null
                    ? revisedDate : edit.purchaseDate();
            Confirmed charge = confirmed.get(index);
            if (charge != null) {
                date = charge.purchaseDate();
            }
            if (from != null && date.isBefore(from)) {
                continue;
            }
            if (to != null && date.isAfter(to)) {
                continue;
            }
            UUID purchaseId = charge == null ? null : charge.purchaseId();
            BigDecimal amount = edit == null || edit.amount() == null
                    ? revision == null ? row.amount() : revision.amount() : edit.amount();
            if (charge != null) {
                amount = charge.amount();
            }
            String status = charge != null ? charge.cancelled() ? "CANCELLED" : "CONFIRMED"
                    : edit != null ? edit.cancelled() ? "CANCELLED" : "PREDICTED"
                    : revision != null && revision.cancelled() ? "CANCELLED" : "PREDICTED";
            SeriesMetadata metadata = charge == null ? metadata(walletId, seriesId, index, row)
                    : new SeriesMetadata(charge.description(), charge.goalCode(), charge.categoryId(), charge.subcategoryId());
            occurrences.add(new Occurrence(index, date, amount.setScale(2),
                    status, purchaseId, seriesId + ":" + index, edit == null ? null : edit.targetClosingMonth(),
                    metadata.description(), metadata.goalCode(), metadata.categoryId(), metadata.subcategoryId()));
        }
        return new View(seriesId, cardId, row.description(), row.mode(),
                row.amount().setScale(2), row.firstDate(), row.intervalUnit(),
                row.intervalCount(), row.count(), row.untilDate(), row.goalCode(),
                row.categoryId(), row.subcategoryId(), row.version(), occurrences);
    }

    List<Forecast> forecasts(UUID actor, UUID walletId, UUID cardId) {
        return forecasts(actor, walletId, cardId, null, null);
    }

    List<Forecast> forecasts(UUID actor, UUID walletId, UUID cardId,
            LocalDate from, LocalDate to) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        List<UUID> ids = jdbc.query("select id from card_purchase_series where wallet_id = ? "
                        + "and card_id = ? order by first_date, id",
                (rs, number) -> (UUID) rs.getObject(1), walletId, cardId);
        List<Forecast> forecasts = new ArrayList<>();
        for (UUID seriesId : ids) {
            View view = get(actor, walletId, cardId, seriesId, from, to);
            for (Occurrence occurrence : view.occurrences()) {
                if (!"PREDICTED".equals(occurrence.status())) {
                    continue;
                }
                List<Days> days = jdbc.query("select closing_day, due_day "
                                + "from card_cycle_configuration where wallet_id = ? "
                                + "and card_id = ? and effective_from <= ? "
                                + "order by effective_from desc, card_version desc limit 1",
                        (rs, number) -> new Days(rs.getInt(1), rs.getInt(2)),
                        walletId, cardId, occurrence.targetClosingMonth() == null ? occurrence.purchaseDate()
                                : YearMonth.parse(occurrence.targetClosingMonth()).atEndOfMonth());
                YearMonth target = occurrence.targetClosingMonth() == null ? null : YearMonth.parse(occurrence.targetClosingMonth());
                LocalDate closing = target == null ? CardCalendar.closingFor(occurrence.purchaseDate(),
                        days.getFirst().closingDay()) : target.atDay(Math.min(target.lengthOfMonth(), days.getFirst().closingDay()));
                LocalDate due = CardCalendar.dueFor(closing, days.getFirst().dueDay());
                forecasts.add(new Forecast(occurrence.forecastId(), seriesId,
                        occurrence.index(), occurrence.purchaseDate(),
                        occurrence.amount(), YearMonth.from(closing).toString(),
                        due, YearMonth.from(due).toString(), occurrence.goalCode(),
                        "PREDICTED"));
            }
        }
        return forecasts;
    }

    @Transactional
    CardPurchaseService.Purchase confirm(UUID actor, UUID walletId, UUID cardId,
            UUID seriesId, int index) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        List<Row> rows = jdbc.query("select description, mode, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, subcategory_id, version "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ? for update",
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
        if (index < 1 || index > 360 || row.count() != null && index > row.count()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX",
                    "Occurrence index is outside the series");
        }
        LocalDate date = date(row.firstDate(), row.intervalUnit(),
                row.intervalCount(), index);
        if (row.untilDate() != null && date.isAfter(row.untilDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX",
                    "Occurrence index is outside the series");
        }
        Integer existing = jdbc.queryForObject("select count(*) from card_purchase "
                        + "where wallet_id = ? and series_id = ? and occurrence_index = ?",
                Integer.class, walletId, seriesId, index);
        if (existing != null && existing > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_ALREADY_CONFIRMED",
                    "Occurrence already has a confirmed purchase");
        }
        Occurrence occurrence = get(actor, walletId, cardId, seriesId,
                null, LocalDate.MAX).occurrences().stream()
                .filter(item -> item.index() == index).findFirst().orElseThrow();
        if ("CANCELLED".equals(occurrence.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_CANCELLED",
                    "Cancelled occurrence cannot be confirmed");
        }
        CardPurchaseService.Purchase purchase = purchases.create(actor, walletId, cardId,
                new CardPurchaseService.Input(occurrence.description(), occurrence.amount(),
                        occurrence.purchaseDate(), occurrence.goalCode(), occurrence.categoryId(),
                        occurrence.subcategoryId(), 1, occurrence.targetClosingMonth()));
        jdbc.update("update card_purchase set series_id = ?, occurrence_index = ? "
                        + "where wallet_id = ? and id = ?",
                seriesId, index, walletId, purchase.id());
        jdbc.update("update card_purchase_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "CARD_OCCURRENCE_CONFIRMED",
                "card_purchase_series", seriesId, "{}");
        return purchase;
    }

    @Transactional
    View editOccurrence(UUID actor, UUID walletId, UUID cardId, UUID seriesId,
            int index, String ifMatch, OccurrenceEdit edit) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? "
                        + "and id = ? for update", (rs, number) -> (UUID) rs.getObject(1),
                walletId, cardId);
        if (cards.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        List<Row> rows = jdbc.query("select description, mode, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, subcategory_id, version "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ? for update",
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
        VersionGuard.check(ifMatch, row.version());
        if (index < 1 || index > 360 || row.count() != null && index > row.count()
                || row.untilDate() != null && date(row.firstDate(), row.intervalUnit(),
                    row.intervalCount(), index).isAfter(row.untilDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX",
                    "Occurrence index is outside the series");
        }
        if (edit == null || !("THIS_ONLY".equals(edit.scope())
                    || "THIS_AND_FUTURE".equals(edit.scope()))
                || !("EDIT".equals(edit.action()) || "CANCEL".equals(edit.action()))
                || "EDIT".equals(edit.action()) && edit.amount() == null
                    && edit.purchaseDate() == null && edit.intervalUnit() == null
                    && edit.intervalCount() == null && edit.targetClosingMonth() == null
                    && edit.description() == null && edit.goalCode() == null && edit.categoryId() == null
                    && edit.subcategoryId() == null
                || edit.amount() != null && (edit.amount().signum() <= 0
                    || edit.amount().scale() > 2)
                || edit.intervalUnit() != null && !validInterval(edit.intervalUnit())
                || edit.intervalCount() != null && (edit.intervalCount() < 1
                    || edit.intervalCount() > 120)
                || "THIS_ONLY".equals(edit.scope()) && (edit.intervalUnit() != null
                    || edit.intervalCount() != null)
                || edit.targetClosingMonth() != null && (!"THIS_ONLY".equals(edit.scope())
                    || !edit.targetClosingMonth().matches("[0-9]{4}-(0[1-9]|1[0-2])"))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT",
                    "Provide a valid occurrence edit or cancellation");
        }
        Integer confirmed = jdbc.queryForObject("select count(*) from card_purchase "
                        + "where wallet_id = ? and series_id = ? and occurrence_index "
                        + ("THIS_ONLY".equals(edit.scope()) ? "= ?" : ">= ?"),
                Integer.class, walletId, seriesId, index);
        if ("THIS_ONLY".equals(edit.scope()) && confirmed != null && confirmed > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "CONFIRMED_OCCURRENCE",
                    "Confirmed occurrence cannot be changed by series edit");
        }
        if (edit.description() != null || edit.goalCode() != null || edit.categoryId() != null
                || edit.subcategoryId() != null) {
            if (!"EDIT".equals(edit.action())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT", "Invalid metadata edit");
            }
            SeriesMetadata old = metadata(walletId, seriesId, index, row);
            String description = edit.description() == null ? old.description() : edit.description().trim();
            String goal = edit.goalCode() == null ? old.goalCode() : edit.goalCode();
            UUID category = edit.categoryId() == null ? old.categoryId() : edit.categoryId();
            UUID subcategory = edit.subcategoryId() == null ? old.subcategoryId() : edit.subcategoryId();
            if (description.isBlank() || description.length() > 255) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT", "Invalid description");
            }
            classification.validate(walletId, "EXPENSE", goal, category, subcategory);
            jdbc.update("insert into card_series_metadata_revision (id, wallet_id, series_id, start_index, "
                            + "revision_number, individual, description, goal_code, category_id, subcategory_id) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID(), walletId, seriesId, index,
                    row.version() + 1, "THIS_ONLY".equals(edit.scope()), description, goal, category, subcategory);
        }
        if ("THIS_ONLY".equals(edit.scope())) {
            jdbc.update("insert into card_series_exception (wallet_id, series_id, "
                            + "occurrence_index, amount, purchase_date, cancelled, target_closing_month) "
                            + "values (?, ?, ?, ?, ?, ?, ?) "
                            + "on conflict (wallet_id, series_id, occurrence_index) do update "
                            + "set amount = coalesce(excluded.amount, "
                            + "card_series_exception.amount), "
                            + "purchase_date = coalesce(excluded.purchase_date, "
                            + "card_series_exception.purchase_date), "
                            + "cancelled = excluded.cancelled, target_closing_month = coalesce(excluded.target_closing_month, "
                            + "card_series_exception.target_closing_month), updated_at = now()",
                    walletId, seriesId, index, edit.amount(), edit.purchaseDate(),
                    "CANCEL".equals(edit.action()), edit.targetClosingMonth());
        } else {
            Occurrence current = get(actor, walletId, cardId, seriesId,
                    null, LocalDate.MAX).occurrences().stream()
                    .filter(item -> item.index() == index).findFirst().orElseThrow();
            List<Revision> revisions = jdbc.query("select from_index, start_date, amount, "
                            + "interval_unit, interval_count, cancelled, series_version "
                            + "from card_series_revision where wallet_id = ? and series_id = ? "
                            + "and from_index <= ? order by series_version desc limit 1",
                    (rs, number) -> new Revision(rs.getInt(1),
                            rs.getDate(2).toLocalDate(), rs.getBigDecimal(3),
                            rs.getString(4), rs.getInt(5), rs.getBoolean(6),
                            rs.getLong(7)), walletId, seriesId, index);
            Revision previous = revisions.isEmpty() ? null : revisions.getFirst();
            String unit = edit.intervalUnit() == null ? previous == null
                    ? row.intervalUnit() : previous.intervalUnit() : edit.intervalUnit();
            int interval = edit.intervalCount() == null ? previous == null
                    ? row.intervalCount() : previous.intervalCount()
                    : edit.intervalCount();
            jdbc.update("insert into card_series_revision (id, wallet_id, series_id, "
                            + "series_version, from_index, start_date, amount, interval_unit, "
                            + "interval_count, cancelled) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), walletId, seriesId, row.version() + 1, index,
                    edit.purchaseDate() == null ? current.purchaseDate()
                            : edit.purchaseDate(),
                    edit.amount() == null ? current.amount() : edit.amount(), unit,
                    interval, "CANCEL".equals(edit.action()));
        }
        jdbc.update("update card_purchase_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "CARD_OCCURRENCE_EDITED",
                "card_purchase_series", seriesId, "{}");
        return get(actor, walletId, cardId, seriesId, null, null);
    }

    CardPurchaseService.Purchase confirmForecast(UUID actor, UUID walletId,
            UUID cardId, String forecastId) {
        String[] parts = forecastId.split(":", -1);
        if (parts.length != 2) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FORECAST_ID",
                    "Expected series UUID and occurrence index");
        }
        try {
            return confirm(actor, walletId, cardId, UUID.fromString(parts[0]),
                    Integer.parseInt(parts[1]));
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FORECAST_ID",
                    "Expected series UUID and occurrence index");
        }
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

    record OccurrenceEdit(String scope, String action, BigDecimal amount,
                          LocalDate purchaseDate, String intervalUnit,
                          Integer intervalCount, String targetClosingMonth, String description, String goalCode,
                          UUID categoryId, UUID subcategoryId) {
    }

    record Occurrence(int index, LocalDate purchaseDate,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                      String status, UUID purchaseId, String forecastId, String targetClosingMonth,
                      String description, String goalCode, UUID categoryId, UUID subcategoryId) {
    }

    record Forecast(String forecastId, UUID seriesId, int index,
                    LocalDate purchaseDate,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                    String closingMonth, LocalDate dueDate, String dueMonth, String goalCode,
                    String status) {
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

    private record Confirmed(int index, UUID purchaseId, boolean cancelled, LocalDate purchaseDate,
                             BigDecimal amount, String description, String goalCode, UUID categoryId,
                             UUID subcategoryId) {
    }

    private SeriesMetadata metadata(UUID walletId, UUID seriesId, int index, Row row) {
        List<SeriesMetadata> revisions = jdbc.query("select description, goal_code, category_id, subcategory_id "
                        + "from card_series_metadata_revision where wallet_id = ? and series_id = ? "
                        + "and ((individual and start_index = ?) or (not individual and start_index <= ?)) "
                        + "order by individual desc, revision_number desc limit 1",
                (rs, number) -> new SeriesMetadata(rs.getString(1), rs.getString(2), (UUID) rs.getObject(3),
                        (UUID) rs.getObject(4)), walletId, seriesId, index, index);
        return revisions.isEmpty() ? new SeriesMetadata(row.description(), row.goalCode(), row.categoryId(),
                row.subcategoryId()) : revisions.getFirst();
    }

    private record SeriesMetadata(String description, String goalCode, UUID categoryId, UUID subcategoryId) {
    }

    private record ExceptionRow(int index, BigDecimal amount, LocalDate purchaseDate,
                                boolean cancelled, String targetClosingMonth) {
    }

    private record Revision(int fromIndex, LocalDate startDate, BigDecimal amount,
                            String intervalUnit, int intervalCount, boolean cancelled,
                            long version) {
    }

    private record Days(int closingDay, int dueDay) {
    }
}
