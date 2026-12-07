ALTER TABLE card_purchase ADD COLUMN goal_code varchar(40);
ALTER TABLE card_purchase ADD COLUMN category_id uuid;
ALTER TABLE card_purchase ADD COLUMN subcategory_id uuid;
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_category_fk
    FOREIGN KEY (wallet_id, category_id) REFERENCES category (wallet_id, id);
ALTER TABLE card_purchase ADD CONSTRAINT card_purchase_subcategory_fk
    FOREIGN KEY (wallet_id, subcategory_id) REFERENCES subcategory (wallet_id, id);
