CREATE TABLE card_cycle_configuration (
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    card_version bigint NOT NULL,
    effective_from date NOT NULL,
    closing_day integer NOT NULL CHECK (closing_day BETWEEN 1 AND 31),
    due_day integer NOT NULL CHECK (due_day BETWEEN 1 AND 31),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, card_id, card_version),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id)
);

CREATE INDEX card_cycle_effective_idx
    ON card_cycle_configuration (wallet_id, card_id, effective_from DESC, card_version DESC);
