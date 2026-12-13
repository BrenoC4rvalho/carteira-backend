package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.IdempotencyService;
import br.com.carteira.VersionGuard;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.List;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/cards")
class CardController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final CardService cards;
    private final CardPurchaseService purchases;
    private final InvoiceService invoices;
    private final CardSeriesService series;
    private final IdempotencyService idempotency;
    private final WalletAccess access;

    CardController(CardService cards, CardPurchaseService purchases, InvoiceService invoices,
            CardSeriesService series,
            IdempotencyService idempotency,
            WalletAccess access) {
        this.cards = cards;
        this.purchases = purchases;
        this.invoices = invoices;
        this.series = series;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> create(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CardService.Input input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CREATE_CARD", key, json(input),
                () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(cards.create(actor, walletId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @GetMapping
    List<CardService.CardView> list(Authentication authentication,
            @PathVariable UUID walletId) {
        return cards.list((UUID) authentication.getPrincipal(), walletId);
    }

    @GetMapping("/{cardId}")
    CardService.CardDetail get(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID cardId) {
        return cards.getDetail((UUID) authentication.getPrincipal(), walletId, cardId);
    }

    @GetMapping("/{cardId}/configuration-preview")
    CardService.ConfigurationPreview preview(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @RequestParam Integer closingDay, @RequestParam Integer dueDay) {
        return cards.preview((UUID) authentication.getPrincipal(), walletId, cardId,
                closingDay, dueDay);
    }

    @PatchMapping("/{cardId}")
    ResponseEntity<CardService.CardView> change(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody CardService.Change input) {
        var result = cards.change((UUID) authentication.getPrincipal(), walletId,
                cardId, ifMatch, input);
        return ResponseEntity.ok().eTag(VersionGuard.etag(result.version())).body(result);
    }

    @PostMapping("/{cardId}/purchases")
    ResponseEntity<String> createPurchase(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CardPurchaseService.Input input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CREATE_CARD_PURCHASE", key,
                cardId + ":" + (input.recurring() == null && input.mode() == null
                        ? json(new LegacyPurchaseInput(input.description(), input.amount(), input.purchaseDate(),
                                input.goalCode(), input.categoryId(), null, input.installments(), input.targetClosingMonth()))
                        : json(input)), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(purchases.create(actor, walletId, cardId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    private record LegacyPurchaseInput(String description, BigDecimal amount, LocalDate purchaseDate,
            String goalCode, UUID categoryId, UUID subcategoryId, Integer installments, String targetClosingMonth) {
    }

    @PostMapping("/{cardId}/purchases/{purchaseId}/move-invoice")
    ResponseEntity<String> movePurchase(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable UUID purchaseId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody CardPurchaseService.MoveInput input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "MOVE_CARD_PURCHASE", key,
                cardId + ":" + purchaseId + ":" + json(input), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(purchases.move(actor, walletId, cardId, purchaseId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @PostMapping("/{cardId}/purchases/{forecastId}/confirm")
    ResponseEntity<String> confirmForecast(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable String forecastId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CONFIRM_CARD_FORECAST", key,
                cardId + ":" + forecastId, () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(series.confirmForecast(actor, walletId, cardId, forecastId))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @PatchMapping("/{cardId}/purchases/{purchaseId}")
    ResponseEntity<CardPurchaseService.Purchase> changePurchase(
            Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID cardId, @PathVariable UUID purchaseId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody Map<String, Object> body) {
        var input = parseEdit(body, CardPurchaseService.ChangeInput.class);
        var purchase = purchases.change((UUID) authentication.getPrincipal(), walletId,
                cardId, purchaseId, ifMatch, input, body.containsKey("categoryId"));
        return ResponseEntity.ok().eTag(VersionGuard.etag(purchase.version())).body(purchase);
    }

    @DeleteMapping("/{cardId}/purchases/{purchaseId}")
    ResponseEntity<Void> cancelPurchase(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable UUID purchaseId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        purchases.cancel((UUID) authentication.getPrincipal(), walletId, cardId,
                purchaseId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{cardId}/invoices")
    List<InvoiceService.InvoiceSummary> invoices(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId) {
        return invoices.list((UUID) authentication.getPrincipal(), walletId, cardId);
    }

    @GetMapping("/{cardId}/invoices/{closingMonth}")
    InvoiceService.InvoiceDetail invoice(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable String closingMonth) {
        return invoices.get((UUID) authentication.getPrincipal(), walletId, cardId,
                closingMonth);
    }

    @GetMapping("/{cardId}/invoices/{closingMonth}/recurring-occurrences")
    List<CardSeriesService.InvoiceOccurrence> recurringInvoiceOccurrences(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId, @PathVariable String closingMonth) {
        return series.invoiceOccurrences((UUID) authentication.getPrincipal(), walletId, cardId, closingMonth);
    }

    @PostMapping("/{cardId}/invoices/{closingMonth}/payments")
    ResponseEntity<String> payInvoice(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable String closingMonth,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody InvoiceService.PaymentInput input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "PAY_CARD_INVOICE", key,
                cardId + ":" + closingMonth + ":" + json(input), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(201,
                        json(invoices.pay(actor, walletId, cardId, closingMonth, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
    }

    @PostMapping("/{cardId}/invoices/{closingMonth}/payments/{paymentId}/reverse")
    ResponseEntity<String> reversePayment(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID cardId,
            @PathVariable String closingMonth, @PathVariable UUID paymentId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody InvoiceService.ReverseInput input) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "REVERSE_CARD_PAYMENT", key,
                cardId + ":" + closingMonth + ":" + paymentId + ":" + json(input), () -> {
                    access.requireMember(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(invoices.reverse(actor, walletId, cardId, closingMonth,
                                paymentId, input))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(result.body());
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
            throw new IllegalStateException("Could not encode card", exception);
        }
    }
}
