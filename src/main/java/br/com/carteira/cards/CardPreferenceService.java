package br.com.carteira.cards;

import br.com.carteira.ApiException;
import br.com.carteira.wallets.WalletAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CardPreferenceService {

    private final JdbcTemplate jdbc;
    private final WalletAccess access;

    CardPreferenceService(JdbcTemplate jdbc, WalletAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    Preference get(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        List<UUID> ids = jdbc.query("select p.card_id from wallet_card_preference p "
                        + "join payment_card c on c.wallet_id = p.wallet_id and c.id = p.card_id "
                        + "where p.wallet_id = ? and p.user_id = ?",
                (rs, row) -> (UUID) rs.getObject(1), walletId, actor);
        return new Preference(ids.isEmpty() ? null : ids.getFirst());
    }

    @Transactional
    Preference set(UUID actor, UUID walletId, UUID cardId) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        Integer found = jdbc.queryForObject("select count(*) from payment_card "
                + "where wallet_id = ? and id = ?", Integer.class, walletId, cardId);
        if (found == null || found == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND", "Card not found");
        }
        jdbc.update("insert into wallet_card_preference(wallet_id, user_id, card_id) "
                        + "values (?, ?, ?) on conflict (wallet_id, user_id) do update "
                        + "set card_id = excluded.card_id, updated_at = now()",
                walletId, actor, cardId);
        return new Preference(cardId);
    }

    @Transactional
    void clear(UUID actor, UUID walletId) {
        access.requireMember(actor, walletId);
        access.requireActive(walletId);
        jdbc.update("delete from wallet_card_preference where wallet_id = ? and user_id = ?",
                walletId, actor);
    }

    record Preference(UUID cardId) { }
}
