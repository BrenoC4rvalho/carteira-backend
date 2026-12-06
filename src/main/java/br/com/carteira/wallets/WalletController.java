package br.com.carteira.wallets;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets")
class WalletController {

    private final WalletService wallets;

    WalletController(WalletService wallets) {
        this.wallets = wallets;
    }

    @PostMapping
    ResponseEntity<WalletService.WalletView> create(Authentication authentication,
            @Valid @RequestBody CreateWalletRequest request) {
        var wallet = wallets.create((UUID) authentication.getPrincipal(),
                request.name(), request.zoneId());
        return ResponseEntity.status(201).eTag(Long.toString(wallet.version())).body(wallet);
    }

    @GetMapping
    WalletService.WalletPage list(Authentication authentication,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return wallets.list((UUID) authentication.getPrincipal(), includeArchived, page, size);
    }

    @GetMapping("/{walletId}")
    ResponseEntity<WalletService.WalletView> get(Authentication authentication,
            @PathVariable UUID walletId) {
        var wallet = wallets.get((UUID) authentication.getPrincipal(), walletId);
        return ResponseEntity.ok().eTag(Long.toString(wallet.version())).body(wallet);
    }

    record CreateWalletRequest(@NotBlank String name, String zoneId) {
    }
}
