package br.com.carteira.transactions;

import br.com.carteira.ApiException;
import br.com.carteira.AuditService;
import br.com.carteira.wallets.WalletAccess;
import br.com.carteira.schedule.SeriesMaterializer;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class BatchSettlementService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;
    private final CashTransactionService transactions;
    private final AuditService audit;
    private final SeriesMaterializer materializer;

    BatchSettlementService(JdbcTemplate jdbc, WalletAccess access,
            CashTransactionService transactions, AuditService audit,
            SeriesMaterializer materializer) {
        this.jdbc = jdbc;
        this.access = access;
        this.transactions = transactions;
        this.audit = audit;
        this.materializer = materializer;
    }

    @Transactional
    Result settle(UUID actor, UUID walletId, Request request) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        if (!"INCOME".equals(request.type()) && !"EXPENSE".equals(request.type())) {
            throw invalid();
        }
        boolean monthly = request.month() != null;
        if (monthly == (request.ids() != null)) {
            throw invalid();
        }
        List<UUID> ids = monthly ? monthIds(walletId, request) : request.ids();
        if ((!monthly && ids.isEmpty()) || ids.contains(null)
                || ids.size() != new HashSet<>(ids).size()) {
            throw invalid();
        }
        List<UUID> ordered = new ArrayList<>(ids);
        ordered.sort(Comparator.naturalOrder());
        Map<UUID, Override> overrides = new HashMap<>();
        if (monthly && request.overrides() != null) {
            throw invalid();
        }
        if (request.overrides() != null) {
            for (Override override : request.overrides()) {
                if (override == null || override.id() == null
                        || !ids.contains(override.id())
                        || overrides.putIfAbsent(override.id(), override) != null) {
                    throw invalid();
                }
            }
        }
        if (ids.isEmpty()) {
            return new Result(0, List.of(), BigDecimal.ZERO.setScale(2));
        }
        List<Selected> selected = jdbc.query("select id, kind, cancelled_at is not null "
                        + "from cash_transaction where wallet_id = ? and id = any(?) "
                        + "order by id for update",
                (rs, row) -> new Selected((UUID) rs.getObject(1),
                        rs.getString(2), rs.getBoolean(3)),
                walletId, ordered.toArray(UUID[]::new));
        if (selected.size() != ordered.size()) {
            throw invalid();
        }
        for (Selected item : selected) {
            if (!item.type().equals(request.type()) || item.cancelled()
                    || transactions.get(actor, walletId, item.id())
                            .remainingAmount().signum() == 0) {
                throw invalid();
            }
        }
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (UUID id : ordered) {
            var current = transactions.get(actor, walletId, id);
            Override override = overrides.get(id);
            UUID accountId = override != null && override.accountId() != null
                    ? override.accountId() : request.accountId();
            LocalDate date = override != null && override.effectiveDate() != null
                    ? override.effectiveDate() : request.effectiveDate();
            transactions.settle(actor, walletId, id, accountId,
                    current.remainingAmount(), date);
            total = total.add(current.remainingAmount());
        }
        audit.record(actor, walletId, "TRANSACTIONS_BATCH_SETTLED", "wallet", walletId, "{}");
        return new Result(ordered.size(), ordered, total);
    }

    private List<UUID> monthIds(UUID walletId, Request request) {
        YearMonth month;
        try {
            month = YearMonth.parse(request.month());
        } catch (DateTimeParseException exception) {
            throw invalid();
        }
        materializer.materializeMonth(walletId, month);
        return jdbc.query("select t.id from cash_transaction t "
                        + "where t.wallet_id = ? and t.kind = ? and t.cancelled_at is null "
                        + "and t.planned_date >= ? and t.planned_date < ? "
                        + "and t.amount > (select coalesce(sum(s.amount), 0) "
                        + "from cash_settlement s where s.wallet_id = t.wallet_id "
                        + "and s.transaction_id = t.id and s.reversed_at is null) "
                        + "order by t.id for update of t",
                (rs, row) -> (UUID) rs.getObject(1), walletId, request.type(),
                month.atDay(1), month.plusMonths(1).atDay(1));
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_BATCH",
                "Batch requires one selector and open items of one type in this wallet");
    }

    record Request(String type, List<UUID> ids, String month, UUID accountId,
                   LocalDate effectiveDate, List<Override> overrides) {
    }

    record Override(UUID id, UUID accountId, LocalDate effectiveDate) {
    }

    record Result(int count, List<UUID> ids,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalAmount) {
    }

    private record Selected(UUID id, String type, boolean cancelled) {
    }
}
