package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.schedule.SeriesAlertService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Clock;
import java.time.ZoneId;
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
public class CardSeriesService {

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final WalletAccess access;
    private final ClassificationAccess classification;
    private final AuditService audit;
    private final CardPurchaseService purchases;
    private final SeriesAlertService alerts;

    CardSeriesService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classification, AuditService audit,
            CardPurchaseService purchases, Clock clock, SeriesAlertService alerts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.access = access;
        this.classification = classification;
        this.audit = audit;
        this.purchases = purchases;
        this.alerts = alerts;
    }

    @Transactional
    View create(UUID actor, UUID walletId, UUID cardId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        requireCard(walletId, cardId);
        if (input != null && "RECURRING".equals(input.mode()) && input.installments() != null && input.installments() > 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_MODALITY", "Recurring card purchases cannot be combined with installments");
        }
        if (input == null || !"RECURRING".equals(input.mode())
                || input.description() == null || input.description().isBlank()
                || input.description().length() > 255 || input.amount() == null
                || input.amount().signum() <= 0 || input.amount().scale() > 2
                || input.firstDate() == null || !validInterval(input.intervalUnit())
                || input.intervalCount() == null || input.intervalCount() < 1
                || input.intervalCount() > 120 || input.count() != null
                    && (input.count() < 1 || input.count() > 360)
                || input.untilDate() != null
                    && input.untilDate().isBefore(input.firstDate())
                || input.installments() != null && (input.installments() < 1 || input.installments() > 120)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_SERIES",
                    "Valid recurrence, amount, first date and interval are required");
        }
        classification.validate(walletId, "EXPENSE", input.goalCode(),
                input.categoryId());
        int installments = input.installments() == null ? 1 : input.installments();
        CardPurchaseService.split(input.amount(), installments);
        UUID id = UUID.randomUUID();
        jdbc.update("insert into card_purchase_series (id, wallet_id, card_id, mode, "
                        + "description, amount, first_date, interval_unit, interval_count, "
                        + "occurrence_count, until_date, goal_code, category_id, installments) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, walletId, cardId, input.mode(), input.description().trim(),
                input.amount(), input.firstDate(), input.intervalUnit(),
                input.intervalCount(), input.count(), input.untilDate(),
                input.goalCode(), input.categoryId(), installments);
        audit.record(actor, walletId, "CARD_SERIES_CREATED", "card_purchase_series",
                id, "{}");
        return get(actor, walletId, cardId, id, null, null);
    }

    View get(UUID actor, UUID walletId, UUID cardId, UUID seriesId,
            LocalDate from, LocalDate to) {
        return get(actor, walletId, cardId, seriesId, from, to, null);
    }

    private View get(UUID actor, UUID walletId, UUID cardId, UUID seriesId,
            LocalDate from, LocalDate to, Integer requestedIndex) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        List<Row> rows = jdbc.query("select description, mode, amount, first_date, "
                        + "interval_unit, interval_count, occurrence_count, until_date, "
                        + "goal_code, category_id, version, installments "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ?",
                (rs, number) -> new Row(rs.getString(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getInt(6), rs.getObject(7, Integer.class),
                        rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate(),
                        rs.getString(9), (UUID) rs.getObject(10), rs.getLong(11), rs.getInt(12)),
                walletId, cardId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_SERIES_NOT_FOUND",
                    "Card purchase series not found");
        }
        Row row = rows.getFirst();
        Map<Integer, Confirmed> confirmed = new HashMap<>();
        List<Confirmed> charges = jdbc.query("select p.occurrence_index, p.id, p.cancelled_at is not null, "
                        + "p.purchase_date, coalesce((select sum(x.amount) from card_purchase x where x.wallet_id = p.wallet_id and x.purchase_group_id = p.purchase_group_id), p.amount), p.description, p.goal_code, p.category_id "
                        + "from card_purchase p where p.wallet_id = ? and p.series_id = ? and p.installment_number = 1",
                (rs, number) -> new Confirmed(rs.getInt(1), (UUID) rs.getObject(2), rs.getBoolean(3),
                        rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getString(6), rs.getString(7),
                        (UUID) rs.getObject(8)),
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
        int max = row.count() != null ? row.count() : requestedIndex != null ? requestedIndex
                : to == null ? 12 : Integer.MAX_VALUE;
        int lastChangedIndex = Math.max(Math.max(exceptions.keySet().stream().mapToInt(Integer::intValue).max().orElse(0),
                confirmed.keySet().stream().mapToInt(Integer::intValue).max().orElse(0)),
                revisions.stream().mapToInt(Revision::fromIndex).max().orElse(0));
        List<Occurrence> occurrences = new ArrayList<>();
        for (int index = 1; index <= max; index++) {
            LocalDate baseDate = date(row.firstDate(), row.intervalUnit(),
                    row.intervalCount(), index);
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
            if (row.untilDate() != null && date.isAfter(row.untilDate())) {
                if (index >= lastChangedIndex) {
                    break;
                }
                continue;
            }
            if (to != null && date.isAfter(to)) {
                if (index >= lastChangedIndex) {
                    break;
                }
                continue;
            }
            if (from != null && date.isBefore(from)) {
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
                    : new SeriesMetadata(charge.description(), charge.goalCode(), charge.categoryId());
            occurrences.add(new Occurrence(index, date, amount.setScale(2),
                    status, purchaseId, seriesId + ":" + index, edit == null ? null : edit.targetClosingMonth(),
                    metadata.description(), metadata.goalCode(), metadata.categoryId(), cardId,
                    revision == null ? row.intervalUnit() : revision.intervalUnit(),
                    revision == null ? row.intervalCount() : revision.intervalCount()));
        }
        return new View(seriesId, cardId, row.description(), row.mode(),
                row.amount().setScale(2), row.firstDate(), row.intervalUnit(),
                row.intervalCount(), row.count(), row.untilDate(), row.goalCode(),
                row.categoryId(), row.version(), row.installments(), occurrences, List.of());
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
            List<Occurrence> selected = new ArrayList<>(view.occurrences());
            if (from != null && to != null) {
                List<Integer> moved = jdbc.query("select occurrence_index from card_series_exception "
                                + "where wallet_id = ? and series_id = ? and target_closing_month >= ? and target_closing_month <= ?",
                        (rs, number) -> rs.getInt(1), walletId, seriesId,
                        YearMonth.from(from).minusMonths(1).toString(), YearMonth.from(to).toString());
                for (int index : moved) {
                    if (selected.stream().noneMatch(item -> item.index() == index)) {
                        get(actor, walletId, cardId, seriesId, null, null, index).occurrences().stream()
                                .filter(item -> item.index() == index).findFirst().ifPresent(selected::add);
                    }
                }
            }
            for (Occurrence occurrence : selected) {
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
                List<BigDecimal> amounts = CardPurchaseService.split(occurrence.amount(), view.installments());
                for (int installment = 0; installment < amounts.size(); installment++) {
                    YearMonth closingMonth = YearMonth.from(closing).plusMonths(installment);
                    LocalDate installmentClosing = closingMonth.atDay(Math.min(closingMonth.lengthOfMonth(), days.getFirst().closingDay()));
                    LocalDate due = CardCalendar.dueFor(installmentClosing, days.getFirst().dueDay());
                    forecasts.add(new Forecast(occurrence.forecastId(), seriesId,
                            occurrence.index(), occurrence.purchaseDate(), amounts.get(installment), closingMonth.toString(),
                            due, YearMonth.from(due).toString(), occurrence.goalCode(), "PREDICTED", occurrence.categoryId(), installment + 1));
                }
            }
        }
        return forecasts;
    }

    public List<InvoiceOccurrence> invoiceOccurrences(UUID actor, UUID walletId, UUID cardId, String monthText) {
        access.requireMember(actor, walletId);
        requireCard(walletId, cardId);
        YearMonth month;
        try {
            month = YearMonth.parse(monthText);
        } catch (RuntimeException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CLOSING_MONTH", "Expected YYYY-MM closing month");
        }
        List<InvoiceOccurrence> result = new ArrayList<>(jdbc.query("select i.id, p.series_id, p.occurrence_index, "
                        + "p.id, p.purchase_group_id, p.installment_number, p.amount, p.goal_code, p.category_id, "
                        + "origin.description, origin.purchase_date, coalesce((select sum(g.amount) from card_purchase g "
                        + "where g.wallet_id = p.wallet_id and g.card_id = p.card_id and g.series_id = p.series_id "
                        + "and g.occurrence_index = p.occurrence_index and g.purchase_group_id = p.purchase_group_id), p.amount) "
                        + "from card_purchase p join invoice i on i.wallet_id = p.wallet_id and i.id = p.invoice_id and i.card_id = p.card_id "
                        + "join lateral (select o.description, o.purchase_date from card_purchase o "
                        + "where o.wallet_id = p.wallet_id and o.card_id = p.card_id and o.series_id = p.series_id "
                        + "and o.occurrence_index = p.occurrence_index and (o.purchase_group_id = p.purchase_group_id "
                        + "or (p.purchase_group_id is null and o.id = p.id)) order by o.installment_number, o.id limit 1) origin on true "
                        + "where p.wallet_id = ? and p.card_id = ? and i.closing_month = ? and p.series_id is not null "
                        + "and p.cancelled_at is null order by p.series_id, p.occurrence_index, p.installment_number",
                (rs, n) -> new InvoiceOccurrence((UUID) rs.getObject(1), monthText, (UUID) rs.getObject(2),
                        rs.getInt(3), (UUID) rs.getObject(4), (UUID) rs.getObject(5), rs.getInt(6),
                        rs.getBigDecimal(7), rs.getString(8), (UUID) rs.getObject(9), "CONFIRMED",
                        rs.getString(10), rs.getObject(11, LocalDate.class), rs.getBigDecimal(12)),
                walletId, cardId, monthText));
        UUID invoiceId = jdbc.query("select id from invoice where wallet_id = ? and card_id = ? and closing_month = ?",
                rs -> rs.next() ? (UUID) rs.getObject(1) : null, walletId, cardId, monthText);
        Map<String, Occurrence> origins = new HashMap<>();
        for (Forecast forecast : forecasts(actor, walletId, cardId, month.minusMonths(120).atDay(1), month.atEndOfMonth())) {
            if (forecast.closingMonth().equals(monthText)) {
                Occurrence origin = origins.computeIfAbsent(forecast.forecastId(), key ->
                        get(actor, walletId, cardId, forecast.seriesId(), null, null, forecast.index()).occurrences().stream()
                                .filter(item -> item.index() == forecast.index()).findFirst().orElseThrow());
                result.add(new InvoiceOccurrence(invoiceId, monthText, forecast.seriesId(), forecast.index(), null, null,
                        forecast.installmentNumber(), forecast.amount(), forecast.goalCode(), forecast.categoryId(), "PREDICTED",
                        origin.description(), origin.purchaseDate(), origin.amount()));
            }
        }
        return List.copyOf(result);
    }

    public record InvoiceOccurrence(UUID invoiceId, String closingMonth, UUID seriesId, int occurrenceIndex,
                             UUID purchaseId, UUID purchaseGroupId, int installmentNumber,
                             @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                             String goalCode, UUID categoryId, String status, String occurrenceDescription,
                             LocalDate occurrenceDate,
                             @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal occurrenceTotalAmount) {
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
                        + "goal_code, category_id, version, installments "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ? for update",
                (rs, number) -> new Row(rs.getString(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getInt(6), rs.getObject(7, Integer.class),
                        rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate(),
                        rs.getString(9), (UUID) rs.getObject(10), rs.getLong(11), rs.getInt(12)),
                walletId, cardId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_SERIES_NOT_FOUND",
                    "Card purchase series not found");
        }
        Row row = rows.getFirst();
        if (index < 1 || row.count() != null && index > row.count()) {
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
                null, null, index).occurrences().stream()
                .filter(item -> item.index() == index).findFirst().orElseThrow(() ->
                        new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX", "Occurrence index is outside the series"));
        if ("CANCELLED".equals(occurrence.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_CANCELLED",
                    "Cancelled occurrence cannot be confirmed");
        }
        CardPurchaseService.Purchase purchase = purchases.create(actor, walletId, cardId,
                new CardPurchaseService.Input(occurrence.description(), occurrence.amount(),
                        occurrence.purchaseDate(), occurrence.goalCode(), occurrence.categoryId(),
                        row.installments(), occurrence.targetClosingMonth(), null, null));
        Integer paidInvoices = jdbc.queryForObject("select count(*) from card_purchase p join invoice_payment ip "
                        + "on ip.wallet_id = p.wallet_id and ip.invoice_id = p.invoice_id and ip.reversed_at is null "
                        + "where p.wallet_id = ? and p.purchase_group_id = ?", Integer.class, walletId, purchase.purchaseGroupId());
        if (paidInvoices != null && paidInvoices > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "INVOICE_HAS_PAYMENTS", "Paid invoice cannot receive a recurring purchase");
        }
        jdbc.update("update card_purchase set series_id = ?, occurrence_index = ? "
                        + "where wallet_id = ? and purchase_group_id = ?",
                seriesId, index, walletId, purchase.purchaseGroupId());
        jdbc.update("update card_purchase_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "CARD_OCCURRENCE_CONFIRMED",
                "card_purchase_series", seriesId, "{}");
        return purchase;
    }

    @Transactional
    View editOccurrence(UUID actor, UUID walletId, UUID cardId, UUID seriesId,
            int index, String ifMatch, OccurrenceEdit edit, boolean categoryPresent) {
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
                        + "goal_code, category_id, version, installments "
                        + "from card_purchase_series where wallet_id = ? and card_id = ? "
                        + "and id = ? for update",
                (rs, number) -> new Row(rs.getString(1), rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getInt(6), rs.getObject(7, Integer.class),
                        rs.getDate(8) == null ? null : rs.getDate(8).toLocalDate(),
                        rs.getString(9), (UUID) rs.getObject(10), rs.getLong(11), rs.getInt(12)),
                walletId, cardId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_SERIES_NOT_FOUND",
                    "Card purchase series not found");
        }
        Row row = rows.getFirst();
        VersionGuard.check(ifMatch, row.version());
        if (edit != null && edit.installments() != null && edit.installments() > 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_MODALITY", "Recurring card purchases cannot be combined with installments");
        }
        if (edit != null && edit.installments() != null && edit.installments() != row.installments()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT", "Invalid installments");
        }
        if (index < 1 || row.count() != null && index > row.count()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX",
                    "Occurrence index is outside the series");
        }
        if (edit == null || !("THIS_ONLY".equals(edit.scope())
                    || "THIS_AND_FUTURE".equals(edit.scope()))
                || !("EDIT".equals(edit.action()) || "CANCEL".equals(edit.action()))
                || "EDIT".equals(edit.action()) && edit.amount() == null
                    && edit.purchaseDate() == null && edit.intervalUnit() == null
                    && edit.intervalCount() == null && edit.targetClosingMonth() == null
                    && edit.description() == null && edit.goalCode() == null && !categoryPresent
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
        if (edit.amount() != null) {
            CardPurchaseService.split(edit.amount(), row.installments());
        }
        Occurrence effective = get(actor, walletId, cardId, seriesId, null, null, index)
                .occurrences().stream().filter(item -> item.index() == index).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_INDEX", "Occurrence not found"));
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(jdbc.queryForObject(
                "select zone_id from wallet where id = ?", String.class, walletId))));
        if ("THIS_AND_FUTURE".equals(edit.scope())
                && YearMonth.from(effective.purchaseDate()).isBefore(YearMonth.from(today))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_EDIT_SCOPE",
                    "Past months allow individual edits only");
        }
        Integer confirmed = jdbc.queryForObject("select count(*) from card_purchase "
                        + "where wallet_id = ? and series_id = ? and occurrence_index "
                        + ("THIS_ONLY".equals(edit.scope()) ? "= ?" : ">= ?"),
                Integer.class, walletId, seriesId, index);
        if ("THIS_ONLY".equals(edit.scope()) && confirmed != null && confirmed > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "CONFIRMED_OCCURRENCE",
                    "Confirmed occurrence cannot be changed by series edit");
        }
        if (edit.description() != null || edit.goalCode() != null || categoryPresent) {
            if (!"EDIT".equals(edit.action())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT", "Invalid metadata edit");
            }
            SeriesMetadata old = metadata(walletId, seriesId, index, row);
            String description = edit.description() == null ? old.description() : edit.description().trim();
            String goal = edit.goalCode() == null ? old.goalCode() : edit.goalCode();
            UUID category = categoryPresent ? edit.categoryId() : old.categoryId();
            if (description.isBlank() || description.length() > 255) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_OCCURRENCE_EDIT", "Invalid description");
            }
            classification.validate(walletId, "EXPENSE", goal, category);
            jdbc.update("insert into card_series_metadata_revision (id, wallet_id, series_id, start_index, "
                            + "revision_number, individual, description, goal_code, category_id) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID(), walletId, seriesId, index,
                    row.version() + 1, "THIS_ONLY".equals(edit.scope()), description, goal, category);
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
                    edit.purchaseDate() == null ? previous == null
                            ? date(row.firstDate(), row.intervalUnit(), row.intervalCount(), index)
                            : date(previous.startDate(), previous.intervalUnit(), previous.intervalCount(), index - previous.fromIndex() + 1)
                            : edit.purchaseDate(),
                    edit.amount() == null ? previous == null ? row.amount() : previous.amount() : edit.amount(), unit,
                    interval, "CANCEL".equals(edit.action()));
        }
        jdbc.update("update card_purchase_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        if ("THIS_AND_FUTURE".equals(edit.scope())) {
            alerts.withdrawCardSuperseded(walletId, seriesId, row.version() + 1);
        }
        audit.record(actor, walletId, "CARD_OCCURRENCE_EDITED",
                "card_purchase_series", seriesId, "{}");
        View changed = get(actor, walletId, cardId, seriesId, null, null);
        if ("CANCEL".equals(edit.action()) && "THIS_AND_FUTURE".equals(edit.scope())) {
            List<UUID> protectedIds = jdbc.query("select id from card_purchase where wallet_id = ? "
                            + "and series_id = ? and occurrence_index >= ? and cancelled_at is null "
                            + "order by occurrence_index, id",
                    (rs, number) -> (UUID) rs.getObject(1), walletId, seriesId, index);
            return changed.withProtectedPurchaseIds(protectedIds);
        }
        return changed;
    }

    @Transactional
    PriceChange changePrice(UUID actor, UUID walletId, UUID cardId, UUID seriesId, String ifMatch,
            BigDecimal amount, Integer fromIndex, LocalDate effectiveFrom) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<UUID> cards = jdbc.query("select id from payment_card where wallet_id = ? and id = ? for update",
                (rs, n) -> (UUID) rs.getObject(1), walletId, cardId);
        if (cards.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        List<Long> versions = jdbc.query("select version from card_purchase_series where wallet_id = ? and card_id = ? and id = ? for update",
                (rs, n) -> rs.getLong(1), walletId, cardId, seriesId);
        if (versions.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "CARD_SERIES_NOT_FOUND", "Card purchase series not found");
        VersionGuard.check(ifMatch, versions.getFirst());
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
                || amount.precision() - amount.scale() > 17
                || (fromIndex == null) == (effectiveFrom == null) || fromIndex != null && fromIndex < 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_PRICE_CHANGE", "Provide a positive amount and exactly one occurrence selector");
        }
        List<Integer> overridden = jdbc.query("select occurrence_index from card_series_exception where wallet_id = ? and series_id = ? and amount is not null",
                (rs, n) -> rs.getInt(1), walletId, seriesId);
        Integer last = jdbc.queryForObject("select greatest(coalesce((select max(occurrence_index) from card_series_exception where wallet_id = ? and series_id = ?),0), "
                        + "coalesce((select max(occurrence_index) from card_purchase where wallet_id = ? and series_id = ?),0), "
                        + "coalesce((select max(from_index) from card_series_revision where wallet_id = ? and series_id = ?),0))",
                Integer.class, walletId, seriesId, walletId, seriesId, walletId, seriesId);
        int lastTracked = last == null ? 0 : last;
        View initial = get(actor, walletId, cardId, seriesId, null, null);
        Occurrence pivot = null;
        if (initial.count() != null) {
            pivot = eligiblePriceOccurrence(initial.occurrences(), fromIndex, effectiveFrom, overridden);
        } else if (fromIndex != null) {
            int bound = Math.max(fromIndex, lastTracked + 1);
            pivot = eligiblePriceOccurrence(get(actor, walletId, cardId, seriesId, null, null, bound).occurrences(),
                    fromIndex, null, overridden);
        } else {
            List<Boolean> cancellation = jdbc.query("select cancelled from card_series_revision where wallet_id = ? and series_id = ? order by series_version desc limit 1",
                    (rs, n) -> rs.getBoolean(1), walletId, seriesId);
            LocalDate horizon = (effectiveFrom.isAfter(initial.firstDate()) ? effectiveFrom : initial.firstDate()).plusYears(120);
            while (pivot == null) {
                List<Occurrence> candidates = get(actor, walletId, cardId, seriesId, null, horizon).occurrences();
                pivot = eligiblePriceOccurrence(candidates, null, effectiveFrom, overridden);
                int lastSeen = candidates.stream().mapToInt(Occurrence::index).max().orElse(0);
                if (pivot != null || initial.untilDate() != null && !horizon.isBefore(initial.untilDate())
                        || !cancellation.isEmpty() && cancellation.getFirst() && lastSeen >= lastTracked) break;
                try {
                    horizon = horizon.plusYears(120);
                } catch (java.time.DateTimeException error) {
                    break;
                }
            }
        }
        if (pivot == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_CARD_PRICE_CHANGE", "No eligible occurrence");
        }
        View changed = editOccurrence(actor, walletId, cardId, seriesId, pivot.index(), ifMatch,
                new OccurrenceEdit("THIS_AND_FUTURE", "EDIT", amount, null, null, null, null, null, null, null, null), false);
        alerts.recordCardIncrease(walletId, cardId, seriesId, changed.version(), pivot.index(), pivot.purchaseDate(), pivot.amount(), amount);
        return new PriceChange(pivot.amount(), amount, amount.subtract(pivot.amount()), pivot.index(), pivot.purchaseDate(), changed.version());
    }

    private Occurrence eligiblePriceOccurrence(List<Occurrence> candidates, Integer fromIndex,
            LocalDate effectiveFrom, List<Integer> overridden) {
        return candidates.stream().filter(item -> (fromIndex == null || item.index() >= fromIndex)
                        && (effectiveFrom == null || !item.purchaseDate().isBefore(effectiveFrom))
                        && "PREDICTED".equals(item.status()) && !overridden.contains(item.index()))
                .findFirst().orElse(null);
    }

    record PriceChange(@JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal previousAmount,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal newAmount,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal difference,
                       int firstOccurrenceIndex, LocalDate firstOccurrenceDate, long version) { }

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
                 LocalDate untilDate, String goalCode, UUID categoryId, Integer installments) {
    }

    record OccurrenceEdit(String scope, String action, BigDecimal amount,
                          LocalDate purchaseDate, String intervalUnit,
                          Integer intervalCount, String targetClosingMonth, String description, String goalCode,
                          UUID categoryId, Integer installments) {
    }

    record Occurrence(int index, LocalDate purchaseDate,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                      String status, UUID purchaseId, String forecastId, String targetClosingMonth,
                      String description, String goalCode, UUID categoryId, UUID cardId,
                      String intervalUnit, int intervalCount) {
    }

    record Forecast(String forecastId, UUID seriesId, int index,
                    LocalDate purchaseDate,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                    String closingMonth, LocalDate dueDate, String dueMonth, String goalCode,
                    String status, UUID categoryId, int installmentNumber) {
    }

    record View(UUID id, UUID cardId, String description, String mode,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                LocalDate firstDate, String intervalUnit, int intervalCount,
                Integer count, LocalDate untilDate, String goalCode, UUID categoryId,
                long version, int installments, List<Occurrence> occurrences,
                List<UUID> protectedPurchaseIds) {
        View withProtectedPurchaseIds(List<UUID> ids) {
            return new View(id, cardId, description, mode, amount, firstDate, intervalUnit,
                    intervalCount, count, untilDate, goalCode, categoryId, version,
                    installments, occurrences, ids);
        }
    }

    private record Row(String description, String mode, BigDecimal amount,
                       LocalDate firstDate, String intervalUnit, int intervalCount,
                       Integer count, LocalDate untilDate, String goalCode,
                       UUID categoryId, long version, int installments) {
    }

    private record Confirmed(int index, UUID purchaseId, boolean cancelled, LocalDate purchaseDate,
                             BigDecimal amount, String description, String goalCode, UUID categoryId) {
    }

    private SeriesMetadata metadata(UUID walletId, UUID seriesId, int index, Row row) {
        List<SeriesMetadata> revisions = jdbc.query("select description, goal_code, category_id "
                        + "from card_series_metadata_revision where wallet_id = ? and series_id = ? "
                        + "and ((individual and start_index = ?) or (not individual and start_index <= ?)) "
                        + "order by individual desc, revision_number desc limit 1",
                (rs, number) -> new SeriesMetadata(rs.getString(1), rs.getString(2), (UUID) rs.getObject(3)),
                walletId, seriesId, index, index);
        return revisions.isEmpty() ? new SeriesMetadata(row.description(), row.goalCode(), row.categoryId()) : revisions.getFirst();
    }

    private record SeriesMetadata(String description, String goalCode, UUID categoryId) {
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
