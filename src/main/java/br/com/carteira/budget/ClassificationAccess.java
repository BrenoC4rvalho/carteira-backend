package br.com.carteira.budget;

import br.com.carteira.ApiException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ClassificationAccess {

    private static final Set<String> GOALS = Set.of("FIXED_COSTS", "COMFORT", "GOALS",
            "PLEASURES", "KNOWLEDGE", "FINANCIAL_FREEDOM");
    private final JdbcTemplate jdbc;

    public ClassificationAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void validate(UUID walletId, String type, String goalCode,
            UUID categoryId, UUID subcategoryId) {
        if ("EXPENSE".equals(type) && goalCode == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "GOAL_REQUIRED",
                    "An expense requires one goal code");
        }
        if (goalCode != null && !GOALS.contains(goalCode)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_GOAL_CODE",
                    "Unknown goal code");
        }
        if (subcategoryId != null && categoryId == null) {
            throw invalid();
        }
        if (categoryId != null) {
            Integer count = jdbc.queryForObject("select count(*) from category "
                            + "where wallet_id = ? and id = ? and archived_at is null",
                    Integer.class, walletId, categoryId);
            if (count == null || count == 0) {
                throw invalid();
            }
        }
        if (subcategoryId != null) {
            Integer count = jdbc.queryForObject("select count(*) from subcategory "
                            + "where wallet_id = ? and category_id = ? and id = ? "
                            + "and archived_at is null",
                    Integer.class, walletId, categoryId, subcategoryId);
            if (count == null || count == 0) {
                throw invalid();
            }
        }
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                "INVALID_CLASSIFICATION",
                "Category and subcategory must be active and belong to the wallet and parent");
    }
}
