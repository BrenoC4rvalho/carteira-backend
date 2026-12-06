package br.com.carteira.budget;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/categories")
class CategoryController {

    private final CategoryService categories;

    CategoryController(CategoryService categories) {
        this.categories = categories;
    }

    @GetMapping
    CategoryService.CategoryPage list(Authentication authentication, @PathVariable UUID walletId,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return categories.list((UUID) authentication.getPrincipal(), walletId,
                includeArchived, page, size);
    }

    @PostMapping
    ResponseEntity<CategoryService.CategoryView> create(Authentication authentication,
            @PathVariable UUID walletId, @RequestBody CategoryRequest request) {
        var category = categories.create((UUID) authentication.getPrincipal(), walletId,
                request.name());
        return ResponseEntity.status(201).eTag(Long.toString(category.version())).body(category);
    }

    record CategoryRequest(String name) {
    }
}
