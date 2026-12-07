package br.com.carteira.transactions;

import br.com.carteira.IdempotencyService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/transactions/batch-settlements")
class BatchSettlementController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private final BatchSettlementService batches;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    BatchSettlementController(BatchSettlementService batches, IdempotencyService idempotency,
            WalletAccess access) {
        this.batches = batches;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> settle(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Request request) {
        UUID actor = (UUID) authentication.getPrincipal();
        List<BatchSettlementService.Override> overrides = request.overrides() == null
                ? null : request.overrides().stream()
                        .map(item -> item == null ? null
                                : new BatchSettlementService.Override(item.id(),
                                        item.accountId(), item.effectiveDate())).toList();
        var input = new BatchSettlementService.Request(request.type(), request.ids(),
                request.month(),
                request.accountId(), request.effectiveDate(), overrides);
        String canonical = json(input);
        var result = idempotency.execute(actor, walletId, "BATCH_SETTLE", key,
                canonical, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(batches.settle(actor, walletId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode batch response", exception);
        }
    }

    record Request(String type, List<UUID> ids, String month, UUID accountId,
                   LocalDate effectiveDate, List<OverrideRequest> overrides) {
    }

    record OverrideRequest(UUID id, UUID accountId, LocalDate effectiveDate) {
    }
}
