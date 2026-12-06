package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest
class IdempotencyIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @Autowired
    IdempotencyService idempotency;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AuditService audit;

    @Test
    void concurrentDuplicateRunsOnceAndDifferentPayloadConflicts() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID wallet = newWallet(actor);
        AtomicInteger effects = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> idempotency.execute(actor, wallet, "transfer",
                    "same-key", "{\"amount\":\"10.00\"}", () -> { }, () -> {
                        effects.incrementAndGet();
                        entered.countDown();
                        await(release);
                        return new IdempotencyService.Result(201, "{\"id\":\"one\"}");
                    }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> idempotency.execute(actor, wallet, "transfer",
                    "same-key", "{\"amount\":\"10.00\"}", () -> { }, () -> {
                        effects.incrementAndGet();
                        return new IdempotencyService.Result(201, "{\"id\":\"two\"}");
                    }));
            release.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        assertThat(effects).hasValue(1);
        assertThatThrownBy(() -> idempotency.execute(actor, wallet, "transfer", "same-key",
                "{\"amount\":\"20.00\"}", () -> { },
                () -> new IdempotencyService.Result(201, "{}")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void failedCommandReleasesKeyForRetry() {
        UUID actor = UUID.randomUUID();
        UUID wallet = newWallet(actor);
        assertThatThrownBy(() -> idempotency.execute(actor, wallet, "transfer", "retry-key",
                "payload", () -> { }, () -> {
                    audit.record(actor, wallet, "TRANSFER", "wallet", wallet, "{}");
                    throw new IllegalStateException("rollback");
                })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from audit_event where wallet_id = ?",
                Integer.class, wallet)).isZero();

        assertThat(idempotency.execute(actor, wallet, "transfer", "retry-key", "payload",
                () -> { }, () -> {
                    audit.record(actor, wallet, "TRANSFER", "wallet", wallet, "{}");
                    return new IdempotencyService.Result(201, "ok");
                }))
                .isEqualTo(new IdempotencyService.Result(201, "ok"));
        assertThat(jdbc.queryForObject("select count(*) from audit_event where wallet_id = ?",
                Integer.class, wallet)).isEqualTo(1);
    }

    @Test
    void replayChecksCurrentAuthorization() {
        UUID actor = UUID.randomUUID();
        UUID wallet = newWallet(actor);
        AtomicBoolean allowed = new AtomicBoolean(true);
        Runnable authorization = () -> {
            if (!allowed.get()) {
                throw new SecurityException("removed from wallet");
            }
        };

        idempotency.execute(actor, wallet, "transfer", "auth-key", "payload", authorization,
                () -> new IdempotencyService.Result(201, "ok"));
        allowed.set(false);
        assertThatThrownBy(() -> idempotency.execute(actor, wallet, "transfer", "auth-key",
                "payload", authorization, () -> new IdempotencyService.Result(201, "wrong")))
                .isInstanceOf(SecurityException.class);
    }

    private UUID newWallet(UUID actor) {
        UUID wallet = UUID.randomUUID();
        jdbc.update("insert into app_user(id, email, password_hash) values (?, ?, 'unused')",
                actor, actor + "@example.test");
        jdbc.update("insert into wallet(id, owner_user_id, name) values (?, ?, 'Wallet')",
                wallet, actor);
        return wallet;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
