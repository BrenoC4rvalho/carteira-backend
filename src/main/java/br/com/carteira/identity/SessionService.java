package br.com.carteira.identity;

import br.com.carteira.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SessionService {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final Clock clock;
    private final String issuer;
    private final String audience;
    private final SecureRandom random = new SecureRandom();

    SessionService(JdbcTemplate jdbc, PasswordEncoder passwords, JwtEncoder encoder,
            JwtDecoder decoder, Clock clock, @Value("${app.auth.issuer:carteira}") String issuer,
            @Value("${app.auth.audience:carteira-frontend}") String audience) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.encoder = encoder;
        this.decoder = decoder;
        this.clock = clock;
        this.issuer = issuer;
        this.audience = audience;
    }

    @Transactional
    LoginResult login(String rawEmail, String password) {
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        List<UserCredentials> users = jdbc.query(
                "select id, password_hash from app_user where email = ?",
                (rs, row) -> new UserCredentials((UUID) rs.getObject(1), rs.getString(2)),
                email);
        if (users.size() != 1 || !passwords.matches(password, users.getFirst().hash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                    "Invalid email or password");
        }
        UUID userId = users.getFirst().id();
        UUID sessionId = UUID.randomUUID();
        String refresh = newRefreshToken(sessionId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update("insert into auth_session (id, user_id, current_refresh_hash, created_at, "
                        + "expires_at) values (?, ?, ?, ?, ?)",
                sessionId, userId, hash(refresh), now, now.plusDays(14));
        return new LoginResult(accessToken(userId, sessionId), refresh, userId, email);
    }

    UUID authenticate(String accessToken) {
        try {
            var jwt = decoder.decode(accessToken);
            if (!jwt.getAudience().contains(audience)) {
                return null;
            }
            UUID userId = UUID.fromString(jwt.getSubject());
            UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
            Integer active = jdbc.queryForObject("select count(*) from auth_session "
                            + "where id = ? and user_id = ? and revoked_at is null "
                            + "and expires_at > ?", Integer.class,
                    sessionId, userId, OffsetDateTime.now(clock));
            return active != null && active == 1 ? userId : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    UserProfile profile(UUID userId) {
        return jdbc.queryForObject("select id, email from app_user where id = ?",
                (rs, row) -> new UserProfile((UUID) rs.getObject(1), rs.getString(2)), userId);
    }

    String accessToken(UUID userId, UUID sessionId) {
        Instant now = clock.instant();
        var claims = JwtClaimsSet.builder().subject(userId.toString())
                .issuer(issuer).audience(List.of(audience))
                .issuedAt(now).expiresAt(now.plusSeconds(900))
                .claim("sid", sessionId.toString()).build();
        return encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).getTokenValue();
    }

    private String newRefreshToken(UUID sessionId) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return sessionId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    record LoginResult(String access, String refresh, UUID id, String email) {
    }

    record UserProfile(UUID id, String email) {
    }

    private record UserCredentials(UUID id, String hash) {
    }
}
