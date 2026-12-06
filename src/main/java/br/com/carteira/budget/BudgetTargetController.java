package br.com.carteira.budget;

import java.util.List;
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
@RequestMapping("/api/v1/wallets/{walletId}/budget/targets")
class BudgetTargetController {

    private final BudgetTargetService service;

    BudgetTargetController(BudgetTargetService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<BudgetTargetService.View> get(Authentication authentication,
            @PathVariable UUID walletId) {
        var view = service.get((UUID) authentication.getPrincipal(), walletId);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view);
    }

    @PutMapping
    ResponseEntity<BudgetTargetService.View> replace(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody ReplaceRequest request) {
        var view = service.replace((UUID) authentication.getPrincipal(), walletId,
                request.targets(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view);
    }

    record ReplaceRequest(List<BudgetTargetService.Target> targets) {
    }
}
