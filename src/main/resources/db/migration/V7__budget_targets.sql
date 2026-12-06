CREATE TABLE budget_target (
    wallet_id uuid PRIMARY KEY REFERENCES wallet (id),
    fixed_costs numeric(5,2) NOT NULL CHECK (fixed_costs BETWEEN 0 AND 100),
    comfort numeric(5,2) NOT NULL CHECK (comfort BETWEEN 0 AND 100),
    goals numeric(5,2) NOT NULL CHECK (goals BETWEEN 0 AND 100),
    pleasures numeric(5,2) NOT NULL CHECK (pleasures BETWEEN 0 AND 100),
    knowledge numeric(5,2) NOT NULL CHECK (knowledge BETWEEN 0 AND 100),
    financial_freedom numeric(5,2) NOT NULL CHECK (financial_freedom BETWEEN 0 AND 100),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    CONSTRAINT budget_target_total CHECK (
        fixed_costs + comfort + goals + pleasures + knowledge + financial_freedom = 100.00)
);
