CREATE TABLE card_purchase_allocation (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    purchase_id uuid NOT NULL,
    source_invoice_id uuid NOT NULL,
    target_invoice_id uuid NOT NULL,
    reason varchar(255) NOT NULL,
    actor_user_id uuid NOT NULL REFERENCES app_user (id),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (wallet_id, purchase_id) REFERENCES card_purchase (wallet_id, id),
    FOREIGN KEY (wallet_id, source_invoice_id) REFERENCES invoice (wallet_id, id),
    FOREIGN KEY (wallet_id, target_invoice_id) REFERENCES invoice (wallet_id, id)
);
CREATE INDEX card_purchase_allocation_history_idx
    ON card_purchase_allocation (wallet_id, purchase_id, created_at, id);
