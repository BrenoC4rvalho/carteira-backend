package br.com.carteira.wallets;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

    @PostMapping("/{walletId}/members")
    ResponseEntity<WalletService.MemberView> addMember(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody AddMemberRequest request) {
        return ResponseEntity.status(201).eTag(Long.toString(
                wallets.get((UUID) authentication.getPrincipal(), walletId).version() + 1))
                .body(wallets.addMember((UUID) authentication.getPrincipal(), walletId,
                        request.email(), ifMatch));
    }

    @GetMapping("/{walletId}/members")
    WalletService.MemberPage listMembers(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return wallets.listMembers((UUID) authentication.getPrincipal(), walletId, page, size);
    }

    @PostMapping("/{walletId}/ownership-transfers")
    ResponseEntity<WalletService.WalletView> transferOwnership(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody OwnershipTransferRequest request) {
        var wallet = wallets.transferOwnership((UUID) authentication.getPrincipal(), walletId,
                request.userId(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(wallet.version())).body(wallet);
    }

    @PatchMapping("/{walletId}")
    ResponseEntity<WalletService.WalletView> rename(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody RenameWalletRequest request) {
        var wallet = wallets.rename((UUID) authentication.getPrincipal(), walletId,
                request.name(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(wallet.version())).body(wallet);
    }

    @DeleteMapping("/{walletId}")
    ResponseEntity<Void> archive(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        wallets.archive((UUID) authentication.getPrincipal(), walletId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{walletId}/members/{userId}")
    ResponseEntity<Void> removeMember(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID userId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        wallets.removeMember((UUID) authentication.getPrincipal(), walletId, userId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    record CreateWalletRequest(@NotBlank String name, String zoneId) {
    }

    record AddMemberRequest(@NotBlank String email) {
    }

    record OwnershipTransferRequest(UUID userId) {
    }

    record RenameWalletRequest(@NotBlank String name) {
    }
}
