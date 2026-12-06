package br.com.carteira.budget;

import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets/{walletId}/category-exports")
class CategoryExportController {

    private final CategoryExportService exports;

    CategoryExportController(CategoryExportService exports) {
        this.exports = exports;
    }

    @PostMapping
    ResponseEntity<CategoryExportService.ExportView> create(Authentication authentication,
            @PathVariable UUID walletId, @RequestBody ExportRequest request) {
        var view = exports.create((UUID) authentication.getPrincipal(), walletId,
                request.categoryIds(), request.expiresInDays());
        return ResponseEntity.status(201).body(view);
    }

    @DeleteMapping("/{exportId}")
    ResponseEntity<Void> revoke(Authentication authentication, @PathVariable UUID walletId,
            @PathVariable UUID exportId) {
        exports.revoke((UUID) authentication.getPrincipal(), walletId, exportId);
        return ResponseEntity.noContent().build();
    }

    record ExportRequest(List<UUID> categoryIds, Integer expiresInDays) {
    }
}
