package br.com.carteira.transactions;

import br.com.carteira.IdempotencyService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/transactions")
class CashTransactionController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final ObjectMapper ISO_JSON = JSON.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final CashTransactionService transactions;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    CashTransactionController(CashTransactionService transactions,
            IdempotencyService idempotency, WalletAccess access) {
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CreateRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var input = new CashTransactionService.Input(request.description(), request.type(),
                request.amount(), request.plannedDate(), request.suggestedAccountId(),
                request.goalCode(), request.categoryId(),
                request.initialSettlement() == null ? null
                        : new CashTransactionService.InitialSettlement(
                                request.initialSettlement().accountId(),
                                request.initialSettlement().amount(),
                                request.initialSettlement().effectiveDate()));
        String canonical = json(new Object[]{request.description() == null ? null
                : request.description().trim(), request.type(), request.amount() == null ? null
                : request.amount().stripTrailingZeros().toPlainString(),
                request.plannedDate(), request.suggestedAccountId(), request.goalCode(),
                request.categoryId(), null,
                request.initialSettlement()});
        var result = idempotency.execute(actor, walletId, "TRANSACTION_CREATE", key,
                canonical, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(transactions.create(actor, walletId, input))));
        return ResponseEntity.status(result.status()).eTag("0")
                .contentType(MediaType.APPLICATION_JSON).body(withoutLegacySubcategory(result.body()));
    }

    @GetMapping
    CashTransactionService.Page list(Authentication authentication, @PathVariable UUID walletId,
            @RequestParam(required = false) LocalDate plannedFrom,
            @RequestParam(required = false) LocalDate plannedTo,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID suggestedAccountId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return transactions.list((UUID) authentication.getPrincipal(), walletId,
                plannedFrom, plannedTo, type, status, suggestedAccountId, page, size);
    }

    @GetMapping("/{transactionId}")
    ResponseEntity<CashTransactionService.View> get(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID transactionId) {
        var view = transactions.get((UUID) authentication.getPrincipal(), walletId,
                transactionId);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view);
    }

    @PatchMapping("/{transactionId}")
    ResponseEntity<CashTransactionService.View> edit(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID transactionId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody Map<String, Object> changes) {
        var view = transactions.edit((UUID) authentication.getPrincipal(), walletId,
                transactionId, changes, ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view);
    }

    @DeleteMapping("/{transactionId}")
    ResponseEntity<Void> cancel(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID transactionId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody CancelRequest request) {
        transactions.cancel((UUID) authentication.getPrincipal(), walletId,
                transactionId, request.effectiveDate(), ifMatch);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{transactionId}/reverse")
    ResponseEntity<String> reverseTransaction(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID transactionId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody TransactionReverseRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "TRANSACTION_REVERSE:" + transactionId, key,
                json(new Object[]{transactionId, request.reversalDate()}), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        reversalJson(transactions.reverseTransaction(actor, walletId, transactionId, request.reversalDate()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(withoutLegacySubcategory(normalizeLegacyReversalDate(result.body())));
    }

    @PostMapping("/{transactionId}/settlements")
    ResponseEntity<String> settle(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID transactionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody SettlementRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        String canonical = json(new Object[]{transactionId, request.accountId(),
                request.amount() == null ? null
                        : request.amount().stripTrailingZeros().toPlainString(),
                request.effectiveDate()});
        var result = idempotency.execute(actor, walletId,
                "TRANSACTION_SETTLE:" + transactionId, key, canonical, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(transactions.settle(actor, walletId, transactionId,
                                request.accountId(), request.amount(),
                                request.effectiveDate()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @PostMapping("/{transactionId}/settlements/{settlementId}/reverse")
    ResponseEntity<String> reverseSettlement(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID transactionId,
            @PathVariable UUID settlementId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody ReverseRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId,
                "SETTLEMENT_REVERSE:" + settlementId, key,
                transactionId + "|" + request.effectiveDate(), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(transactions.reverse(actor, walletId, transactionId,
                                settlementId, request.effectiveDate()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode transaction response", exception);
        }
    }

    private static String reversalJson(Object value) {
        try {
            return ISO_JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode reversal response", exception);
        }
    }

    private static String withoutLegacySubcategory(String body) {
        try {
            var root = JSON.readTree(body);
            if (root instanceof ObjectNode object && object.has("subcategoryId")) {
                object.remove("subcategoryId");
                return JSON.writeValueAsString(object);
            }
            return body;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not decode transaction response", exception);
        }
    }

    private static String normalizeLegacyReversalDate(String body) {
        try {
            var root = JSON.readTree(body);
            var date = root.path("plannedDate");
            if (root instanceof ObjectNode object && date.isArray() && date.size() == 3) {
                object.put("plannedDate", LocalDate.of(date.get(0).intValue(), date.get(1).intValue(),
                        date.get(2).intValue()).toString());
                return JSON.writeValueAsString(object);
            }
            return body;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not decode reversal response", exception);
        }
    }

    record CreateRequest(String description, String type, BigDecimal amount,
                         LocalDate plannedDate, UUID suggestedAccountId, String goalCode,
                         UUID categoryId,
                         InitialSettlementRequest initialSettlement) {
    }

    record InitialSettlementRequest(UUID accountId, BigDecimal amount,
                                    LocalDate effectiveDate) {
    }

    record SettlementRequest(UUID accountId, BigDecimal amount, LocalDate effectiveDate) {
    }

    record TransactionReverseRequest(LocalDate reversalDate) {
    }

    record ReverseRequest(LocalDate effectiveDate) {
    }

    record CancelRequest(LocalDate effectiveDate) {
    }
}
