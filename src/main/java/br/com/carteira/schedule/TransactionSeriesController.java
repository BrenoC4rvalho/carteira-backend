package br.com.carteira.schedule;

import br.com.carteira.ApiException;
import br.com.carteira.IdempotencyService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.time.LocalDate;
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
@RequestMapping("/api/v1/wallets/{walletId}/transaction-series")
class TransactionSeriesController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final TransactionSeriesService series;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    TransactionSeriesController(TransactionSeriesService series,
            IdempotencyService idempotency, WalletAccess access) {
        this.series = series;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Request request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var input = new TransactionSeriesService.Input(request.mode(), request.type(),
                request.description(), request.totalAmount(), request.amount(), request.count(),
                request.firstDate(), request.intervalUnit(), request.intervalCount(),
                request.untilDate(), request.goalCode(), request.categoryId(), request.suggestedAccountId());
        var result = idempotency.execute(actor, walletId, "CREATE_TRANSACTION_SERIES", key,
                json(new LegacyCanonicalInput(input.mode(), input.type(), input.description(), input.totalAmount(),
                        input.amount(), input.count(), input.firstDate(), input.intervalUnit(), input.intervalCount(),
                        input.untilDate(), input.goalCode(), input.categoryId(), null, input.suggestedAccountId())), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(series.create(actor, walletId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @GetMapping("/{seriesId}")
    TransactionSeriesService.View get(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID seriesId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return series.get((UUID) authentication.getPrincipal(), walletId, seriesId, from, to);
    }

    @PatchMapping("/{seriesId}/occurrences/{index}")
    ResponseEntity<TransactionSeriesService.View> editOccurrence(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID seriesId,
            @PathVariable int index, @RequestHeader(value = "If-Match", required = false)
            String ifMatch, @RequestBody Map<String, Object> body) {
        var request = parseEdit(body, OccurrenceRequest.class);
        var result = series.editOccurrence((UUID) authentication.getPrincipal(), walletId,
                seriesId, index, ifMatch, new TransactionSeriesService.OccurrenceEdit(
                        request.scope(), request.action(), request.amount(),
                        request.plannedDate(), request.intervalUnit(),
                        request.intervalCount(), request.futureTotalAmount(), request.description(), request.goalCode(),
                        request.categoryId(), request.suggestedAccountId(), body.containsKey("categoryId")));
        return ResponseEntity.ok().eTag(VersionGuard.etag(result.version())).body(result);
    }

    @PatchMapping("/{seriesId}/price-change")
    ResponseEntity<TransactionSeriesService.PriceChange> changePrice(
            Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID seriesId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody PriceRequest request) {
        var result = series.changePrice((UUID) authentication.getPrincipal(), walletId,
                seriesId, ifMatch, request.newAmount(), request.fromOccurrenceIndex(),
                request.effectiveFrom());
        return ResponseEntity.ok().eTag(VersionGuard.etag(result.version())).body(result);
    }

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
            throw new IllegalStateException("Could not encode series", exception);
        }
    }

    record Request(String mode, String type, String description, BigDecimal totalAmount,
                   BigDecimal amount, Integer count, LocalDate firstDate, String intervalUnit,
                   Integer intervalCount, LocalDate untilDate, String goalCode, UUID categoryId,
                   UUID suggestedAccountId) {
    }

    private record LegacyCanonicalInput(String mode, String type, String description, BigDecimal totalAmount,
            BigDecimal amount, Integer count, LocalDate firstDate, String intervalUnit, Integer intervalCount,
            LocalDate untilDate, String goalCode, UUID categoryId, UUID subcategoryId, UUID suggestedAccountId) {
    }

    record OccurrenceRequest(String scope, String action, BigDecimal amount,
                             LocalDate plannedDate, String intervalUnit,
                             Integer intervalCount, BigDecimal futureTotalAmount, String description, String goalCode,
                             UUID categoryId, UUID suggestedAccountId) {
    }

    record PriceRequest(BigDecimal newAmount, Integer fromOccurrenceIndex,
                        LocalDate effectiveFrom) {
    }
}
