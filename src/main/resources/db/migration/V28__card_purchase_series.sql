CREATE TABLE card_purchase_series (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    mode varchar(16) NOT NULL CHECK (mode IN ('RECURRING', 'INSTALLMENTS')),
    description varchar(255) NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    first_date date NOT NULL,
    interval_unit varchar(5) NOT NULL CHECK (interval_unit IN ('MONTH', 'YEAR')),
    interval_count integer NOT NULL CHECK (interval_count > 0),
    occurrence_count integer CHECK (occurrence_count BETWEEN 1 AND 360),
    until_date date,
    goal_code varchar(40) NOT NULL,
    category_id uuid,
    subcategory_id uuid,
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (wallet_id, id),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id),
    FOREIGN KEY (wallet_id, category_id) REFERENCES category (wallet_id, id),
    FOREIGN KEY (wallet_id, subcategory_id) REFERENCES subcategory (wallet_id, id)
);
ALTER TABLE card_purchase ADD COLUMN series_id uuid;
ALTER TABLE card_purchase ADD COLUMN occurrence_index integer;
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_series_index_pair
    CHECK ((series_id IS NULL AND occurrence_index IS NULL)
        OR (series_id IS NOT NULL AND occurrence_index > 0));
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_series_fk
    FOREIGN KEY (wallet_id, series_id) REFERENCES card_purchase_series (wallet_id, id);
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_series_index_unique
    UNIQUE (wallet_id, series_id, occurrence_index);
