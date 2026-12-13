package br.com.carteira.schedule;

import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SeriesAlertService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final Clock clock;

    SeriesAlertService(JdbcTemplate jdbc, WalletAccess access, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = clock;
    }

    void recordIncrease(UUID walletId, UUID seriesId, long revision,
            int index, LocalDate date, BigDecimal previous, BigDecimal next) {
        if (next.compareTo(previous) <= 0) {
            return;
        }
        jdbc.update("insert into series_price_change (wallet_id, series_id, "
                        + "revision_number, first_occurrence_index, first_occurrence_date, "
                        + "previous_amount, new_amount) values (?, ?, ?, ?, ?, ?, ?) "
                        + "on conflict (wallet_id, series_id, revision_number) do nothing",
                walletId, seriesId, revision, index, date, previous, next);
        LocalDate today = today(walletId);
        if (date.isBefore(today) || date.isAfter(YearMonth.from(today)
                .plusMonths(1).atEndOfMonth())) {
            return;
        }
        jdbc.update("insert into series_alert (id, wallet_id, series_id, revision_number, "
                        + "first_occurrence_index, first_occurrence_date, previous_amount, "
                        + "new_amount, difference) values (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "on conflict (wallet_id, series_id, revision_number) do nothing",
                UUID.randomUUID(), walletId, seriesId, revision, index, date,
                previous, next, next.subtract(previous));
    }

    void withdrawSuperseded(UUID walletId, UUID seriesId, long newRevision) {
        jdbc.update("update series_price_change set active = false "
                        + "where wallet_id = ? and series_id = ? and revision_number < ? "
                        + "and active",
                walletId, seriesId, newRevision);
        jdbc.update("update series_alert set withdrawn_at = now() "
                        + "where wallet_id = ? and series_id = ? "
                        + "and revision_number < ? and withdrawn_at is null",
                walletId, seriesId, newRevision);
    }

    public void recordCardIncrease(UUID walletId, UUID cardId, UUID seriesId, long revision,
            int index, LocalDate date, BigDecimal previous, BigDecimal next) {
        if (next.compareTo(previous) <= 0) return;
        jdbc.update("insert into card_series_price_change (wallet_id,card_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount) "
                        + "values (?,?,?,?,?,?,?,?) on conflict do nothing", walletId, cardId, seriesId, revision, index, date, previous, next);
        LocalDate today = today(walletId);
        if (!date.isBefore(today) && !date.isAfter(YearMonth.from(today).plusMonths(1).atEndOfMonth())) {
            jdbc.update("insert into card_series_alert (id,wallet_id,card_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount,difference) "
                            + "values (?,?,?,?,?,?,?,?,?,?) on conflict do nothing", UUID.randomUUID(), walletId, cardId, seriesId, revision, index, date, previous, next, next.subtract(previous));
        }
    }

    public void withdrawCardSuperseded(UUID walletId, UUID seriesId, long revision) {
        jdbc.update("update card_series_price_change set active = false where wallet_id = ? and series_id = ? and revision_number < ? and active", walletId, seriesId, revision);
        jdbc.update("update card_series_alert set withdrawn_at = now() where wallet_id = ? and series_id = ? and revision_number < ? and withdrawn_at is null", walletId, seriesId, revision);
    }

    void generateEligible(UUID walletId, LocalDate processingDate) {
        jdbc.update("insert into series_alert (id, wallet_id, series_id, revision_number, "
                        + "first_occurrence_index, first_occurrence_date, previous_amount, "
                        + "new_amount, difference) "
                        + "select gen_random_uuid(), p.wallet_id, p.series_id, "
                        + "p.revision_number, p.first_occurrence_index, "
                        + "p.first_occurrence_date, p.previous_amount, p.new_amount, "
                        + "p.new_amount - p.previous_amount from series_price_change p "
                        + "where p.wallet_id = ? and p.active "
                        + "and p.new_amount > p.previous_amount "
                        + "and p.first_occurrence_date >= ? "
                        + "and p.first_occurrence_date <= ? "
                        + "on conflict (wallet_id, series_id, revision_number) do nothing",
                walletId, processingDate, YearMonth.from(processingDate)
                        .plusMonths(1).atEndOfMonth());
        jdbc.update("insert into card_series_alert (id,wallet_id,card_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount,difference) "
                        + "select gen_random_uuid(),wallet_id,card_id,series_id,revision_number,first_occurrence_index,first_occurrence_date,previous_amount,new_amount,new_amount-previous_amount "
                        + "from card_series_price_change where wallet_id = ? and active and new_amount > previous_amount "
                        + "and first_occurrence_date >= ? and first_occurrence_date <= ? on conflict do nothing",
                walletId, processingDate, YearMonth.from(processingDate).plusMonths(1).atEndOfMonth());
        jdbc.update("update card_series_alert set withdrawn_at = now() where wallet_id = ? and withdrawn_at is null and first_occurrence_date < ?", walletId, processingDate);
        jdbc.update("update series_alert set withdrawn_at = now() "
                        + "where wallet_id = ? and withdrawn_at is null "
                        + "and first_occurrence_date < ?",
                walletId, processingDate);
    }

    List<Alert> active(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        LocalDate today = today(walletId);
        return jdbc.query("select id, series_id, revision_number, first_occurrence_index, first_occurrence_date, previous_amount, new_amount, difference, card_id from ("
                        + "select id, series_id, revision_number, first_occurrence_index, first_occurrence_date, previous_amount, new_amount, difference, null::uuid as card_id from series_alert "
                        + "where wallet_id = ? and withdrawn_at is null and first_occurrence_date >= ? union all "
                        + "select id, series_id, revision_number, first_occurrence_index, first_occurrence_date, previous_amount, new_amount, difference, card_id from card_series_alert "
                        + "where wallet_id = ? and withdrawn_at is null and first_occurrence_date >= ?) combined order by first_occurrence_date, id",
                (rs, row) -> new Alert((UUID) rs.getObject(1), (UUID) rs.getObject(2),
                        rs.getLong(3), rs.getInt(4), rs.getDate(5).toLocalDate(),
                        rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), (UUID) rs.getObject(9)),
                walletId, today, walletId, today);
    }

    private LocalDate today(UUID walletId) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        return LocalDate.now(clock.withZone(ZoneId.of(zone)));
    }

    record Alert(UUID id, UUID seriesId, long revisionNumber, int firstOccurrenceIndex,
                 LocalDate firstOccurrenceDate,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal previousAmount,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal newAmount,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal difference, UUID cardId) {
    }
}
