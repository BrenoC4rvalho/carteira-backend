package br.com.carteira.overview;

import br.com.carteira.VersionGuard;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/budget/months/{month}")
class MonthlyBudgetController {
    private final MonthlyBudgetService service;

    MonthlyBudgetController(MonthlyBudgetService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<MonthlyBudgetService.View> get(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable String month) {
        var view = service.get((UUID) authentication.getPrincipal(), walletId, month);
        return ResponseEntity.ok().eTag(VersionGuard.etag(view.version())).body(view);
    }

    @PutMapping
    ResponseEntity<MonthlyBudgetService.View> put(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable String month, @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody MonthlyBudgetService.Input input) {
        var view = service.put((UUID) authentication.getPrincipal(), walletId, month, ifMatch, input);
        return ResponseEntity.ok().eTag(VersionGuard.etag(view.version())).body(view);
    }
}
