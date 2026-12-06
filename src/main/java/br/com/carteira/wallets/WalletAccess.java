package br.com.carteira.wallets;

import br.com.carteira.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class WalletAccess {

    private final JdbcTemplate jdbc;

    public WalletAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void requireMember(UUID actor, UUID walletId) {
        Integer allowed = jdbc.queryForObject("select count(*) from wallet w "
                        + "where w.id = ? and (w.owner_user_id = ? or exists (select 1 "
                        + "from wallet_member m where m.wallet_id = w.id and m.user_id = ?))",
                Integer.class, walletId, actor, actor);
        if (allowed == null || allowed == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND",
                    "Wallet not found");
        }
    }

    public void requireOwner(UUID actor, UUID walletId) {
        requireMember(actor, walletId);
        Integer allowed = jdbc.queryForObject("select count(*) from wallet "
                        + "where id = ? and owner_user_id = ?", Integer.class, walletId, actor);
        if (allowed == null || allowed == 0) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED",
                    "Only the wallet owner can perform this action");
        }
    }

    public void requireActive(UUID walletId) {
        Integer active = jdbc.queryForObject("select count(*) from wallet "
                + "where id = ? and archived_at is null", Integer.class, walletId);
        if (active == null || active == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "WALLET_ARCHIVED",
                    "Wallet is archived");
        }
    }
}
