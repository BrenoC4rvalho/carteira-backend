ALTER TABLE subcategory
    ADD CONSTRAINT subcategory_wallet_category_id_uq UNIQUE (wallet_id, category_id, id);

ALTER TABLE cash_transaction
    ADD COLUMN goal_code varchar(32),
    ADD COLUMN subcategory_id uuid,
    ADD COLUMN cancelled_at timestamptz,
    ADD CONSTRAINT cash_goal_code_check CHECK (goal_code IS NULL OR goal_code IN
        ('FIXED_COSTS', 'COMFORT', 'GOALS', 'PLEASURES', 'KNOWLEDGE', 'FINANCIAL_FREEDOM')),
    ADD CONSTRAINT cash_expense_goal_check CHECK (kind <> 'EXPENSE' OR goal_code IS NOT NULL),
    ADD CONSTRAINT cash_subcategory_parent_check CHECK
        (subcategory_id IS NULL OR category_id IS NOT NULL),
    ADD CONSTRAINT cash_subcategory_fk FOREIGN KEY
        (wallet_id, category_id, subcategory_id)
        REFERENCES subcategory (wallet_id, category_id, id);

CREATE INDEX cash_transaction_wallet_kind_date_idx
    ON cash_transaction (wallet_id, kind, planned_date, id);
