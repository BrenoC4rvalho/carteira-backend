ALTER TABLE card_purchase_series ADD CONSTRAINT card_series_wallet_card_id_unique UNIQUE (wallet_id, card_id, id);
CREATE TABLE card_series_price_change (
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    series_id uuid NOT NULL,
    revision_number bigint NOT NULL,
    first_occurrence_index integer NOT NULL CHECK (first_occurrence_index > 0),
    first_occurrence_date date NOT NULL,
    previous_amount numeric(19,2) NOT NULL,
    new_amount numeric(19,2) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, series_id, revision_number),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id),
    FOREIGN KEY (wallet_id, series_id) REFERENCES card_purchase_series (wallet_id, id),
    FOREIGN KEY (wallet_id, card_id, series_id) REFERENCES card_purchase_series (wallet_id, card_id, id)
);
CREATE INDEX card_series_price_change_due_idx ON card_series_price_change (wallet_id, first_occurrence_date) WHERE active;
CREATE TABLE card_series_alert (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    series_id uuid NOT NULL,
    revision_number bigint NOT NULL,
    first_occurrence_index integer NOT NULL CHECK (first_occurrence_index > 0),
    first_occurrence_date date NOT NULL,
    previous_amount numeric(19,2) NOT NULL,
    new_amount numeric(19,2) NOT NULL,
    difference numeric(19,2) NOT NULL CHECK (difference > 0),
    generated_at timestamptz NOT NULL DEFAULT now(),
    available_at timestamptz NOT NULL DEFAULT now(),
    withdrawn_at timestamptz,
    UNIQUE (wallet_id, series_id, revision_number),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id),
    FOREIGN KEY (wallet_id, series_id) REFERENCES card_purchase_series (wallet_id, id),
    FOREIGN KEY (wallet_id, card_id, series_id) REFERENCES card_purchase_series (wallet_id, card_id, id)
);
CREATE INDEX card_series_alert_active_idx ON card_series_alert (wallet_id, first_occurrence_date, id) WHERE withdrawn_at IS NULL;
