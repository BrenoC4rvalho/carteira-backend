package br.com.carteira.budget;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BudgetTargetService {

    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final AuditService audit;

    BudgetTargetService(JdbcTemplate jdbc, WalletAccess access, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    View get(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        List<View> saved = jdbc.query("select fixed_costs, comfort, goals, pleasures, knowledge, "
                        + "financial_freedom, version from budget_target where wallet_id = ?",
                (rs, row) -> new View(List.of(
                        new Target(Code.FIXED_COSTS, rs.getBigDecimal(1)),
                        new Target(Code.COMFORT, rs.getBigDecimal(2)),
                        new Target(Code.GOALS, rs.getBigDecimal(3)),
                        new Target(Code.PLEASURES, rs.getBigDecimal(4)),
                        new Target(Code.KNOWLEDGE, rs.getBigDecimal(5)),
                        new Target(Code.FINANCIAL_FREEDOM, rs.getBigDecimal(6))),
                        rs.getLong(7)), walletId);
        return saved.isEmpty() ? defaults() : saved.getFirst();
    }

    @Transactional
    View replace(UUID actor, UUID walletId, List<Target> targets, String ifMatch) {
        access.requireOwner(actor, walletId);
        access.requireActive(walletId);
        Map<Code, BigDecimal> values = validate(targets);
        // Serializing on the wallet also protects the first write, when no target row exists.
        jdbc.queryForObject("select version from wallet where id = ? for update",
                Long.class, walletId);
        long version = jdbc.query("select version from budget_target where wallet_id = ?",
                rs -> rs.next() ? rs.getLong(1) : 0L, walletId);
        VersionGuard.check(ifMatch, version);
        if (jdbc.queryForObject("select count(*) from budget_target where wallet_id = ?",
                Integer.class, walletId) == 0) {
            jdbc.update("insert into budget_target (wallet_id, fixed_costs, comfort, goals, "
                            + "pleasures, knowledge, financial_freedom, version) "
                            + "values (?, ?, ?, ?, ?, ?, ?, 1)", walletId,
                    values.get(Code.FIXED_COSTS), values.get(Code.COMFORT),
                    values.get(Code.GOALS), values.get(Code.PLEASURES),
                    values.get(Code.KNOWLEDGE), values.get(Code.FINANCIAL_FREEDOM));
        } else {
            jdbc.update("update budget_target set fixed_costs = ?, comfort = ?, goals = ?, "
                            + "pleasures = ?, knowledge = ?, financial_freedom = ?, "
                            + "version = version + 1 where wallet_id = ?",
                    values.get(Code.FIXED_COSTS), values.get(Code.COMFORT),
                    values.get(Code.GOALS), values.get(Code.PLEASURES),
                    values.get(Code.KNOWLEDGE), values.get(Code.FINANCIAL_FREEDOM), walletId);
        }
        audit.record(actor, walletId, "BUDGET_TARGETS_REPLACED", "wallet", walletId, "{}");
        return get(actor, walletId);
    }

    private Map<Code, BigDecimal> validate(List<Target> targets) {
        if (targets == null || targets.size() != Code.values().length) {
            throw invalid();
        }
        Map<Code, BigDecimal> values = new EnumMap<>(Code.class);
        for (Target target : targets) {
            if (target == null || target.code() == null || target.percentage() == null
                    || target.percentage().scale() > 2
                    || target.percentage().compareTo(ZERO) < 0
                    || target.percentage().compareTo(HUNDRED) > 0
                    || values.putIfAbsent(target.code(), target.percentage()) != null) {
                throw invalid();
            }
        }
        BigDecimal sum = values.values().stream().reduce(ZERO, BigDecimal::add);
        if (values.size() != Code.values().length || sum.compareTo(HUNDRED) != 0) {
            throw invalid();
        }
        return values;
    }

    private View defaults() {
        List<Target> targets = new ArrayList<>();
        for (Code code : Code.values()) {
            targets.add(new Target(code, code == Code.FINANCIAL_FREEDOM ? HUNDRED : ZERO));
        }
        return new View(targets, 0);
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TARGETS",
                "Exactly six unique target codes and a total of 100.00 are required");
    }

    enum Code {
        FIXED_COSTS, COMFORT, GOALS, PLEASURES, KNOWLEDGE, FINANCIAL_FREEDOM
    }

    record Target(Code code, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal percentage) {
    }

    record View(List<Target> targets, long version) {
    }
}
