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
}
