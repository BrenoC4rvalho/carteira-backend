package br.com.carteira.accounts;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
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

    BankAccountController(BankAccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    ResponseEntity<BankAccountService.AccountView> create(Authentication authentication,
            @PathVariable UUID walletId, @RequestBody CreateRequest request) {
        var account = accounts.create((UUID) authentication.getPrincipal(), walletId,
                request.name(), request.openingBalance(), request.openingDate(),
                request.confirmOpening());
        return ResponseEntity.status(201).eTag(Long.toString(account.version())).body(account);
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
                accountId, request.name(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(account.version())).body(account);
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
                         LocalDate openingDate, boolean confirmOpening) {
    }

    record RenameRequest(String name) {
    }
}
