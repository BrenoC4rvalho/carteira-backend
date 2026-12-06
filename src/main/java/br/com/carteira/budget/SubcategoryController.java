package br.com.carteira.budget;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/categories/{categoryId}/subcategories")
class SubcategoryController {

    private final SubcategoryService subcategories;

    SubcategoryController(SubcategoryService subcategories) {
        this.subcategories = subcategories;
    }

    @GetMapping
    SubcategoryService.Page list(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID categoryId,
            @RequestParam(defaultValue = "false") boolean includeArchived,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return subcategories.list((UUID) authentication.getPrincipal(), walletId,
                categoryId, includeArchived, page, size);
    }

    @PostMapping
    ResponseEntity<SubcategoryService.View> create(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID categoryId,
            @RequestBody Request request) {
        var view = subcategories.create((UUID) authentication.getPrincipal(), walletId,
                categoryId, request.name());
        return ResponseEntity.status(201).eTag(Long.toString(view.version())).body(view);
    }

    @PatchMapping("/{subcategoryId}")
    ResponseEntity<SubcategoryService.View> rename(Authentication authentication,
            @PathVariable UUID walletId, @PathVariable UUID categoryId,
            @PathVariable UUID subcategoryId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody Request request) {
        var view = subcategories.rename((UUID) authentication.getPrincipal(), walletId,
                categoryId, subcategoryId, request.name(), ifMatch);
        return ResponseEntity.ok().eTag(Long.toString(view.version())).body(view);
    }

    @DeleteMapping("/{subcategoryId}")
    ResponseEntity<Void> archive(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID categoryId, @PathVariable UUID subcategoryId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        subcategories.archive((UUID) authentication.getPrincipal(), walletId,
                categoryId, subcategoryId, ifMatch);
        return ResponseEntity.noContent().build();
    }

    record Request(String name) {
    }
}
