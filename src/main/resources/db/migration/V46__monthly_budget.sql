CREATE TABLE monthly_budget (
    wallet_id uuid NOT NULL REFERENCES wallet(id),
    month date NOT NULL CHECK (extract(day FROM month) = 1),
    mode varchar(16) NOT NULL CHECK (mode IN ('CUSTOM', 'INCOME', 'PREVIOUS')),
    amount numeric(19,2) CHECK (amount >= 0),
    fixed_costs numeric(5,2) NOT NULL,
    comfort numeric(5,2) NOT NULL,
    goals numeric(5,2) NOT NULL,
    pleasures numeric(5,2) NOT NULL,
    knowledge numeric(5,2) NOT NULL,
    financial_freedom numeric(5,2) NOT NULL,
    author_user_id uuid NOT NULL REFERENCES app_user(id),
    version bigint NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, month),
    CHECK ((mode = 'INCOME' AND amount IS NULL) OR (mode <> 'INCOME' AND amount IS NOT NULL)),
    CHECK (fixed_costs >= 0 AND comfort >= 0 AND goals >= 0 AND pleasures >= 0 AND knowledge >= 0 AND financial_freedom >= 0),
    CHECK (fixed_costs + comfort + goals + pleasures + knowledge + financial_freedom = 100)
);
