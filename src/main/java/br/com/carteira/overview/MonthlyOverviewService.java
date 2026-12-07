package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.accounts.MonthlyBankReconciliation;
import br.com.carteira.budget.BudgetTargetReader;
import br.com.carteira.cards.MonthlyCardProjection;
import br.com.carteira.schedule.MonthlySeriesProjection;
import br.com.carteira.transactions.MonthlyCashProjection;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class MonthlyOverviewService {

    private final WalletAccess access;
    private final MonthlyCashProjection cash;
    private final MonthlyCardProjection cards;
    private final MonthlySeriesProjection series;
    private final MonthlyBankReconciliation bank;
    private final BudgetTargetReader targets;

    MonthlyOverviewService(WalletAccess access, MonthlyCashProjection cash,
            MonthlyCardProjection cards, MonthlySeriesProjection series,
            MonthlyBankReconciliation bank,
            BudgetTargetReader targets) {
        this.access = access;
        this.cash = cash;
        this.cards = cards;
        this.series = series;
        this.bank = bank;
        this.targets = targets;
    }

    View get(UUID actor, UUID walletId, String monthText) {
        access.requireMember(actor, walletId);
        YearMonth month = parseMonth(monthText);
        MonthlyCashProjection.Totals totals = cash.totals(walletId, month);
        List<MonthlySeriesProjection.Forecast> forecasts = series.forecasts(actor,
                walletId, month);
        BigDecimal projectedIncome = BigDecimal.ZERO;
        BigDecimal projectedExpense = BigDecimal.ZERO;
        for (var forecast : forecasts) {
            if ("INCOME".equals(forecast.type())) {
                projectedIncome = projectedIncome.add(forecast.amount());
            } else {
                projectedExpense = projectedExpense.add(forecast.amount());
            }
        }
        BigDecimal plannedIncome = totals.plannedIncome().add(projectedIncome);
        BigDecimal plannedCashExpense = totals.plannedCashExpense().add(projectedExpense);
        MonthlyCardProjection.Totals invoices = cards.totals(actor, walletId, month);
        MonthlyBankReconciliation.Totals reconciliation = bank.totals(walletId, month);
        BudgetTargetReader.Targets target = targets.current(walletId);
        Map<String, BigDecimal> budgeted = GoalAllocator.allocate(plannedIncome,
                target.percentages());
        Map<String, BigDecimal> cashByGoal = cash.expenseByGoal(walletId, month);
        for (var forecast : forecasts) {
            if ("EXPENSE".equals(forecast.type())) {
                cashByGoal.merge(forecast.goalCode(), forecast.amount(), BigDecimal::add);
            }
        }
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
        return new View(month.toString(), plannedIncome,
                plannedCashExpense, totals.openCashExpense().add(projectedExpense),
                invoices.confirmed(), invoices.projected(), invoices.open(),
                plannedCashExpense.add(invoices.confirmed()),
                plannedCashExpense.add(invoices.confirmed())
                        .add(invoices.projected()), reconciliation.asOfDate(),
                reconciliation.cashReceived(), reconciliation.cashPaid(),
                reconciliation.transfersIn(), reconciliation.transfersOut(),
                reconciliation.openingFlows(), reconciliation.balanceTotal(),
                reconciliation.accounts(), target.version(), goals);
    }

    Page items(UUID actor, UUID walletId, String monthText, int page, int size) {
        access.requireMember(actor, walletId);
        YearMonth month = parseMonth(monthText);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                    "Page must be nonnegative and size must be 1 to 100");
        }
        List<Item> combined = new ArrayList<>();
        for (MonthlyCashProjection.CashItem cashItem : cash.items(walletId, month)) {
            combined.add(new Item(cashItem.id(), "CASH_TRANSACTION",
                    cashItem.plannedDate(), cashItem.description(), cashItem.type(),
                    cashItem.amount(), BigDecimal.ZERO.setScale(2),
                    cashItem.openAmount(), "/api/v1/wallets/" + walletId
                            + "/transactions/" + cashItem.id()));
        }
        for (var forecast : series.forecasts(actor, walletId, month)) {
            String key = forecast.seriesId() + ":" + forecast.occurrenceIndex();
            UUID itemId = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
            combined.add(new Item(itemId, "CASH_SERIES_FORECAST",
                    forecast.plannedDate(), forecast.description(), forecast.type(),
                    BigDecimal.ZERO.setScale(2), forecast.amount().setScale(2),
                    forecast.amount().setScale(2), "/api/v1/wallets/" + walletId
                            + "/transaction-series/" + forecast.seriesId()));
        }
        for (MonthlyCardProjection.InvoiceItem invoice : cards.items(actor, walletId, month)) {
            combined.add(new Item(invoice.id(), "CARD_INVOICE", invoice.dueDate(),
                    "Fatura " + invoice.closingMonth(), "EXPENSE",
                    invoice.confirmedAmount(), invoice.projectedAdditional(),
                    invoice.openAmount(), "/api/v1/wallets/" + walletId
                            + "/cards/" + invoice.cardId() + "/invoices/"
                            + invoice.closingMonth()));
        }
        combined.sort(Comparator.comparing(Item::date).thenComparing(Item::id));
        long start = (long) page * size;
        List<Item> selected = start >= combined.size() ? List.of()
                : combined.subList((int) start, (int) Math.min(start + size,
                        combined.size()));
        return new Page(selected, combined.size(), page, size);
    }

    private static YearMonth parseMonth(String text) {
        try {
            return YearMonth.parse(text);
        } catch (RuntimeException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MONTH",
                    "Expected month in YYYY-MM format");
        }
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

    record Item(UUID id, String kind, LocalDate date, String description, String type,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal confirmedAmount,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal projectedAdditional,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal openAmount,
                String detailPath) {
    }

    record Page(List<Item> items, long total, int page, int size) {
    }
}
