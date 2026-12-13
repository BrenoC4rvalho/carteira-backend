ALTER TABLE cash_series_metadata_revision ADD COLUMN suggested_account_id uuid;
UPDATE cash_series_metadata_revision r SET suggested_account_id = s.suggested_account_id
FROM transaction_series s WHERE s.wallet_id = r.wallet_id AND s.id = r.series_id;
ALTER TABLE cash_series_metadata_revision ADD FOREIGN KEY (wallet_id, suggested_account_id)
    REFERENCES bank_account (wallet_id, id);
