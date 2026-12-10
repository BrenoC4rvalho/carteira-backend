package br.com.carteira.accounts;

import br.com.carteira.IdempotencyService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/transfers")
class TransferController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private final TransferService transfers;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    TransferController(TransferService transfers, IdempotencyService idempotency,
            WalletAccess access) {
        this.transfers = transfers;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CreateRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        String canonical = json(new Object[]{request.sourceAccountId(),
                request.destinationAccountId(), request.amount() == null ? null
                        : request.amount().stripTrailingZeros().toPlainString(),
                request.effectiveDate(), request.description()});
        var result = idempotency.execute(actor, walletId, "TRANSFER_CREATE", key,
                canonical, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(transfers.create(actor, walletId, request.sourceAccountId(),
                                request.destinationAccountId(), request.amount(),
                                request.effectiveDate(), request.description()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @GetMapping
    TransferService.TransferPage list(Authentication authentication, @PathVariable UUID walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return transfers.list((UUID) authentication.getPrincipal(), walletId, page, size);
    }

    @PatchMapping("/{transferId}")
    TransferService.TransferView edit(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID transferId, @RequestBody EditRequest request) {
        return transfers.edit((UUID) authentication.getPrincipal(), walletId, transferId,
                request.sourceAccountId(), request.destinationAccountId(), request.amount(), request.description());
    }

    @PostMapping("/{transferId}/reverse")
    ResponseEntity<String> reverse(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID transferId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody ReverseRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "TRANSFER_REVERSE", key,
                transferId + "|" + request.effectiveDate(), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(transfers.reverse(actor, walletId, transferId,
                                request.effectiveDate()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode transfer response", exception);
        }
    }

    record CreateRequest(UUID sourceAccountId, UUID destinationAccountId,
                         BigDecimal amount, LocalDate effectiveDate, String description) {
    }

    record EditRequest(UUID sourceAccountId, UUID destinationAccountId, BigDecimal amount, String description) {
    }

    record ReverseRequest(LocalDate effectiveDate) {
    }
}
