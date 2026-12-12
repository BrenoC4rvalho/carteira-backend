package br.com.carteira;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

final class ControlledClock extends Clock {
    private static final Instant START = Instant.parse("2026-12-15T12:00:00Z");
    private final AtomicReference<Instant> instant;
    private final ZoneId zone;

    ControlledClock() {
        this(new AtomicReference<>(START), ZoneOffset.UTC);
    }

    private ControlledClock(AtomicReference<Instant> instant, ZoneId zone) {
        this.instant = instant;
        this.zone = zone;
    }

    void reset() {
        instant.set(START);
    }

    void advance(Duration duration) {
        instant.updateAndGet(value -> value.plus(duration));
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId requestedZone) {
        return new ControlledClock(instant, requestedZone);
    }

    @Override
    public Instant instant() {
        return instant.get();
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        ControlledClock controlledClock() {
            return new ControlledClock();
        }
    }
}
