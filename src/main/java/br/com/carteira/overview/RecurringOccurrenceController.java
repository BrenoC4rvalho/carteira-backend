package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.cards.MonthlyCardProjection;
import br.com.carteira.schedule.MonthlySeriesProjection;
import br.com.carteira.wallets.WalletAccess;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/recurring-occurrences")
class RecurringOccurrenceController {
    private final WalletAccess access;
    private final MonthlySeriesProjection cash;
    private final MonthlyCardProjection cards;

    RecurringOccurrenceController(WalletAccess access, MonthlySeriesProjection cash, MonthlyCardProjection cards) {
        this.access = access;
        this.cash = cash;
        this.cards = cards;
    }

    @GetMapping
    List<?> list(Authentication authentication, @PathVariable UUID walletId, @RequestParam String month,
            @RequestParam String origin, @RequestParam(required = false) UUID cardId) {
        UUID actor = (UUID) authentication.getPrincipal();
        access.requireMember(actor, walletId);
        YearMonth selected;
        try {
            selected = YearMonth.parse(month);
        } catch (DateTimeParseException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MONTH", "Month must use YYYY-MM");
        }
        if ("CASH".equals(origin) && cardId == null) {
            return cash.occurrences(actor, walletId, selected);
        }
        if ("CARD".equals(origin)) {
            return cards.occurrences(actor, walletId, selected, cardId);
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORIGIN", "Choose CASH or CARD");
    }
}
