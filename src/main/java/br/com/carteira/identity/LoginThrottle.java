package br.com.carteira.identity;

import br.com.carteira.ApiException;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class LoginThrottle {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    LoginThrottle(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    void check(String email, String origin) {
        OffsetDateTime cutoff = OffsetDateTime.now(clock).minusMinutes(15);
        var attempts = jdbc.query("select attempts, window_start from login_attempt "
                        + "where email = ? and origin = ?",
                (rs, row) -> new Attempt(rs.getInt(1),
                        rs.getObject(2, OffsetDateTime.class)), email, origin);
        if (!attempts.isEmpty() && attempts.getFirst().count() >= 5
                && attempts.getFirst().start().isAfter(cutoff)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMITED",
                    "Too many login attempts; try again later");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void failure(String email, String origin) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime cutoff = now.minusMinutes(15);
        jdbc.update("insert into login_attempt (email, origin, attempts, window_start) "
                        + "values (?, ?, 1, ?) on conflict (email, origin) do update set "
                        + "attempts = case when login_attempt.window_start < ? then 1 "
                        + "else login_attempt.attempts + 1 end, "
                        + "window_start = case when login_attempt.window_start < ? then ? "
                        + "else login_attempt.window_start end",
                email, origin, now, cutoff, cutoff, now);
    }

    void success(String email, String origin) {
        jdbc.update("delete from login_attempt where email = ? and origin = ?", email, origin);
    }

    private record Attempt(int count, OffsetDateTime start) {
    }
}
