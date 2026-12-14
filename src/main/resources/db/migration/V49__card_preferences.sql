CREATE TABLE wallet_card_preference (
    wallet_id uuid NOT NULL,
    user_id uuid NOT NULL REFERENCES app_user (id),
    card_id uuid NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, user_id),
    FOREIGN KEY (wallet_id) REFERENCES wallet (id),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id)
);
