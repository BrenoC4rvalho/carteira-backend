CREATE TABLE invoice_payment (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    invoice_id uuid NOT NULL,
    account_id uuid NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    effective_date date NOT NULL,
    reversed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (wallet_id, id),
    FOREIGN KEY (wallet_id, invoice_id) REFERENCES invoice (wallet_id, id),
    FOREIGN KEY (wallet_id, account_id) REFERENCES bank_account (wallet_id, id)
);
CREATE INDEX invoice_payment_invoice_idx
    ON invoice_payment (wallet_id, invoice_id, reversed_at);
