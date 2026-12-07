ALTER TABLE card_purchase ADD COLUMN cancelled_at timestamptz;
ALTER TABLE card_purchase ADD COLUMN cancelled_by_user_id uuid
    REFERENCES app_user (id);
