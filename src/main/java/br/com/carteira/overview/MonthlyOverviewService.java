package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.accounts.MonthlyBankReconciliation;
import br.com.carteira.budget.BudgetTargetReader;
import br.com.carteira.cards.MonthlyCardProjection;
import br.com.carteira.transactions.MonthlyCashProjection;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class MonthlyOverviewService {

    private final WalletAccess access;
    private final MonthlyCashProjection cash;
    private final MonthlyCardProjection cards;
    private final MonthlyBankReconciliation bank;
    private final BudgetTargetReader targets;

    MonthlyOverviewService(WalletAccess access, MonthlyCashProjection cash,
            MonthlyCardProjection cards, MonthlyBankReconciliation bank,
            BudgetTargetReader targets) {
        this.access = access;
        this.cash = cash;
        this.cards = cards;
        this.bank = bank;
        this.targets = targets;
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
        MonthlyCardProjection.Totals invoices = cards.totals(actor, walletId, month);
        MonthlyBankReconciliation.Totals reconciliation = bank.totals(walletId, month);
        BudgetTargetReader.Targets target = targets.current(walletId);
        Map<String, BigDecimal> budgeted = GoalAllocator.allocate(totals.plannedIncome(),
                target.percentages());
        Map<String, BigDecimal> cashByGoal = cash.expenseByGoal(walletId, month);
        MonthlyCardProjection.GoalTotals cardByGoal = cards.byGoal(actor, walletId, month);
        List<GoalView> goals = new ArrayList<>();
        for (String code : GoalAllocator.ORDER) {
            BigDecimal confirmed = cashByGoal.getOrDefault(code, BigDecimal.ZERO)
                    .add(cardByGoal.confirmed().getOrDefault(code, BigDecimal.ZERO))
                    .setScale(2);
            BigDecimal projected = cardByGoal.projected()
                    .getOrDefault(code, BigDecimal.ZERO).setScale(2);
            BigDecimal allocation = budgeted.get(code);
            goals.add(new GoalView(code, target.percentages().get(code), allocation,
                    confirmed, projected, allocation.subtract(confirmed)
                            .subtract(projected)));
        }
        return new View(month.toString(), totals.plannedIncome(),
                totals.plannedCashExpense(), totals.openCashExpense(),
                invoices.confirmed(), invoices.projected(), invoices.open(),
                totals.plannedCashExpense().add(invoices.confirmed()),
                totals.plannedCashExpense().add(invoices.confirmed())
                        .add(invoices.projected()), reconciliation.asOfDate(),
                reconciliation.cashReceived(), reconciliation.cashPaid(),
                reconciliation.transfersIn(), reconciliation.transfersOut(),
                reconciliation.openingFlows(), reconciliation.balanceTotal(),
                reconciliation.accounts(), target.version(), goals);
    }

    record View(String month,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedIncome,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedCashExpense,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openCashExpense,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedInvoicesConfirmed,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedInvoicesProjected,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openInvoices,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedExpenseConfirmed,
                @JsonFormat(shape = JsonFormat.Shape.STRING)
                BigDecimal plannedExpenseWithProjections,
                LocalDate asOfDate,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal cashReceived,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal cashPaid,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal transfersIn,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal transfersOut,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openingFlows,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal balanceTotal,
                List<MonthlyBankReconciliation.AccountBalance> accounts,
                long targetVersion, List<GoalView> goals) {
    }

    record GoalView(String code,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal percentage,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal budgeted,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal confirmedSpending,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal projectedAdditional,
                    @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal difference) {
    }
}
