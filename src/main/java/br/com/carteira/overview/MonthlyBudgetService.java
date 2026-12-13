package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.budget.BudgetTargetReader;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MonthlyBudgetService {
    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final BudgetTargetReader targets;
    private final MonthlyOverviewService overview;
    private final AuditService audit;

    MonthlyBudgetService(JdbcTemplate jdbc, WalletAccess access, BudgetTargetReader targets,
            MonthlyOverviewService overview, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.targets = targets;
        this.overview = overview;
        this.audit = audit;
    }

    View get(UUID actor, UUID walletId, String text) {
        access.requireMember(actor, walletId);
        YearMonth month = month(text);
        Row row = row(walletId, month);
        MonthlyOverviewService.View monthly = overview.get(actor, walletId, text);
        BigDecimal income = monthly.plannedIncome();
        Map<String, BigDecimal> percentages = row == null ? targets.current(walletId).percentages() : row.percentages();
        BigDecimal planned = row == null ? null : "INCOME".equals(row.mode()) ? income : row.amount();
        Map<String, BigDecimal> allocated = GoalAllocator.allocate(planned == null ? income : planned, percentages);
        List<Contribution> contributions = contributions(walletId, month);
        BigDecimal net = contributions.stream().map(Contribution::amount).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
        BigDecimal positiveContribution = net.max(BigDecimal.ZERO).setScale(2);
        BigDecimal expenses = monthly.plannedExpenseWithProjections().setScale(2);
        BigDecimal committed = expenses.add(positiveContribution).setScale(2);
        BigDecimal available = planned == null ? null : planned.subtract(committed).setScale(2);
        BigDecimal utilization = planned == null || planned.signum() == 0 ? null
                : committed.multiply(new BigDecimal("100")).divide(planned, 2, RoundingMode.HALF_UP);
        List<String> alerts = new ArrayList<>();
        if (planned != null && committed.compareTo(planned) > 0) {
            alerts.add("BUDGET_EXCEEDED");
        }
        if (planned != null && planned.compareTo(income) > 0) {
            alerts.add("BUDGET_EXCEEDS_INCOME");
        }
        List<Target> result = new ArrayList<>();
        BigDecimal classified = BigDecimal.ZERO;
        for (MonthlyOverviewService.GoalView goal : monthly.goals()) {
            BigDecimal expense = goal.confirmedSpending().add(goal.projectedAdditional()).setScale(2);
            classified = classified.add(expense);
            boolean freedom = "FINANCIAL_FREEDOM".equals(goal.code());
            BigDecimal actual = freedom ? net : expense;
            BigDecimal limit = allocated.get(goal.code());
            boolean exceeded = !freedom && planned != null && actual.compareTo(limit) > 0;
            if (exceeded && !alerts.contains("GOAL_EXCEEDED")) {
                alerts.add("GOAL_EXCEEDED");
            }
            result.add(new Target(goal.code(), percentages.get(goal.code()), limit, expense, actual,
                    limit.subtract(actual).setScale(2), freedom ? "MINIMUM" : "MAXIMUM", exceeded));
        }
        BigDecimal withoutGoal = expenses.subtract(classified).setScale(2);
        return new View(text, row != null, row == null ? "CUSTOM" : row.mode(), planned,
                income, income, row(walletId, month.minusMonths(1)) != null, result,
                row == null ? null : row.author(), row == null ? 0 : row.version(), expenses,
                withoutGoal, net, committed, available, utilization, List.copyOf(alerts), contributions);

    }

    @Transactional
    View put(UUID actor, UUID walletId, String text, String ifMatch, Input input) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        YearMonth month = month(text);
        jdbc.queryForObject("select version from wallet where id = ? for update", Long.class, walletId);
        Row old = row(walletId, month);
        long version = old == null ? 0 : old.version();
        VersionGuard.check(ifMatch, version);
        if (input == null || input.mode() == null || !List.of("CUSTOM", "INCOME", "PREVIOUS").contains(input.mode())) {
            throw invalid();
        }
        Map<String, BigDecimal> values = input.percentages() == null
                ? old == null ? targets.current(walletId).percentages() : old.percentages() : input.percentages();
        try {
            GoalAllocator.allocate(BigDecimal.ZERO.setScale(2), values);
        } catch (RuntimeException error) {
            throw invalid();
        }
        BigDecimal amount = switch (input.mode()) {
            case "CUSTOM" -> input.amount();
            case "PREVIOUS" -> {
                Row previous = row(walletId, month.minusMonths(1));
                if (previous == null) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PREVIOUS_BUDGET_MISSING", "Previous month has no budget");
                }
                yield "INCOME".equals(previous.mode())
                        ? overview.get(actor, walletId, month.minusMonths(1).toString()).plannedIncome() : previous.amount();
            }
            default -> null;
        };
        if ("CUSTOM".equals(input.mode()) && (amount == null || amount.signum() < 0 || amount.scale() > 2
                || amount.precision() - amount.scale() > 17) || !"CUSTOM".equals(input.mode()) && input.amount() != null) {
            throw invalid();
        }
        jdbc.update("insert into monthly_budget (wallet_id,month,mode,amount,fixed_costs,comfort,goals,pleasures,knowledge,financial_freedom,author_user_id,version) "
                        + "values (?,?,?,?,?,?,?,?,?,?,?,?) on conflict(wallet_id,month) do update set mode=excluded.mode,amount=excluded.amount, "
                        + "fixed_costs=excluded.fixed_costs,comfort=excluded.comfort,goals=excluded.goals,pleasures=excluded.pleasures, "
                        + "knowledge=excluded.knowledge,financial_freedom=excluded.financial_freedom,author_user_id=excluded.author_user_id, "
                        + "version=excluded.version,updated_at=now()",
                walletId, month.atDay(1), input.mode(), amount, values.get("FIXED_COSTS"), values.get("COMFORT"),
                values.get("GOALS"), values.get("PLEASURES"), values.get("KNOWLEDGE"), values.get("FINANCIAL_FREEDOM"), actor, version + 1);
        audit.record(actor, walletId, "MONTHLY_BUDGET_UPDATED", "wallet", walletId, "{}");
        return get(actor, walletId, text);
    }

    private List<Contribution> contributions(UUID walletId, YearMonth month) {
        String direction = "case when source_account_type = 'CHECKING' and destination_account_type in ('INVESTMENT','EMERGENCY_RESERVE') then amount "
                + "when source_account_type in ('INVESTMENT','EMERGENCY_RESERVE') and destination_account_type = 'CHECKING' then -amount else 0 end";
        return jdbc.query("select id, effective_date, " + direction + ", classification_estimated, false from bank_transfer "
                        + "where wallet_id = ? and effective_date >= ? and effective_date < ? and (" + direction + ") <> 0 "
                        + "union all select id, reversal_date, -(" + direction + "), classification_estimated, true from bank_transfer "
                        + "where wallet_id = ? and reversal_date >= ? and reversal_date < ? and (" + direction + ") <> 0 order by 2, 1",
                (rs, n) -> new Contribution((UUID) rs.getObject(1), rs.getObject(2, LocalDate.class),
                        rs.getBigDecimal(3).setScale(2), rs.getBoolean(4), rs.getBoolean(5)),
                walletId, month.atDay(1), month.plusMonths(1).atDay(1), walletId, month.atDay(1), month.plusMonths(1).atDay(1));
    }

    private Row row(UUID walletId, YearMonth month) {
        List<Row> rows = jdbc.query("select mode,amount,fixed_costs,comfort,goals,pleasures,knowledge,financial_freedom,author_user_id,version "
                        + "from monthly_budget where wallet_id = ? and month = ?", (rs, number) -> {
                    Map<String, BigDecimal> values = new LinkedHashMap<>();
                    for (int i = 0; i < GoalAllocator.ORDER.size(); i++) {
                        values.put(GoalAllocator.ORDER.get(i), rs.getBigDecimal(i + 3));
                    }
                    return new Row(rs.getString(1), rs.getBigDecimal(2), values, (UUID) rs.getObject(9), rs.getLong(10));
                }, walletId, month.atDay(1));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private YearMonth month(String text) {
        try {
            if (!text.matches("[0-9]{4}-(0[1-9]|1[0-2])")) {
                throw new IllegalArgumentException();
            }
            return YearMonth.parse(text);
        } catch (RuntimeException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MONTH", "Expected YYYY-MM");
        }
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_MONTHLY_BUDGET", "Provide a valid mode, amount and six percentages totaling 100");
    }

    record Input(String mode, BigDecimal amount, Map<String, BigDecimal> percentages) { }
    private record Row(String mode, BigDecimal amount, Map<String, BigDecimal> percentages, UUID author, long version) { }
    record Contribution(UUID transferId, LocalDate date, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount,
                        boolean estimated, boolean reversal) { }
    record Target(String code, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal percentage,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal budgeted,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal expense,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal actual,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal difference,
                  String direction, boolean exceeded) { }
    record View(String month, boolean configured, String mode,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal plannedAmount,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal predictedIncome,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal suggestedAmount,
                boolean previousAvailable, List<Target> targets, UUID authorId, long version,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal expenses,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal withoutGoal,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal netContributions,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal committed,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal available,
                @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal utilization,
                List<String> alerts, List<Contribution> contributions) { }
}
