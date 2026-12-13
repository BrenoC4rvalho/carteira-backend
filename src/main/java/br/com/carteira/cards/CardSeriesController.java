package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.IdempotencyService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/cards/{cardId}/purchase-series")
class CardSeriesController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final CardSeriesService series;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    CardSeriesController(CardSeriesService series, IdempotencyService idempotency,
            WalletAccess access) {
        this.series = series;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID cardId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CardSeriesService.Input input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CREATE_CARD_SERIES", key,
                cardId + ":" + (input.installments() == null ? json(new LegacyCanonicalInput(input.mode(), input.description(), input.amount(),
                        input.firstDate(), input.intervalUnit(), input.intervalCount(), input.count(),
                        input.untilDate(), input.goalCode(), input.categoryId(), null)) : json(input)), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(series.create(actor, walletId, cardId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    private record LegacyCanonicalInput(String mode, String description, BigDecimal amount, LocalDate firstDate,
            String intervalUnit, Integer intervalCount, Integer count, LocalDate untilDate, String goalCode,
            UUID categoryId, UUID subcategoryId) {
    }

    @GetMapping("/{seriesId}")
    CardSeriesService.View get(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID cardId, @PathVariable UUID seriesId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return series.get((UUID) authentication.getPrincipal(), walletId, cardId,
                seriesId, from, to);
    }

    @PostMapping("/{seriesId}/occurrences/{index}/confirm")
    ResponseEntity<String> confirm(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable UUID seriesId, @PathVariable int index,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CONFIRM_CARD_OCCURRENCE", key,
                cardId + ":" + seriesId + ":" + index, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(series.confirm(actor, walletId, cardId, seriesId, index))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @PatchMapping("/{seriesId}/occurrences/{index}")
    ResponseEntity<CardSeriesService.View> editOccurrence(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable UUID seriesId, @PathVariable int index,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody Map<String, Object> body) {
        var edit = parseEdit(body, CardSeriesService.OccurrenceEdit.class);
        var view = series.editOccurrence((UUID) authentication.getPrincipal(), walletId,
                cardId, seriesId, index, ifMatch, edit, body.containsKey("categoryId"));
        return ResponseEntity.ok().eTag(VersionGuard.etag(view.version())).body(view);
    }

    @PatchMapping("/{seriesId}/price-change")
    ResponseEntity<CardSeriesService.PriceChange> changePrice(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId, @PathVariable UUID seriesId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch, @RequestBody PriceRequest request) {
        var result = series.changePrice((UUID) authentication.getPrincipal(), walletId, cardId, seriesId,
                ifMatch, request.newAmount(), request.fromOccurrenceIndex(), request.effectiveFrom());
        return ResponseEntity.ok().eTag(VersionGuard.etag(result.version())).body(result);
    }

    record PriceRequest(BigDecimal newAmount, Integer fromOccurrenceIndex, LocalDate effectiveFrom) { }

    private static <T> T parseEdit(Map<String, Object> body, Class<T> type) {
        try {
            return JSON.convertValue(body, type);
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid edit field");
        }
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode card series", exception);
        }
    }
}
