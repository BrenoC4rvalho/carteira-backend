package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.transactions.MonthlyCashProjection;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class MonthlyOverviewService {

    private final WalletAccess access;
    private final MonthlyCashProjection cash;

    MonthlyOverviewService(WalletAccess access, MonthlyCashProjection cash) {
        this.access = access;
        this.cash = cash;
    }

    View get(UUID actor, UUID walletId, String monthText) {
        access.requireMember(actor, walletId);
        YearMonth month;
        try {
            month = YearMonth.parse(monthText);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MONTH",
                    "Expected month in YYYY-MM format");
        }
        MonthlyCashProjection.Totals totals = cash.totals(walletId, month);
        return new View(month.toString(), totals.plannedIncome(),
                totals.plannedCashExpense(), totals.openCashExpense());
    }

    record View(String month,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedIncome,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedCashExpense,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openCashExpense) {
    }
}
