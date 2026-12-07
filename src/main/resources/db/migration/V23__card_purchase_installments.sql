ALTER TABLE card_purchase ADD COLUMN purchase_group_id uuid;
ALTER TABLE card_purchase ADD COLUMN installment_number integer NOT NULL DEFAULT 1
    CHECK (installment_number > 0);
ALTER TABLE card_purchase ADD COLUMN installment_count integer NOT NULL DEFAULT 1
    CHECK (installment_count > 0);
CREATE INDEX card_purchase_group_idx
    ON card_purchase (wallet_id, purchase_group_id, installment_number);
