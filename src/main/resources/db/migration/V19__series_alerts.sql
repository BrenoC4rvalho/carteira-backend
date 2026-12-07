CREATE TABLE series_alert (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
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
    FOREIGN KEY (wallet_id, series_id) REFERENCES transaction_series (wallet_id, id)
);

CREATE INDEX series_alert_active_idx
    ON series_alert (wallet_id, first_occurrence_date, id)
    WHERE withdrawn_at IS NULL;
