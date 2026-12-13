ALTER TABLE card_purchase_series ADD COLUMN installments integer NOT NULL DEFAULT 1 CHECK (installments BETWEEN 1 AND 120);
ALTER TABLE card_purchase DROP CONSTRAINT card_purchase_series_index_unique;
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_series_installment_unique UNIQUE (wallet_id, series_id, occurrence_index, installment_number);
