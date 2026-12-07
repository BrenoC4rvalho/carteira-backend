package br.com.carteira.overview;

import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/monthly-overview")
class MonthlyOverviewController {

    private final MonthlyOverviewService overview;

    MonthlyOverviewController(MonthlyOverviewService overview) {
        this.overview = overview;
    }

    @GetMapping
    MonthlyOverviewService.View get(Authentication authentication,
            @PathVariable UUID walletId, @RequestParam String month) {
        return overview.get((UUID) authentication.getPrincipal(), walletId, month);
    }

    @GetMapping("/items")
    MonthlyOverviewService.Page items(Authentication authentication,
            @PathVariable UUID walletId, @RequestParam String month,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return overview.items((UUID) authentication.getPrincipal(), walletId,
                month, page, size);
    }
}
