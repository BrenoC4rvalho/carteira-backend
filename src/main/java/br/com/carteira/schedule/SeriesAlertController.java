package br.com.carteira.schedule;

import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/alerts")
class SeriesAlertController {

    private final SeriesAlertService alerts;

    SeriesAlertController(SeriesAlertService alerts) {
        this.alerts = alerts;
    }

    @GetMapping
    List<SeriesAlertService.Alert> list(Authentication authentication,
            @PathVariable UUID walletId) {
        return alerts.active((UUID) authentication.getPrincipal(), walletId);
    }
}
