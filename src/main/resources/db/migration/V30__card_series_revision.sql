CREATE TABLE card_series_revision (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    series_id uuid NOT NULL,
    series_version bigint NOT NULL,
    from_index integer NOT NULL CHECK (from_index > 0),
    start_date date NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    interval_unit varchar(5) NOT NULL CHECK (interval_unit IN ('MONTH', 'YEAR')),
    interval_count integer NOT NULL CHECK (interval_count > 0),
    cancelled boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (wallet_id, series_id, series_version),
    FOREIGN KEY (wallet_id, series_id) REFERENCES card_purchase_series (wallet_id, id)
);
CREATE INDEX card_series_revision_lookup_idx
    ON card_series_revision (wallet_id, series_id, from_index, series_version);
