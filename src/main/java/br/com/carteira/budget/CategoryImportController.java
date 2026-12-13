package br.com.carteira.budget;

import br.com.carteira.IdempotencyService;
import br.com.carteira.wallets.WalletAccess;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/category-imports")
class CategoryImportController {

    private final CategoryImportService imports;
    private final IdempotencyService idempotency;
    private final WalletAccess access;
    private static final ObjectMapper JSON = new ObjectMapper();

    CategoryImportController(CategoryImportService imports, IdempotencyService idempotency,
            WalletAccess access) {
        this.imports = imports;
        this.idempotency = idempotency;
        this.access = access;
    }

    @PostMapping
    ResponseEntity<String> importNames(Authentication authentication,
            @PathVariable UUID walletId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody ImportRequest request) {
        UUID actor = (UUID) authentication.getPrincipal();
        var result = idempotency.execute(actor, walletId, "CATEGORY_IMPORT", key,
                request.token() == null ? "" : request.token().trim(), () -> {
                    access.requireOwner(actor, walletId);
                    access.requireActive(walletId);
                }, () -> new IdempotencyService.Result(200,
                        json(imports.importNames(actor, walletId, request.token()))));
        return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON)
                .body(withoutLegacySubcategories(result.body()));
    }

    private static String withoutLegacySubcategories(String body) {
        try {
            var node = JSON.readTree(body);
            if (node instanceof ObjectNode object && object.has("subcategories")) {
                object.remove("subcategories");
                return JSON.writeValueAsString(object);
            }
            return body;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not decode import response", exception);
        }
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not encode import response", exception);
        }
    }

    record ImportRequest(String token) {
    }
}
