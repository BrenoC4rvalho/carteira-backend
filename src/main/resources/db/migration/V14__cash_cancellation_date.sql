ALTER TABLE cash_transaction
    ADD COLUMN cancellation_date date;

ALTER TABLE cash_transaction
    ADD CONSTRAINT cash_cancellation_pair CHECK
        ((cancelled_at IS NULL) = (cancellation_date IS NULL));
