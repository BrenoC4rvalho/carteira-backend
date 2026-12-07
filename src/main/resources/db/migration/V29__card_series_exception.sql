CREATE TABLE card_series_exception (
    wallet_id uuid NOT NULL,
    series_id uuid NOT NULL,
    occurrence_index integer NOT NULL CHECK (occurrence_index > 0),
    amount numeric(19,2) CHECK (amount > 0),
    purchase_date date,
    cancelled boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, series_id, occurrence_index),
    FOREIGN KEY (wallet_id, series_id) REFERENCES card_purchase_series (wallet_id, id)
);
