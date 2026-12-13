package br.com.carteira.schedule;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.accounts.BankAccountAccess;
import br.com.carteira.budget.ClassificationAccess;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TransactionSeriesService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final ClassificationAccess classifications;
    private final BankAccountAccess accounts;
    private final AuditService audit;
    private final Clock clock;
    private final SeriesAlertService alerts;
    private final SeriesMaterializer materializer;

    TransactionSeriesService(JdbcTemplate jdbc, WalletAccess access,
            ClassificationAccess classifications, BankAccountAccess accounts,
            AuditService audit, Clock clock, SeriesAlertService alerts, SeriesMaterializer materializer) {
        this.jdbc = jdbc;
        this.access = access;
        this.classifications = classifications;
        this.accounts = accounts;
        this.audit = audit;
        this.clock = clock;
        this.alerts = alerts;
        this.materializer = materializer;
    }

    @Transactional
    View create(UUID actor, UUID walletId, Input input) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (input.description() == null
                || input.description().isBlank() || input.description().length() > 255
                || input.firstDate() == null
                || (!"INCOME".equals(input.type()) && !"EXPENSE".equals(input.type()))) {
            throw invalid();
        }
        classifications.validate(walletId, input.type(), input.goalCode(),
                input.categoryId());
        if (input.suggestedAccountId() != null) {
            accounts.requireActive(walletId, input.suggestedAccountId());
        }
        if ("RECURRING".equals(input.mode())) {
            return createRecurring(actor, walletId, input);
        }
        if (!"INSTALLMENTS".equals(input.mode()) || input.totalAmount() == null
                || input.count() == null || input.count() < 1 || input.count() > 360) {
            throw invalid();
        }
        List<BigDecimal> amounts;
        try {
            amounts = SeriesCalendar.installmentAmounts(input.totalAmount(), input.count());
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into transaction_series (id, wallet_id, description, kind, "
                        + "mode, amount, first_date, interval_unit, interval_count, "
                        + "occurrence_count, goal_code, category_id, "
                        + "suggested_account_id) values (?, ?, ?, ?, 'INSTALLMENTS', ?, ?, "
                        + "'MONTH', 1, ?, ?, ?, ?)",
                id, walletId, input.description().trim(), input.type(), input.totalAmount(),
                input.firstDate(), input.count(), input.goalCode(), input.categoryId(),
                input.suggestedAccountId());
        for (int index = 1; index <= amounts.size(); index++) {
            jdbc.update("insert into cash_transaction (id, wallet_id, description, kind, "
                            + "amount, planned_date, suggested_account_id, goal_code, "
                            + "category_id, series_id, occurrence_index) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), walletId, input.description().trim(), input.type(),
                    amounts.get(index - 1), SeriesCalendar.occurrenceDate(input.firstDate(),
                            "MONTH", 1, index), input.suggestedAccountId(), input.goalCode(),
                    input.categoryId(), id, index);
        }
        audit.record(actor, walletId, "TRANSACTION_SERIES_CREATED", "transaction_series",
                id, "{}");
        return get(actor, walletId, id);
    }

    private View createRecurring(UUID actor, UUID walletId, Input input) {
        if (input.amount() == null || input.amount().signum() <= 0
                || input.amount().scale() > 2 || input.intervalCount() == null
                || input.intervalCount() < 1 || input.count() != null
                && (input.count() < 1 || input.count() > 360)
                || (!"MONTH".equals(input.intervalUnit())
                    && !"YEAR".equals(input.intervalUnit()))
                || input.untilDate() != null && input.untilDate().isBefore(input.firstDate())) {
            throw invalid();
        }
        UUID id = UUID.randomUUID();
        jdbc.update("insert into transaction_series (id, wallet_id, description, kind, "
                        + "mode, amount, first_date, interval_unit, interval_count, "
                        + "occurrence_count, until_date, goal_code, category_id, "
                        + "suggested_account_id) values (?, ?, ?, ?, 'RECURRING', ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?)",
                id, walletId, input.description().trim(), input.type(), input.amount(),
                input.firstDate(), input.intervalUnit(), input.intervalCount(), input.count(),
                input.untilDate(), input.goalCode(), input.categoryId(), input.suggestedAccountId());
        audit.record(actor, walletId, "TRANSACTION_SERIES_CREATED", "transaction_series",
                id, "{}");
        return get(actor, walletId, id);
    }

    @Transactional
    PriceChange changePrice(UUID actor, UUID walletId, UUID seriesId, String ifMatch,
            BigDecimal newAmount, Integer fromIndex, LocalDate effectiveFrom) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (newAmount == null || newAmount.signum() <= 0 || newAmount.scale() > 2
                || (fromIndex == null) == (effectiveFrom == null)
                || fromIndex != null && fromIndex < 1) {
            throw invalid();
        }
        List<PriceRow> rows = jdbc.query("select mode, amount, first_date, interval_unit, "
                        + "interval_count, occurrence_count, until_date "
                        + "from transaction_series where wallet_id = ? and id = ?",
                (rs, row) -> new PriceRow(rs.getString(1), rs.getBigDecimal(2),
                        rs.getDate(3).toLocalDate(), rs.getString(4), rs.getInt(5),
                        (Integer) rs.getObject(6), rs.getDate(7) == null ? null
                                : rs.getDate(7).toLocalDate()), walletId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SERIES_NOT_FOUND",
                    "Series not found");
        }
        PriceRow row = rows.getFirst();
        List<SeriesSchedule.Revision> revisions = revisions(walletId, seriesId);
        int affectedIndex = effectiveFrom == null ? fromIndex
                : indexForDate(walletId, seriesId, row, revisions, effectiveFrom);
        if (!"RECURRING".equals(row.mode()) || row.count() != null
                && affectedIndex > row.count()) {
            throw invalid();
        }
        SeriesSchedule.Plan plan = SeriesSchedule.resolve(row.firstDate(),
                row.intervalUnit(), row.intervalCount(), row.amount(), affectedIndex,
                revisions);
        if (plan.cancelled() || row.untilDate() != null
                && plan.date().isAfter(row.untilDate())) {
            throw invalid();
        }
        View changed = editOccurrence(actor, walletId, seriesId, affectedIndex, ifMatch,
                new OccurrenceEdit("THIS_AND_FUTURE", "EDIT", newAmount, plan.date(),
                        plan.intervalUnit(), plan.intervalCount(), null, null, null, null, null, false));
        alerts.recordIncrease(walletId, seriesId, changed.version(), affectedIndex,
                plan.date(), plan.amount(), newAmount);
        return new PriceChange(plan.amount(), newAmount,
                newAmount.subtract(plan.amount()), affectedIndex, plan.date(),
                changed.version());
    }

    private int indexForDate(UUID walletId, UUID seriesId, PriceRow row,
            List<SeriesSchedule.Revision> revisions, LocalDate effectiveFrom) {
        Map<Integer, ExceptionRow> exceptions = new HashMap<>();
        jdbc.query("select occurrence_index, action, amount, planned_date "
                        + "from series_exception where wallet_id = ? and series_id = ?",
                (rs, number) -> Map.entry(rs.getInt(1), new ExceptionRow(rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4) == null ? null
                                : rs.getDate(4).toLocalDate())), walletId, seriesId)
                .forEach(entry -> exceptions.put(entry.getKey(), entry.getValue()));
        int limit = row.count() == null ? 10000 : row.count();
        for (int index = 1; index <= limit; index++) {
            SeriesSchedule.Plan plan = SeriesSchedule.resolve(row.firstDate(),
                    row.intervalUnit(), row.intervalCount(), row.amount(), index, revisions);
            if (plan.cancelled()) {
                continue;
            }
            LocalDate date = exceptions.containsKey(index)
                    && exceptions.get(index).plannedDate() != null
                    ? exceptions.get(index).plannedDate() : plan.date();
            if (row.untilDate() != null && date.isAfter(row.untilDate())) {
                break;
            }
            if (!date.isBefore(effectiveFrom) && (!exceptions.containsKey(index)
                    || !"CANCEL".equals(exceptions.get(index).action()))) {
                return index;
            }
        }
        throw invalid();
    }

    @Transactional
    View editOccurrence(UUID actor, UUID walletId, UUID seriesId, int index,
            String ifMatch, OccurrenceEdit edit) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        List<EditRow> rows = jdbc.query("select mode, first_date, interval_unit, "
                        + "interval_count, occurrence_count, until_date, version "
                        + "from transaction_series where wallet_id = ? and id = ? for update",
                (rs, row) -> new EditRow(rs.getString(1), rs.getDate(2).toLocalDate(),
                        rs.getString(3), rs.getInt(4), (Integer) rs.getObject(5),
                        rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate(),
                        rs.getLong(7)), walletId, seriesId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SERIES_NOT_FOUND",
                    "Series not found");
        }
        EditRow row = rows.getFirst();
        VersionGuard.check(ifMatch, row.version());
        if ("INSTALLMENTS".equals(row.mode())) {
            return changeInstallment(actor, walletId, seriesId, index, edit);
        }
        if (!"RECURRING".equals(row.mode()) || index < 1
                || row.count() != null && index > row.count()
                || edit == null || (!"THIS_ONLY".equals(edit.scope())
                    && !"THIS_AND_FUTURE".equals(edit.scope()))
                || !"EDIT".equals(edit.action()) && !"CANCEL".equals(edit.action())) {
            throw invalid();
        }
        if (edit.suggestedAccountId() != null) {
            accounts.requireActive(walletId, edit.suggestedAccountId());
        }
        List<SeriesSchedule.Revision> revisions = revisions(walletId, seriesId);
        LocalDate originalDate = SeriesSchedule.resolve(row.firstDate(), row.intervalUnit(),
                row.intervalCount(), BigDecimal.ONE, index, revisions).date();
        if (originalDate == null) {
            if (!"THIS_AND_FUTURE".equals(edit.scope())
                    || !"EDIT".equals(edit.action())) {
                throw invalid();
            }
            originalDate = SeriesCalendar.occurrenceDate(row.firstDate(),
                    row.intervalUnit(), row.intervalCount(), index);
        }
        if (row.untilDate() != null && originalDate.isAfter(row.untilDate())) {
            throw invalid();
        }
        List<LocalDate> effectiveDates = jdbc.query("select planned_date from (select planned_date, 0 as priority from cash_transaction where wallet_id = ? and series_id = ? and occurrence_index = ? "
                        + "union all select planned_date, 1 as priority from series_exception where wallet_id = ? and series_id = ? and occurrence_index = ? "
                        + "and action = 'EDIT' and planned_date is not null) dates order by priority limit 1",
                (rs, number) -> rs.getObject(1, LocalDate.class), walletId, seriesId, index, walletId, seriesId, index);
        LocalDate effectiveDate = effectiveDates.isEmpty() ? originalDate : effectiveDates.getFirst();
        if ("THIS_AND_FUTURE".equals(edit.scope())
                && java.time.YearMonth.from(effectiveDate).isBefore(java.time.YearMonth.from(today(walletId)))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_EDIT_SCOPE", "Past months allow individual edits only");
        }
        if ("THIS_AND_FUTURE".equals(edit.scope())) {
            if ("EDIT".equals(edit.action())) {
                BigDecimal base = jdbc.queryForObject("select amount from transaction_series where wallet_id = ? and id = ?",
                        BigDecimal.class, walletId, seriesId);
                SeriesSchedule.Plan plan = SeriesSchedule.resolve(row.firstDate(), row.intervalUnit(),
                        row.intervalCount(), base, index, revisions);
                if (plan.cancelled() && (edit.amount() == null || edit.plannedDate() == null
                        || edit.intervalUnit() == null || edit.intervalCount() == null)) {
                    throw invalid();
                }
                if (edit.description() != null || edit.goalCode() != null || edit.categoryPresent() || edit.suggestedAccountId() != null) {
                    reviseMetadata(walletId, seriesId, index, row.version() + 1, edit);
                }
                edit = new OccurrenceEdit(edit.scope(), edit.action(), edit.amount() == null ? plan.amount() : edit.amount(),
                        edit.plannedDate() == null ? plan.date() : edit.plannedDate(),
                        edit.intervalUnit() == null ? plan.intervalUnit() : edit.intervalUnit(),
                        edit.intervalCount() == null ? plan.intervalCount() : edit.intervalCount(), edit.futureTotalAmount(),
                        edit.description(), edit.goalCode(), edit.categoryId(), edit.suggestedAccountId(), edit.categoryPresent());
            }
            return reviseFuture(actor, walletId, seriesId, index, row, edit, originalDate);
        }
        if ("EDIT".equals(edit.action()) && (edit.description() != null || edit.goalCode() != null
                || edit.categoryPresent() || edit.suggestedAccountId() != null)) {
            return editIndividualMetadata(actor, walletId, seriesId, index, edit, originalDate);
        }
        Integer persisted = jdbc.queryForObject("select count(*) from cash_transaction "
                        + "where wallet_id = ? and series_id = ? and occurrence_index = ?",
                Integer.class, walletId, seriesId, index);
        if (persisted != null && persisted > 0) {
            if ("EDIT".equals(edit.action())) {
                return editIndividualMetadata(actor, walletId, seriesId, index, edit, originalDate);
            }
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_PROTECTED",
                    "Materialized occurrence requires individual transaction cancellation");
        }
        if ("EDIT".equals(edit.action()) && edit.amount() != null
                && (edit.amount().signum() <= 0 || edit.amount().scale() > 2)
                || "CANCEL".equals(edit.action())
                && (edit.amount() != null || edit.plannedDate() != null)) {
            throw invalid();
        }
        jdbc.update("insert into series_exception (wallet_id, series_id, "
                        + "occurrence_index, action, amount, planned_date) "
                        + "values (?, ?, ?, ?, ?, ?) on conflict (wallet_id, series_id, "
                        + "occurrence_index) do update set action = excluded.action, "
                        + "amount = coalesce(excluded.amount, series_exception.amount), "
                        + "planned_date = coalesce(excluded.planned_date, series_exception.planned_date), "
                        + "updated_at = now()",
                walletId, seriesId, index, edit.action(), edit.amount(), edit.plannedDate());
        jdbc.update("update transaction_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "SERIES_OCCURRENCE_CHANGED", "transaction_series",
                seriesId, "{}");
        return get(actor, walletId, seriesId);
    }

    private void reviseMetadata(UUID walletId, UUID seriesId, int index, long version, OccurrenceEdit edit) {
        List<SeriesMetadata> rows = jdbc.query("select s.kind, coalesce(r.description, s.description), "
                        + "coalesce(r.goal_code, s.goal_code), case when r.description is null then s.category_id else r.category_id end, coalesce(r.suggested_account_id, s.suggested_account_id) from transaction_series s "
                        + "left join lateral (select description, goal_code, category_id, suggested_account_id "
                        + "from cash_series_metadata_revision where wallet_id = s.wallet_id and series_id = s.id "
                        + "and start_index <= ? order by revision_number desc limit 1) r on true "
                        + "where s.wallet_id = ? and s.id = ?",
                (rs, row) -> new SeriesMetadata(rs.getString(1), rs.getString(2), rs.getString(3),
                        (UUID) rs.getObject(4), (UUID) rs.getObject(5)), index, walletId, seriesId);
        SeriesMetadata old = rows.getFirst();
        String description = edit.description() == null ? old.description() : edit.description().trim();
        String goal = edit.goalCode() == null ? old.goalCode() : edit.goalCode();
        UUID category = edit.categoryPresent() ? edit.categoryId() : old.categoryId();
        UUID account = edit.suggestedAccountId() == null ? old.suggestedAccountId() : edit.suggestedAccountId();
        if (description.isBlank() || description.length() > 255) {
            throw invalid();
        }
        classifications.validate(walletId, old.type(), goal, category);
        jdbc.update("insert into cash_series_metadata_revision (id, wallet_id, series_id, start_index, revision_number, "
                        + "description, goal_code, category_id, suggested_account_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), walletId, seriesId, index, version, description, goal, category, account);
        jdbc.update("update cash_transaction t set description = ?, goal_code = ?, category_id = ?, suggested_account_id = ?, "
                        + "version = version + 1 where t.wallet_id = ? and t.series_id = ? and t.occurrence_index >= ? "
                        + "and t.planned_date >= ? and t.cancelled_at is null and not exists (select 1 from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id and s.reversed_at is null) "
                        + "and not exists (select 1 from series_exception e where e.wallet_id = t.wallet_id "
                        + "and e.series_id = t.series_id and e.occurrence_index = t.occurrence_index)",
                description, goal, category, account, walletId, seriesId, index, LocalDate.now(clock.withZone(
                        ZoneId.of(jdbc.queryForObject("select zone_id from wallet where id = ?", String.class, walletId)))).withDayOfMonth(1));
    }

    private record Materialized(UUID id, int index) {
    }

    private record SeriesMetadata(String type, String description, String goalCode, UUID categoryId, UUID suggestedAccountId) {
    }

    private View editIndividualMetadata(UUID actor, UUID walletId, UUID seriesId, int index,
            OccurrenceEdit edit, LocalDate originalDate) {
        if (edit.description() != null && (edit.description().isBlank() || edit.description().trim().length() > 255)
                || edit.amount() != null && (edit.amount().signum() <= 0 || edit.amount().scale() > 2)
                || edit.intervalUnit() != null || edit.intervalCount() != null || edit.futureTotalAmount() != null) {
            throw invalid();
        }
        List<LocalDate> dates = jdbc.query("select planned_date from series_exception where wallet_id = ? "
                        + "and series_id = ? and occurrence_index = ? and action = 'EDIT' and planned_date is not null",
                (rs, row) -> rs.getObject(1, LocalDate.class), walletId, seriesId, index);
        LocalDate effective = dates.isEmpty() ? originalDate : dates.getFirst();
        materializer.materializeOccurrence(walletId, java.time.YearMonth.from(effective), seriesId, index);
        List<UUID> rows = jdbc.query("select id from cash_transaction where wallet_id = ? and series_id = ? "
                        + "and occurrence_index = ? and cancelled_at is null for update", (rs, row) -> (UUID) rs.getObject(1),
                walletId, seriesId, index);
        if (rows.isEmpty()) {
            throw invalid();
        }
        UUID transactionId = rows.getFirst();
        Integer paid = jdbc.queryForObject("select count(*) from cash_settlement where wallet_id = ? "
                + "and transaction_id = ? and reversed_at is null", Integer.class, walletId, transactionId);
        if (paid != null && paid > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_PROTECTED", "Settled occurrence is protected");
        }
        List<Metadata> values = jdbc.query("select kind, goal_code, category_id from cash_transaction "
                        + "where wallet_id = ? and id = ?", (rs, row) -> new Metadata(rs.getString(1), rs.getString(2),
                        (UUID) rs.getObject(3)), walletId, transactionId);
        Metadata current = values.getFirst();
        String goal = edit.goalCode() == null ? current.goalCode() : edit.goalCode();
        UUID category = edit.categoryPresent() ? edit.categoryId() : current.categoryId();
        classifications.validate(walletId, current.type(), goal, category);
        jdbc.update("update cash_transaction set description = coalesce(?, description), amount = coalesce(?, amount), "
                        + "planned_date = coalesce(?, planned_date), goal_code = ?, category_id = ?, suggested_account_id = coalesce(?, suggested_account_id), "
                        + "version = version + 1 where wallet_id = ? and id = ?",
                edit.description() == null ? null : edit.description().trim(), edit.amount(), edit.plannedDate(),
                goal, category, edit.suggestedAccountId(), walletId, transactionId);
        jdbc.update("insert into series_exception (wallet_id, series_id, occurrence_index, action) "
                        + "values (?, ?, ?, 'EDIT') on conflict (wallet_id, series_id, occurrence_index) do nothing",
                walletId, seriesId, index);
        jdbc.update("update transaction_series set version = version + 1 where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "SERIES_OCCURRENCE_CHANGED", "cash_transaction", transactionId, "{}");
        return get(actor, walletId, seriesId);
    }

    private record Metadata(String type, String goalCode, UUID categoryId) {
    }

    private View changeInstallment(UUID actor, UUID walletId, UUID seriesId,
            int index, OccurrenceEdit edit) {
        if (edit != null && "THIS_AND_FUTURE".equals(edit.scope())
                && "EDIT".equals(edit.action())) {
            return redistributeInstallments(actor, walletId, seriesId, index, edit);
        }
        if (index < 1 || edit == null || !"THIS_ONLY".equals(edit.scope())
                || !"CANCEL".equals(edit.action()) || edit.amount() != null
                || edit.plannedDate() != null || edit.futureTotalAmount() != null) {
            throw invalid();
        }
        List<UUID> occurrences = jdbc.query("select id from cash_transaction "
                        + "where wallet_id = ? and series_id = ? and occurrence_index = ? "
                        + "and cancelled_at is null for update",
                (rs, row) -> (UUID) rs.getObject(1), walletId, seriesId, index);
        if (occurrences.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_UNAVAILABLE",
                    "Installment does not exist or is already cancelled");
        }
        Integer paid = jdbc.queryForObject("select count(*) from cash_settlement "
                        + "where wallet_id = ? and transaction_id = ? and reversed_at is null",
                Integer.class, walletId, occurrences.getFirst());
        if (paid != null && paid > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_PROTECTED",
                    "Paid installment cannot be cancelled");
        }
        jdbc.update("update cash_transaction set cancelled_at = now(), "
                        + "cancellation_date = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?",
                today(walletId),
                walletId, occurrences.getFirst());
        jdbc.update("update transaction_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "INSTALLMENT_CANCELLED", "cash_transaction",
                occurrences.getFirst(), "{}");
        return get(actor, walletId, seriesId);
    }

    private View redistributeInstallments(UUID actor, UUID walletId, UUID seriesId,
            int index, OccurrenceEdit edit) {
        if (index < 1 || edit.futureTotalAmount() == null || edit.amount() != null
                || edit.plannedDate() != null || edit.intervalUnit() != null
                || edit.intervalCount() != null) {
            throw invalid();
        }
        List<LocalDate> pivotDates = jdbc.query("select planned_date from cash_transaction "
                        + "where wallet_id = ? and series_id = ? and occurrence_index = ?",
                (rs, row) -> rs.getDate(1).toLocalDate(), walletId, seriesId, index);
        if (pivotDates.isEmpty() || !pivotDates.getFirst().isAfter(today(walletId))) {
            throw invalid();
        }
        List<UUID> eligible = jdbc.query("select t.id from cash_transaction t "
                        + "where t.wallet_id = ? and t.series_id = ? "
                        + "and t.occurrence_index >= ? and t.cancelled_at is null "
                        + "and not exists (select 1 from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                        + "and s.reversed_at is null) order by t.occurrence_index for update of t",
                (rs, row) -> (UUID) rs.getObject(1), walletId, seriesId, index);
        List<BigDecimal> amounts;
        try {
            amounts = SeriesCalendar.installmentAmounts(edit.futureTotalAmount(),
                    eligible.size());
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
        for (int position = 0; position < eligible.size(); position++) {
            jdbc.update("update cash_transaction set amount = ?, version = version + 1 "
                            + "where wallet_id = ? and id = ?",
                    amounts.get(position), walletId, eligible.get(position));
        }
        jdbc.update("update transaction_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        audit.record(actor, walletId, "INSTALLMENTS_REDISTRIBUTED", "transaction_series",
                seriesId, "{}");
        List<UUID> protectedIds = jdbc.query("select t.id from cash_transaction t "
                        + "where t.wallet_id = ? and t.series_id = ? "
                        + "and t.occurrence_index >= ? and exists (select 1 "
                        + "from cash_settlement s where s.wallet_id = t.wallet_id "
                        + "and s.transaction_id = t.id and s.reversed_at is null) "
                        + "order by t.occurrence_index",
                (rs, row) -> (UUID) rs.getObject(1), walletId, seriesId, index);
        return get(actor, walletId, seriesId).withProtected(protectedIds);
    }

    private View reviseFuture(UUID actor, UUID walletId, UUID seriesId, int index,
            EditRow row, OccurrenceEdit edit, LocalDate pivotDate) {
        if ("EDIT".equals(edit.action()) && (edit.plannedDate() == null
                    || edit.plannedDate().isBefore(pivotDate)
                    || edit.amount() == null || edit.amount().signum() <= 0
                    || edit.amount().scale() > 2 || edit.intervalCount() == null
                    || edit.intervalCount() < 1
                    || (!"MONTH".equals(edit.intervalUnit())
                        && !"YEAR".equals(edit.intervalUnit())))) {
            throw invalid();
        }
        jdbc.update("insert into series_revision (id, wallet_id, series_id, "
                        + "start_index, action, amount, anchor_date, interval_unit, "
                        + "interval_count, revision_number) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), walletId, seriesId, index, edit.action(), edit.amount(),
                edit.plannedDate(), edit.intervalUnit(), edit.intervalCount(),
                row.version() + 1);
        LocalDate walletToday = LocalDate.now(clock.withZone(ZoneId.of(jdbc.queryForObject(
                "select zone_id from wallet where id = ?", String.class, walletId))));
        if ("CANCEL".equals(edit.action())) {
            jdbc.update("update cash_transaction t set cancelled_at = now(), cancellation_date = ?, "
                            + "series_cancelled = true, version = version + 1 where t.wallet_id = ? and t.series_id = ? "
                            + "and t.occurrence_index >= ? and t.planned_date >= ? and t.cancelled_at is null "
                            + "and not exists (select 1 from cash_settlement s where s.wallet_id = t.wallet_id "
                            + "and s.transaction_id = t.id and s.reversed_at is null) "
                            + "and not exists (select 1 from series_exception e where e.wallet_id = t.wallet_id "
                            + "and e.series_id = t.series_id and e.occurrence_index = t.occurrence_index)",
                    walletToday, walletId, seriesId, index, walletToday.withDayOfMonth(1));
        }
        if ("EDIT".equals(edit.action())) {
            jdbc.update("update cash_transaction t set cancelled_at = null, cancellation_date = null, "
                            + "series_cancelled = false where t.wallet_id = ? and t.series_id = ? "
                            + "and t.occurrence_index >= ? and t.series_cancelled and t.planned_date >= ? "
                            + "and not exists (select 1 from series_exception e where e.wallet_id = t.wallet_id "
                            + "and e.series_id = t.series_id and e.occurrence_index = t.occurrence_index)",
                    walletId, seriesId, index, walletToday.withDayOfMonth(1));
            LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(jdbc.queryForObject(
                    "select zone_id from wallet where id = ?", String.class, walletId))));
            List<Materialized> editable = jdbc.query("select t.id, t.occurrence_index from cash_transaction t "
                            + "where t.wallet_id = ? and t.series_id = ? and t.occurrence_index >= ? "
                            + "and t.planned_date >= ? and t.cancelled_at is null "
                            + "and not exists (select 1 from cash_settlement s where s.wallet_id = t.wallet_id "
                            + "and s.transaction_id = t.id and s.reversed_at is null) "
                            + "and not exists (select 1 from series_exception e where e.wallet_id = t.wallet_id "
                            + "and e.series_id = t.series_id and e.occurrence_index = t.occurrence_index) "
                            + "order by t.occurrence_index for update of t",
                    (rs, number) -> new Materialized((UUID) rs.getObject(1), rs.getInt(2)),
                    walletId, seriesId, index, today.withDayOfMonth(1));
            for (Materialized occurrence : editable) {
                LocalDate revisedDate = SeriesCalendar.occurrenceDate(edit.plannedDate(), edit.intervalUnit(),
                        edit.intervalCount(), occurrence.index() - index + 1);
                jdbc.update("update cash_transaction set amount = ?, planned_date = ?, version = version + 1 "
                        + "where wallet_id = ? and id = ?", edit.amount(), revisedDate, walletId, occurrence.id());
            }
        }
        jdbc.update("update transaction_series set version = version + 1 "
                        + "where wallet_id = ? and id = ?", walletId, seriesId);
        alerts.withdrawSuperseded(walletId, seriesId, row.version() + 1);
        audit.record(actor, walletId, "SERIES_REVISED", "transaction_series", seriesId, "{}");
        List<UUID> protectedIds = jdbc.query("select t.id from cash_transaction t "
                        + "where t.wallet_id = ? and t.series_id = ? "
                        + "and t.occurrence_index >= ? and (t.planned_date < ? "
                        + "or exists (select 1 from cash_settlement s "
                        + "where s.wallet_id = t.wallet_id and s.transaction_id = t.id "
                        + "and s.reversed_at is null)) order by t.occurrence_index",
                (rs, number) -> (UUID) rs.getObject(1), walletId, seriesId, index,
                today(walletId).withDayOfMonth(1));
        return get(actor, walletId, seriesId).withProtected(protectedIds);
    }

    private List<SeriesSchedule.Revision> revisions(UUID walletId, UUID seriesId) {
        return jdbc.query("select start_index, action, amount, anchor_date, "
                        + "interval_unit, interval_count from series_revision "
                        + "where wallet_id = ? and series_id = ? "
                        + "order by start_index, revision_number, id",
                (rs, number) -> new SeriesSchedule.Revision(rs.getInt(1),
                        rs.getString(2), rs.getBigDecimal(3), rs.getDate(4) == null
                                ? null : rs.getDate(4).toLocalDate(), rs.getString(5),
                        rs.getInt(6)), walletId, seriesId);
    }

    View get(UUID actor, UUID walletId, UUID id) {
        return get(actor, walletId, id, null, null);
    }

    View get(UUID actor, UUID walletId, UUID id, LocalDate from, LocalDate to) {
        access.requireMember(actor, walletId);
        if ((from == null) != (to == null) || from != null
                && (from.isAfter(to) || from.plusYears(2).isBefore(to))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER",
                    "Provide a date range of at most two years");
        }
        List<SeriesRow> rows = jdbc.query("select description, kind, mode, amount, first_date, "
                        + "occurrence_count, version, interval_unit, interval_count, until_date, "
                        + "goal_code, category_id, suggested_account_id "
                        + "from transaction_series "
                        + "where wallet_id = ? and id = ?",
                (rs, row) -> new SeriesRow(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getBigDecimal(4), rs.getDate(5).toLocalDate(),
                        (Integer) rs.getObject(6), rs.getLong(7), rs.getString(8),
                        rs.getInt(9), rs.getDate(10) == null ? null
                                : rs.getDate(10).toLocalDate(), rs.getString(11),
                        (UUID) rs.getObject(12), (UUID) rs.getObject(13)), walletId, id);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SERIES_NOT_FOUND",
                    "Series not found");
        }
        SeriesRow row = rows.getFirst();
        List<SeriesSchedule.Revision> revisions = revisions(walletId, id);
        Map<Integer, ExceptionRow> exceptions = new HashMap<>();
        jdbc.query("select occurrence_index, action, amount, planned_date "
                        + "from series_exception where wallet_id = ? and series_id = ?",
                (rs, number) -> Map.entry(rs.getInt(1), new ExceptionRow(rs.getString(2),
                        rs.getBigDecimal(3), rs.getDate(4) == null ? null
                                : rs.getDate(4).toLocalDate())), walletId, id)
                .forEach(entry -> exceptions.put(entry.getKey(), entry.getValue()));
        List<Occurrence> allOccurrences = jdbc.query("select id, occurrence_index, "
                        + "planned_date, amount, cancelled_at is not null, description, goal_code, "
                        + "category_id, suggested_account_id "
                        + "from cash_transaction "
                        + "where wallet_id = ? and series_id = ? order by occurrence_index",
                (rs, number) -> {
                    int index = rs.getInt(2);
                    SeriesSchedule.Plan plan = "RECURRING".equals(row.mode())
                            ? SeriesSchedule.resolve(row.firstDate(), row.intervalUnit(), row.intervalCount(),
                                    row.amount(), index, revisions) : null;
                    return new Occurrence((UUID) rs.getObject(1), index,
                            rs.getDate(3).toLocalDate(), rs.getBigDecimal(4), false,
                            rs.getBoolean(5), plan == null ? null : plan.intervalUnit(),
                            plan == null ? null : plan.intervalCount(), rs.getString(6), rs.getString(7),
                            (UUID) rs.getObject(8), (UUID) rs.getObject(9));
                }, walletId, id);
        List<Occurrence> occurrences = allOccurrences.stream()
                .filter(item -> from == null || !item.plannedDate().isBefore(from)
                        && !item.plannedDate().isAfter(to)).toList();
        if ("RECURRING".equals(row.mode())) {
            var projections = new java.util.ArrayList<Occurrence>();
            int limit = row.count() == null ? (from == null ? 12 : Integer.MAX_VALUE) : row.count();
            int lastChangedIndex = Math.max(exceptions.keySet().stream().mapToInt(Integer::intValue).max().orElse(0),
                    revisions.stream().mapToInt(SeriesSchedule.Revision::startIndex).max().orElse(0));
            for (int index = 1; index <= limit; index++) {
                SeriesSchedule.Plan plan = SeriesSchedule.resolve(row.firstDate(),
                        row.intervalUnit(), row.intervalCount(), row.amount(), index, revisions);
                if (plan.cancelled()) {
                    if (index >= lastChangedIndex) {
                        break;
                    }
                    continue;
                }
                LocalDate date = plan.date();
                ExceptionRow exception = exceptions.get(index);
                if (exception != null && "CANCEL".equals(exception.action())) {
                    continue;
                }
                if (exception != null && exception.plannedDate() != null) {
                    date = exception.plannedDate();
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
                if (row.untilDate() != null && date.isAfter(row.untilDate())) {
                    if (index >= lastChangedIndex) {
                        break;
                    }
                    continue;
                }
                final int occurrenceIndex = index;
                if (allOccurrences.stream().noneMatch(item -> item.index() == occurrenceIndex)) {
                    List<ProjectionMetadata> metadataRows = jdbc.query("select description, goal_code, category_id, suggested_account_id "
                                    + "from cash_series_metadata_revision where wallet_id = ? and series_id = ? "
                                    + "and start_index <= ? order by revision_number desc limit 1",
                            (rs, number) -> new ProjectionMetadata(rs.getString(1), rs.getString(2),
                                    (UUID) rs.getObject(3), (UUID) rs.getObject(4)), walletId, id, index);
                    ProjectionMetadata metadata = metadataRows.isEmpty()
                            ? new ProjectionMetadata(row.description(), row.goalCode(), row.categoryId(), row.suggestedAccountId())
                            : metadataRows.getFirst();
                    projections.add(new Occurrence(null, index, date,
                            exception != null && exception.amount() != null
                                    ? exception.amount() : plan.amount(), true, false,
                            plan.intervalUnit(), plan.intervalCount(), metadata.description(), metadata.goalCode(),
                            metadata.categoryId(), metadata.suggestedAccountId()));
                }
            }
            projections.addAll(occurrences);
            projections.sort(java.util.Comparator.comparingInt(Occurrence::index));
            occurrences = List.copyOf(projections);
        }
        return new View(id, walletId, row.description(), row.type(), row.mode(),
                row.amount(), row.firstDate(), row.count(), row.version(), occurrences,
                List.of());
    }

    private LocalDate today(UUID walletId) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?", String.class, walletId);
        return LocalDate.now(clock.withZone(ZoneId.of(zone)));
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SERIES",
                "Invalid installment series");
    }

    record Input(String mode, String type, String description, BigDecimal totalAmount,
                 BigDecimal amount, Integer count, LocalDate firstDate, String intervalUnit,
                 Integer intervalCount, LocalDate untilDate, String goalCode, UUID categoryId,
                 UUID suggestedAccountId) {
    }

    record OccurrenceEdit(String scope, String action, BigDecimal amount,
                          LocalDate plannedDate, String intervalUnit,
                          Integer intervalCount, BigDecimal futureTotalAmount, String description, String goalCode,
                          UUID categoryId, UUID suggestedAccountId, boolean categoryPresent) {
    }

    record PriceChange(@JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal previousAmount,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal newAmount,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal difference,
                       int firstOccurrenceIndex, LocalDate firstOccurrenceDate, long version) {
    }

    record Occurrence(UUID id, int index, LocalDate plannedDate,
                      @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                      boolean projected, boolean cancelled,
                      @JsonInclude(JsonInclude.Include.NON_NULL) String intervalUnit,
                      @JsonInclude(JsonInclude.Include.NON_NULL) Integer intervalCount,
                      String description, String goalCode, UUID categoryId, UUID suggestedAccountId) {
    }

    record View(UUID id, UUID walletId, String description, String type, String mode,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalAmount,
                LocalDate firstDate, Integer count, long version, List<Occurrence> occurrences,
                List<UUID> protectedOccurrenceIds) {

        View withProtected(List<UUID> ids) {
            return new View(id, walletId, description, type, mode, totalAmount, firstDate,
                    count, version, occurrences, ids);
        }
    }

    private record SeriesRow(String description, String type, String mode, BigDecimal amount,
                             LocalDate firstDate, Integer count, long version,
                             String intervalUnit, int intervalCount, LocalDate untilDate,
                             String goalCode, UUID categoryId, UUID suggestedAccountId) {
    }

    private record ProjectionMetadata(String description, String goalCode, UUID categoryId, UUID suggestedAccountId) {
    }

    private record EditRow(String mode, LocalDate firstDate, String intervalUnit,
                           int intervalCount, Integer count, LocalDate untilDate, long version) {
    }

    private record ExceptionRow(String action, BigDecimal amount, LocalDate plannedDate) {
    }

    private record PriceRow(String mode, BigDecimal amount, LocalDate firstDate,
                            String intervalUnit, int intervalCount, Integer count,
                            LocalDate untilDate) {
    }
}
