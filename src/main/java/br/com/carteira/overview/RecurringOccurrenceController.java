package br.com.carteira.overview;

import br.com.carteira.ApiException;
import br.com.carteira.IdempotencyService;
import br.com.carteira.transactions.RecurringCashConfirmation;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import br.com.carteira.cards.MonthlyCardProjection;
import br.com.carteira.cards.CardSeriesService;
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
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final WalletAccess access;
    private final MonthlySeriesProjection cash;
    private final MonthlyCardProjection cards;
    private final CardSeriesService cardSeries;
    private final RecurringCashConfirmation confirmations;
    private final IdempotencyService idempotency;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    RecurringOccurrenceController(WalletAccess access, MonthlySeriesProjection cash, MonthlyCardProjection cards,
            RecurringCashConfirmation confirmations, CardSeriesService cardSeries, IdempotencyService idempotency, JdbcTemplate jdbc, Clock clock) {
        this.access = access;
        this.cash = cash;
        this.cards = cards;
        this.cardSeries = cardSeries;
        this.confirmations = confirmations;
        this.idempotency = idempotency;
        this.jdbc = jdbc;
        this.clock = clock;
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
    @PostMapping("/confirmations")
    ResponseEntity<String> confirm(Authentication authentication, @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody ConfirmationRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "RECURRING_CONFIRM", key, json(request), () -> {
            access.requireMember(actor, walletId);
            access.requireActive(walletId);
        }, () -> new IdempotencyService.Result(200, json(confirmSelection(actor, walletId, request))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON).body(result.body());
    }

    private ConfirmationResult confirmSelection(UUID actor, UUID walletId, ConfirmationRequest request) {
        YearMonth month;
        try {
            month = YearMonth.parse(request.month());
        } catch (RuntimeException exception) {
            throw invalid();
        }
        if ((!"CASH".equals(request.origin()) && !"CARD".equals(request.origin()))
                || request.items() == null
                || (request.closingMonth() == null && request.items().isEmpty())
                || request.items().size() > 100
                || request.items().stream().anyMatch(item -> item == null || item.seriesId() == null
                        || item.occurrenceIndex() < 1 || "CARD".equals(request.origin()) && item.cardId() == null)) {
            throw invalid();
        }
        List<Item> requested = new ArrayList<>(request.items());
        if ("CARD".equals(request.origin()) && request.closingMonth() != null) {
            if (request.cardId() == null) throw invalid();
            YearMonth closing;
            try { closing = YearMonth.parse(request.closingMonth()); }
            catch (RuntimeException exception) { throw invalid(); }
            access.requireMember(actor, walletId);
            requested = cardSeries.invoiceOccurrences(actor, walletId, request.cardId(), closing.toString()).stream()
                    .filter(found -> "PREDICTED".equals(found.status()))
                    .map(found -> new Item(found.seriesId(), found.occurrenceIndex(), request.cardId(), null, null))
                    .distinct().toList();
            if (requested.isEmpty()) return new ConfirmationResult(0, BigDecimal.ZERO, List.of());
        }
        List<Item> ordered = new ArrayList<>(requested);
        ordered.sort(Comparator.comparing(Item::seriesId).thenComparingInt(Item::occurrenceIndex));
        if (ordered.stream().map(item -> item.seriesId() + ":" + item.occurrenceIndex()).distinct().count()
                != ordered.size()) {
            throw invalid();
        }
        if ("CARD".equals(request.origin())) {
            List<UUID> cardIds = ordered.stream().map(Item::cardId).distinct().sorted().toList();
            jdbc.query("select id from payment_card where wallet_id = ? and id = any(?) order by id for update",
                    (rs, row) -> (UUID) rs.getObject(1), walletId, cardIds.toArray(UUID[]::new));
        }
        String table = "CARD".equals(request.origin()) ? "card_purchase_series" : "transaction_series";
        UUID[] seriesIds = ordered.stream().map(Item::seriesId).distinct().toArray(UUID[]::new);
        jdbc.query("select id from " + table + " where wallet_id = ? and id = any(?) order by id for update",
                (rs, row) -> (UUID) rs.getObject(1), walletId, seriesIds);
        var cashItems = "CASH".equals(request.origin()) ? cash.occurrences(actor, walletId, month) : List.<MonthlySeriesProjection.Occurrence>of();
        var cardItems = "CARD".equals(request.origin()) && request.closingMonth() == null ? cards.occurrences(actor, walletId, month, null)
                : List.<MonthlyCardProjection.RecurringOccurrence>of();
        for (Item item : ordered) {
            boolean eligible;
            if ("CARD".equals(request.origin()) && request.closingMonth() != null) {
                eligible = true; // invoiceOccurrences supplied only pending origins from this exact invoice.
            } else if ("CASH".equals(request.origin())) {
                eligible = cashItems.stream().anyMatch(found -> found.seriesId().equals(item.seriesId())
                        && found.occurrenceIndex() == item.occurrenceIndex() && found.state().equals("TO_CONFIRM"));
            } else {
                eligible = cardItems.stream().anyMatch(found -> found.seriesId().equals(item.seriesId())
                        && found.occurrenceIndex() == item.occurrenceIndex() && found.cardId().equals(item.cardId())
                        && found.state().equals("TO_CONFIRM"));
            }
            if (!eligible) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OCCURRENCE_UNAVAILABLE",
                        "Selected occurrence is unavailable: " + item.seriesId() + ":" + item.occurrenceIndex());
            }
        }
        List<ConfirmedItem> confirmed = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Item item : ordered) {
            if ("CASH".equals(request.origin())) {
                LocalDate date = item.effectiveDate() == null ? request.effectiveDate() : item.effectiveDate();
                if (date == null) {
                    String zone = jdbc.queryForObject("select zone_id from wallet where id = ?", String.class, walletId);
                    date = LocalDate.now(clock.withZone(ZoneId.of(zone)));
                }
                UUID account = item.accountId() == null ? request.accountId() : item.accountId();
                var result = confirmations.confirm(actor, walletId, month, item.seriesId(), item.occurrenceIndex(), account, date);
                confirmed.add(new ConfirmedItem(item.seriesId(), item.occurrenceIndex(), result.transactionId(), result.amount(), "CONFIRMED"));
                total = total.add(result.amount());
            } else {
                var result = cards.confirm(actor, walletId, item.cardId(), item.seriesId(), item.occurrenceIndex());
                confirmed.add(new ConfirmedItem(item.seriesId(), item.occurrenceIndex(), result.purchaseId(), result.amount(), "CONFIRMED"));
                total = total.add(result.amount());
            }
        }
        return new ConfirmationResult(confirmed.size(), total, confirmed);
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SELECTION", "Invalid occurrence selection");
    }

    private String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    record Item(UUID seriesId, int occurrenceIndex, UUID cardId, UUID accountId, LocalDate effectiveDate) { }
    record ConfirmationRequest(String month, String origin, UUID accountId, LocalDate effectiveDate, List<Item> items,
                               UUID cardId, String closingMonth) { }
    record ConfirmedItem(UUID seriesId, int occurrenceIndex, UUID resultId,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal amount, String state) { }
    record ConfirmationResult(int count, @JsonFormat(shape = JsonFormat.Shape.STRING) BigDecimal totalAmount,
                              List<ConfirmedItem> items) { }
}
