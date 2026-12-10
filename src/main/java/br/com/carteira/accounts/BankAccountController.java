package br.com.carteira.accounts;

import br.com.carteira.IdempotencyService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/bank-accounts")
class BankAccountController {

    private final BankAccountService accounts;
    private final IdempotencyService idempotency;
    private final WalletAccess access;
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    BankAccountController(BankAccountService accounts, IdempotencyService idempotency,
            WalletAccess access) {
        this.accounts = accounts;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CreateRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        String canonical = json(new Object[]{request.name() == null ? null : request.name().trim(),
                request.openingBalance() == null ? null
                        : request.openingBalance().stripTrailingZeros().toPlainString(),
                request.openingDate(), request.confirmOpening(), request.accountType()});
        var result = idempotency.execute(actor, walletId, "ACCOUNT_CREATE", key,
                canonical, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> {
                    var account = accounts.create(actor, walletId, request.name(),
                            request.openingBalance(), request.openingDate(),
                            request.confirmOpening(), request.accountType());
                    return new IdempotencyService.Result(201, json(account));
                });
        return ResponseEntity.status(result.status()).eTag("0")
                .contentType(MediaType.APPLICATION_JSON).body(result.body());
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode account response", exception);
        }
    }

    @GetMapping
    BankAccountService.AccountPage list(Authentication authentication, @PathVariable UUID walletId,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return accounts.list((UUID) authentication.getPrincipal(), walletId,
                includeArchived, page, size);
    }

    @GetMapping("/{accountId}")
    ResponseEntity<BankAccountService.AccountView> get(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID accountId) {
        var account = accounts.get((UUID) authentication.getPrincipal(), walletId, accountId);
        return ResponseEntity.ok().eTag(Long.toString(account.version())).body(account);
    }

    @GetMapping("/{accountId}/entries")
    BankAccountService.EntryPage entries(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID accountId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return accounts.entries((UUID) authentication.getPrincipal(), walletId, accountId,
                from, to, page, size);
    }

    @PatchMapping("/{accountId}")
    ResponseEntity<BankAccountService.AccountView> rename(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID accountId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody RenameRequest request) {
        var account = accounts.rename((UUID) authentication.getPrincipal(), walletId,
                accountId, request.name(), request.accountType(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(account.version())).body(account);
    }

    @PostMapping("/{accountId}/balance-adjustments")
    ResponseEntity<String> adjustBalance(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID accountId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody AdjustmentRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        String canonical = json(new Object[]{accountId, request.desiredBalance(), request.reason(), ifMatch});
        var result = idempotency.execute(actor, walletId, "ACCOUNT_ADJUST", key, canonical, () -> {
            access.requireMember(actor, walletId);
            access.requireActive(walletId);
        }, () -> new IdempotencyService.Result(200, json(accounts.adjustBalance(actor, walletId,
                accountId, request.desiredBalance(), request.reason(), ifMatch))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON).body(result.body());
    }

    @DeleteMapping("/{accountId}")
    ResponseEntity<Void> archive(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID accountId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        accounts.archive((UUID) authentication.getPrincipal(), walletId, accountId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{accountId}/reactivate")
    ResponseEntity<BankAccountService.AccountView> reactivate(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID accountId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        var account = accounts.reactivate((UUID) authentication.getPrincipal(), walletId,
                accountId, ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(account.version())).body(account);
    }

    record CreateRequest(String name, BigDecimal openingBalance,
                         LocalDate openingDate, boolean confirmOpening, String accountType) {
    }

    record AdjustmentRequest(BigDecimal desiredBalance, String reason) {
    }

    record RenameRequest(String name, String accountType) {
    }
}
