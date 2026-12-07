package br.com.carteira.accounts;

import br.com.carteira.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class BankAccountAccess {

    private final JdbcTemplate jdbc;

    public BankAccountAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void requireActive(UUID walletId, UUID accountId) {
        Integer count = jdbc.queryForObject("select count(*) from bank_account "
                        + "where wallet_id = ? and id = ? and status = 'ACTIVE'",
                Integer.class, walletId, accountId);
        if (count == null || count == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_UNAVAILABLE",
                    "Choose an active account in this wallet");
        }
    }
}
