package br.com.carteira.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final IdentityService identity;

    AuthController(IdentityService identity) {
        this.identity = identity;
    }

    @GetMapping("/csrf")
    ResponseEntity<CsrfResponse> csrf(HttpServletRequest request) {
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new CsrfResponse(token.getToken()));
    }

    @PostMapping("/register")
    ResponseEntity<IdentityService.Registration> register(
            @Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(201).body(identity.register(request.email(), request.password()));
    }

    record CsrfResponse(String token) {
    }

    record RegisterRequest(@NotBlank String email, @NotBlank String password) {
    }
}
