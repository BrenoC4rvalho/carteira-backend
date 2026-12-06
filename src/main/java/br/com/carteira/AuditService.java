package br.com.carteira;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AuditService {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AuditService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(UUID actor, UUID wallet, String action, String targetType,
            UUID targetId, String changesJson) {
        jdbc.update("insert into audit_event (id, actor_user_id, wallet_id, action, "
                        + "target_type, target_id, changes, occurred_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?::jsonb, ?)",
                UUID.randomUUID(), actor, wallet, action, targetType, targetId,
                changesJson, OffsetDateTime.now(clock));
    }
}
