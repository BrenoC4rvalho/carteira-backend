package br.com.carteira.budget;

import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/category-imports")
class CategoryImportController {

    private final CategoryImportService imports;

    CategoryImportController(CategoryImportService imports) {
        this.imports = imports;
    }

    @PostMapping
    CategoryImportService.ImportView importNames(Authentication authentication,
            @PathVariable UUID walletId, @RequestBody ImportRequest request) {
        return imports.importNames((UUID) authentication.getPrincipal(), walletId,
                request.token());
    }

    record ImportRequest(String token) {
    }
}
