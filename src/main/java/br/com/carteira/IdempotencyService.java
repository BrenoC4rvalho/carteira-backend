package br.com.carteira;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotencyService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;

    public IdempotencyService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Result(int status, String body) {
    }

    @Transactional
    public Result execute(UUID actor, UUID wallet, String operation, String key,
            String canonicalPayload, Runnable authorizationCheck, Supplier<Result> command) {
        authorizationCheck.run();
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key must have 1 to 200 characters");
        }
        String hash = hash(canonicalPayload);
        jdbc.update("insert into idempotency_record (actor_user_id, wallet_id, operation, "
                        + "idempotency_key, payload_hash) values (?, ?, ?, ?, ?) "
                        + "on conflict do nothing", actor, wallet, operation, key, hash);
        var prior = jdbc.queryForObject(
                "select payload_hash, response_status, response_body from idempotency_record "
                        + "where actor_user_id = ? and wallet_id = ? and operation = ? "
                        + "and idempotency_key = ? for update",
                (rs, rowNum) -> new StoredResult(rs.getString(1),
                        (Integer) rs.getObject(2), rs.getString(3)),
                actor, wallet, operation, key);
        if (!hash.equals(prior.hash())) {
            throw new IdempotencyConflictException();
        }
        if (prior.status() != null) {
            return new Result(prior.status(), withoutLegacySubcategories(prior.body()));
        }

        Result result = command.get();
        jdbc.update("update idempotency_record set response_status = ?, response_body = ?, "
                        + "completed_at = now() where actor_user_id = ? and wallet_id = ? "
                        + "and operation = ? and idempotency_key = ?",
                result.status(), result.body(), actor, wallet, operation, key);
        return result;
    }

    private static String hash(String canonicalPayload) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    canonicalPayload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String withoutLegacySubcategories(String body) {
        if (body == null || !body.contains("subcategory")) {
            return body;
        }
        try {
            JsonNode root = JSON.readTree(body);
            return removeLegacyFields(root) ? JSON.writeValueAsString(root) : body;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not decode stored idempotent response", exception);
        }
    }

    private static boolean removeLegacyFields(JsonNode node) {
        boolean changed = false;
        if (node instanceof ObjectNode object) {
            changed = object.remove("subcategoryId") != null;
            changed |= object.remove("subcategories") != null;
        }
        for (JsonNode child : node) {
            changed |= removeLegacyFields(child);
        }
        return changed;
    }

    private record StoredResult(String hash, Integer status, String body) {
    }
}
