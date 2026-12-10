package br.com.carteira.accounts;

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
public class MonthlyBankReconciliation {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public MonthlyBankReconciliation(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Totals totals(UUID walletId, YearMonth month) {
        String zone = jdbc.queryForObject("select zone_id from wallet where id = ?",
                String.class, walletId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(zone)));
        LocalDate asOf = month.isBefore(YearMonth.from(today))
                ? month.atEndOfMonth() : today;
        List<BigDecimal[]> flows = jdbc.query("select "
                        + "coalesce(sum(case when entry_type in "
                        + "('SETTLEMENT_IN', 'SETTLEMENT_REVERSAL_OUT') then delta "
                        + "else 0 end), 0), "
                        + "coalesce(sum(case when entry_type in "
                        + "('SETTLEMENT_OUT', 'SETTLEMENT_REVERSAL_IN', "
                        + "'CARD_PAYMENT_OUT', 'CARD_PAYMENT_REVERSE') then -delta "
                        + "else 0 end), 0), "
                        + "coalesce(sum(case when entry_type in ('TRANSFER_IN', 'TRANSFER_CORRECTION_OUT') "
                        + "then delta else 0 end), 0), "
                        + "coalesce(sum(case when entry_type in ('TRANSFER_OUT', 'TRANSFER_CORRECTION_IN') "
                        + "then -delta else 0 end), 0), "
                        + "coalesce(sum(case when entry_type = 'OPENING' "
                        + "then delta else 0 end), 0) "
                        + "from bank_entry where wallet_id = ? "
                        + "and effective_date >= ? and effective_date < ?",
                (rs, row) -> new BigDecimal[]{rs.getBigDecimal(1), rs.getBigDecimal(2),
                    rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5)},
                walletId, month.atDay(1), month.plusMonths(1).atDay(1));
        BigDecimal[] values = flows.getFirst();
        List<AccountBalance> accounts = jdbc.query("select a.id, a.name, a.status, "
                        + "coalesce((select sum(e.delta) from bank_entry e "
                        + "where e.wallet_id = a.wallet_id and e.account_id = a.id "
                        + "and e.effective_date <= ?), 0) "
                        + "from bank_account a where a.wallet_id = ? order by a.name, a.id",
                (rs, row) -> new AccountBalance((UUID) rs.getObject(1),
                        rs.getString(2), rs.getString(3), rs.getBigDecimal(4).setScale(2)),
                asOf, walletId);
        BigDecimal total = accounts.stream().map(AccountBalance::balance)
                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        return new Totals(asOf, values[0].setScale(2), values[1].setScale(2),
                values[2].setScale(2), values[3].setScale(2), values[4].setScale(2),
                total, accounts);
    }

    public record AccountBalance(UUID id, String name, String status,
                                 @JsonFormat(shape = JsonFormat.Shape.STRING)
                                 BigDecimal balance) {
    }

    public record Totals(LocalDate asOfDate, BigDecimal cashReceived,
                         BigDecimal cashPaid, BigDecimal transfersIn,
                         BigDecimal transfersOut, BigDecimal openingFlows,
                         BigDecimal balanceTotal, List<AccountBalance> accounts) {
    }
}
