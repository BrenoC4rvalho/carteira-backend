package br.com.carteira.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final IdentityService identity;
    private final SessionService sessions;
    private final boolean secureCookies;

    AuthController(IdentityService identity, SessionService sessions,
            @Value("${app.auth.secure-cookies:false}") boolean secureCookies) {
        this.identity = identity;
        this.sessions = sessions;
        this.secureCookies = secureCookies;
    }

    @GetMapping("/csrf")
    ResponseEntity<Void> csrf(HttpServletRequest request) {
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        token.getToken();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/register")
    ResponseEntity<IdentityService.Registration> register(
            @Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(201).body(identity.register(request.name(), request.email(), request.password()));
    }

    @PostMapping("/login")
    ResponseEntity<SessionService.UserProfile> login(@Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {
        var result = sessions.login(request.email(), request.password(),
                httpRequest.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Set-Cookie", cookie("ACCESS_TOKEN", result.access(), "/api/v1",
                                Duration.ofMinutes(15)).toString(),
                        cookie("REFRESH_TOKEN", result.refresh(), "/api/v1/auth",
                                Duration.ofDays(14)).toString(),
                        ResponseCookie.from("XSRF-TOKEN", "").path("/")
                                .maxAge(Duration.ZERO).sameSite("Lax").build().toString())
                .body(sessions.profile(result.id()));
    }

    @PostMapping("/refresh")
    ResponseEntity<SessionService.UserProfile> refresh(
            @CookieValue(value = "REFRESH_TOKEN", required = false) String token) {
        var result = sessions.refresh(token);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Set-Cookie", cookie("ACCESS_TOKEN", result.access(), "/api/v1",
                                Duration.ofMinutes(15)).toString(),
                        cookie("REFRESH_TOKEN", result.refresh(), "/api/v1/auth",
                                Duration.ofDays(14)).toString())
                .body(sessions.profile(result.id()));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(
            @CookieValue(value = "REFRESH_TOKEN", required = false) String token) {
        sessions.logout(token);
        return ResponseEntity.noContent()
                .header("Set-Cookie", cookie("ACCESS_TOKEN", "", "/api/v1",
                                Duration.ZERO).toString(),
                        cookie("REFRESH_TOKEN", "", "/api/v1/auth",
                                Duration.ZERO).toString(),
                        ResponseCookie.from("XSRF-TOKEN", "").path("/")
                                .maxAge(Duration.ZERO).sameSite("Lax").build().toString())
                .build();
    }

    @GetMapping("/me")
    SessionService.UserProfile me(Authentication authentication) {
        return sessions.profile((UUID) authentication.getPrincipal());
    }

    @PatchMapping("/me")
    SessionService.UserProfile updateProfile(Authentication authentication, @RequestBody ProfileRequest request) {
        UUID id = (UUID) authentication.getPrincipal();
        identity.updateProfile(id, request.name(), request.email());
        return sessions.profile(id);
    }

    @PatchMapping("/me/password")
    ResponseEntity<Void> changePassword(Authentication authentication, @RequestBody PasswordRequest request) {
        identity.changePassword((UUID) authentication.getPrincipal(), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    record ProfileRequest(String name, String email) { }

    record PasswordRequest(String currentPassword, String newPassword) { }

    private ResponseCookie cookie(String name, String value, String path, Duration age) {
        return ResponseCookie.from(name, value).httpOnly(true).secure(secureCookies)
                .sameSite("Lax").path(path).maxAge(age).build();
    }

    record RegisterRequest(@NotBlank String name, @NotBlank String email, @NotBlank String password) {
    }

    record LoginRequest(@NotBlank String email, @NotBlank String password) {
    }
}
