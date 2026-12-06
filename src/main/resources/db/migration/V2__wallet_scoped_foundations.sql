CREATE TABLE app_user (
    id uuid PRIMARY KEY,
    email varchar(320) NOT NULL UNIQUE,
    password_hash varchar(255) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE wallet (
    id uuid PRIMARY KEY,
    owner_user_id uuid NOT NULL REFERENCES app_user (id),
    name varchar(100) NOT NULL,
    zone_id varchar(100) NOT NULL DEFAULT 'America/Sao_Paulo',
    archived_at timestamptz,
    version bigint NOT NULL DEFAULT 0
);

CREATE TABLE bank_account (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    name varchar(100) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'ACTIVE',
    opening_balance numeric(19,2) NOT NULL DEFAULT 0,
    opening_date date NOT NULL DEFAULT current_date,
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (wallet_id, id)
);

CREATE TABLE category (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    name varchar(100) NOT NULL,
    normalized_name varchar(100) NOT NULL,
    archived_at timestamptz,
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (wallet_id, id),
    UNIQUE (wallet_id, normalized_name)
);

CREATE TABLE payment_card (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    name varchar(100) NOT NULL,
    credit_limit numeric(19,2) NOT NULL CHECK (credit_limit > 0),
    closing_day integer NOT NULL CHECK (closing_day BETWEEN 1 AND 31),
    due_day integer NOT NULL CHECK (due_day BETWEEN 1 AND 31),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (wallet_id, id)
);

CREATE TABLE invoice (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    closing_month char(7) NOT NULL,
    closing_date date NOT NULL,
    due_date date NOT NULL,
    UNIQUE (wallet_id, id),
    UNIQUE (wallet_id, card_id, closing_month),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id)
);

CREATE TABLE cash_transaction (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    description varchar(255) NOT NULL,
    kind varchar(8) NOT NULL CHECK (kind IN ('INCOME', 'EXPENSE')),
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    planned_date date NOT NULL,
    suggested_account_id uuid,
    category_id uuid,
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (wallet_id, id),
    FOREIGN KEY (wallet_id, suggested_account_id) REFERENCES bank_account (wallet_id, id),
    FOREIGN KEY (wallet_id, category_id) REFERENCES category (wallet_id, id)
);

CREATE INDEX cash_transaction_wallet_planned_idx
    ON cash_transaction (wallet_id, planned_date, id);

CREATE TABLE card_purchase (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    card_id uuid NOT NULL,
    invoice_id uuid NOT NULL,
    description varchar(255) NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    purchase_date date NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (wallet_id, id),
    FOREIGN KEY (wallet_id, card_id) REFERENCES payment_card (wallet_id, id),
    FOREIGN KEY (wallet_id, invoice_id) REFERENCES invoice (wallet_id, id)
);
