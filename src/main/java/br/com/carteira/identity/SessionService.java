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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class SessionService {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final Clock clock;
    private final LoginThrottle throttle;
    private final TransactionTemplate transactions;
    private final String issuer;
    private final String audience;
    private final SecureRandom random = new SecureRandom();

    SessionService(JdbcTemplate jdbc, PasswordEncoder passwords, JwtEncoder encoder,
            JwtDecoder decoder, Clock clock, LoginThrottle throttle,
            PlatformTransactionManager transactionManager,
            @Value("${app.auth.issuer:carteira}") String issuer,
            @Value("${app.auth.audience:carteira-frontend}") String audience) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.encoder = encoder;
        this.decoder = decoder;
        this.clock = clock;
        this.throttle = throttle;
        this.transactions = new TransactionTemplate(transactionManager);
        this.issuer = issuer;
        this.audience = audience;
    }

    @Transactional
    LoginResult login(String rawEmail, String password, String origin) {
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        throttle.check(email, origin);
        List<UserCredentials> users = jdbc.query(
                "select id, password_hash from app_user where email = ?",
                (rs, row) -> new UserCredentials((UUID) rs.getObject(1), rs.getString(2)),
                email);
        if (users.size() != 1 || !passwords.matches(password, users.getFirst().hash())) {
            throttle.failure(email, origin);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                    "Invalid email or password");
        }
        throttle.success(email, origin);
        UUID userId = users.getFirst().id();
        UUID sessionId = UUID.randomUUID();
        String refresh = newRefreshToken(sessionId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update("insert into auth_session (id, user_id, current_refresh_hash, created_at, "
                        + "expires_at) values (?, ?, ?, ?, ?)",
                sessionId, userId, hash(refresh), now, now.plusDays(14));
        return new LoginResult(accessToken(userId, sessionId), refresh, userId, email);
    }

    LoginResult refresh(String token) {
        UUID sessionId = sessionId(token);
        if (sessionId == null) {
            throw unauthorized("INVALID_REFRESH", "Invalid refresh token");
        }
        RefreshOutcome outcome = transactions.execute(status -> {
            var sessions = jdbc.query("select user_id, current_refresh_hash, "
                            + "revoked_at is null and expires_at > ? from auth_session "
                            + "where id = ? for update",
                    (rs, row) -> new StoredSession((UUID) rs.getObject(1),
                            rs.getString(2), rs.getBoolean(3)),
                    OffsetDateTime.now(clock), sessionId);
            if (sessions.isEmpty() || !sessions.getFirst().active()) {
                return new RefreshOutcome(null, "INVALID_REFRESH");
            }
            StoredSession session = sessions.getFirst();
            String tokenHash = hash(token);
            if (!tokenHash.equals(session.currentHash())) {
                Integer used = jdbc.queryForObject("select count(*) from auth_refresh_used "
                                + "where session_id = ? and token_hash = ?",
                        Integer.class, sessionId, tokenHash);
                if (used != null && used > 0) {
                    jdbc.update("update auth_session set revoked_at = ? where id = ?",
                            OffsetDateTime.now(clock), sessionId);
                    return new RefreshOutcome(null, "REFRESH_REUSED");
                }
                return new RefreshOutcome(null, "INVALID_REFRESH");
            }
            String nextToken = newRefreshToken(sessionId);
            jdbc.update("insert into auth_refresh_used(session_id, token_hash, used_at) "
                            + "values (?, ?, ?)", sessionId, tokenHash, OffsetDateTime.now(clock));
            jdbc.update("update auth_session set current_refresh_hash = ? where id = ?",
                    hash(nextToken), sessionId);
            UserProfile user = profile(session.userId());
            return new RefreshOutcome(new LoginResult(accessToken(user.id(), sessionId),
                    nextToken, user.id(), user.email()), null);
        });
        if (outcome == null || outcome.result() == null) {
            String code = outcome == null ? "INVALID_REFRESH" : outcome.error();
            throw unauthorized(code, code.equals("REFRESH_REUSED")
                    ? "Refresh token reuse revoked the session" : "Invalid refresh token");
        }
        return outcome.result();
    }

    void logout(String token) {
        UUID sessionId = sessionId(token);
        if (sessionId == null) {
            throw unauthorized("INVALID_REFRESH", "Invalid refresh token");
        }
        Boolean revoked = transactions.execute(status -> {
            var hashes = jdbc.query("select current_refresh_hash from auth_session "
                            + "where id = ? for update", (rs, row) -> rs.getString(1), sessionId);
            if (hashes.isEmpty() || !hashes.getFirst().equals(hash(token))) {
                return false;
            }
            jdbc.update("update auth_session set revoked_at = coalesce(revoked_at, ?) "
                            + "where id = ?", OffsetDateTime.now(clock), sessionId);
            return true;
        });
        if (!Boolean.TRUE.equals(revoked)) {
            throw unauthorized("INVALID_REFRESH", "Invalid refresh token");
        }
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
        return jdbc.queryForObject("select id, name, email from app_user where id = ?",
                (rs, row) -> new UserProfile((UUID) rs.getObject(1), rs.getString(2), rs.getString(3)), userId);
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

    private static UUID sessionId(String token) {
        if (token == null || !token.contains(".")) {
            return null;
        }
        try {
            return UUID.fromString(token.substring(0, token.indexOf('.')));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static ApiException unauthorized(String code, String detail) {
        return new ApiException(HttpStatus.UNAUTHORIZED, code, detail);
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

    record UserProfile(UUID id, String name, String email) {
    }

    private record UserCredentials(UUID id, String hash) {
    }

    private record StoredSession(UUID userId, String currentHash, boolean active) {
    }

    private record RefreshOutcome(LoginResult result, String error) {
    }
}
