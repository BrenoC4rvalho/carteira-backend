package br.com.carteira.identity;

import br.com.carteira.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class IdentityService {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;

    IdentityService(JdbcTemplate jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    @Transactional
    Registration register(String rawName, String rawEmail, String rawPassword) {
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (email.length() > 320 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EMAIL", "Invalid email");
        }
        int bytes = rawPassword.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 12 || bytes > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD",
                    "Password must have 12 to 72 UTF-8 bytes");
        }
        UUID id = UUID.randomUUID();
        String name = rawName == null ? "" : rawName.trim();
        if (name.isBlank() || name.length() > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_NAME", "Name is required");
        }
        try {
            jdbc.update("insert into app_user (id, name, email, password_hash) values (?, ?, ?, ?)",
                    id, name, email, passwords.encode(rawPassword));
        } catch (DuplicateKeyException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED",
                    "Email is already registered");
        }
        return new Registration(id, name, email);
    }

    record Registration(UUID id, String name, String email) {
    }

    @Transactional
    void updateProfile(UUID id, String name, String rawEmail) {
        if (name == null && rawEmail == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PROFILE", "Provide name or email");
        }
        if (name != null) {
            name = name.trim();
            if (name.isBlank() || name.length() > 120) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_NAME", "Invalid name");
            }
            jdbc.update("update app_user set name = ? where id = ?", name, id);
        }
        if (rawEmail != null) {
            String email = rawEmail.trim().toLowerCase(Locale.ROOT);
            if (email.length() > 320 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_EMAIL", "Invalid email");
            }
            try {
                jdbc.update("update app_user set email = ? where id = ?", email, id);
            } catch (DuplicateKeyException ex) {
                throw new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email is already registered");
            }
        }
    }

    @Transactional
    void changePassword(UUID id, String current, String replacement) {
        String hash = jdbc.queryForObject("select password_hash from app_user where id = ? for update", String.class, id);
        if (current == null || !passwords.matches(current, hash)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials");
        }
        int bytes = replacement == null ? 0 : replacement.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 12 || bytes > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD", "Password must have 12 to 72 UTF-8 bytes");
        }
        jdbc.update("update app_user set password_hash = ? where id = ?", passwords.encode(replacement), id);
        jdbc.update("update auth_session set revoked_at = now() where user_id = ? and revoked_at is null", id);
    }
}
