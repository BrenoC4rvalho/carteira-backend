package br.com.carteira.cards;

import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/card-preference")
class CardPreferenceController {

    private final CardPreferenceService preferences;

    CardPreferenceController(CardPreferenceService preferences) {
        this.preferences = preferences;
    }

    @GetMapping
    CardPreferenceService.Preference get(Authentication authentication, @PathVariable UUID walletId) {
        return preferences.get((UUID) authentication.getPrincipal(), walletId);
    }

    @PutMapping
    CardPreferenceService.Preference set(Authentication authentication, @PathVariable UUID walletId,
            @Valid @RequestBody SetPreference request) {
        return preferences.set((UUID) authentication.getPrincipal(), walletId, request.cardId());
    }

    @DeleteMapping
    ResponseEntity<Void> clear(Authentication authentication, @PathVariable UUID walletId) {
        preferences.clear((UUID) authentication.getPrincipal(), walletId);
        return ResponseEntity.noContent().build();
    }

    record SetPreference(@NotNull UUID cardId) { }
}
