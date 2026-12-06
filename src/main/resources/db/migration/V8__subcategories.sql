CREATE TABLE subcategory (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    category_id uuid NOT NULL,
    name varchar(100) NOT NULL,
    normalized_name varchar(100) NOT NULL,
    archived_at timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (wallet_id, id),
    UNIQUE (wallet_id, category_id, normalized_name),
    FOREIGN KEY (wallet_id, category_id) REFERENCES category (wallet_id, id)
);
