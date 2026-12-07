ALTER TABLE invoice_payment ADD COLUMN reversed_effective_date date;
ALTER TABLE invoice_payment ADD COLUMN reversed_by_user_id uuid
    REFERENCES app_user (id);
