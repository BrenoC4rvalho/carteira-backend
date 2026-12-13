ALTER TABLE bank_transfer ADD COLUMN source_account_type varchar(32);
ALTER TABLE bank_transfer ADD COLUMN destination_account_type varchar(32);
ALTER TABLE bank_transfer ADD COLUMN classification_estimated boolean NOT NULL DEFAULT false;
UPDATE bank_transfer t SET source_account_type = s.account_type,
    destination_account_type = d.account_type, classification_estimated = true
FROM bank_account s, bank_account d
WHERE s.wallet_id = t.wallet_id AND s.id = t.source_account_id
  AND d.wallet_id = t.wallet_id AND d.id = t.destination_account_id;
ALTER TABLE bank_transfer ALTER COLUMN source_account_type SET NOT NULL;
ALTER TABLE bank_transfer ALTER COLUMN destination_account_type SET NOT NULL;
CREATE FUNCTION capture_transfer_account_types() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        SELECT account_type INTO NEW.source_account_type FROM bank_account WHERE wallet_id = NEW.wallet_id AND id = NEW.source_account_id;
        SELECT account_type INTO NEW.destination_account_type FROM bank_account WHERE wallet_id = NEW.wallet_id AND id = NEW.destination_account_id;
    ELSE
        IF NEW.source_account_id IS DISTINCT FROM OLD.source_account_id THEN
            SELECT account_type INTO NEW.source_account_type FROM bank_account WHERE wallet_id = NEW.wallet_id AND id = NEW.source_account_id;
        END IF;
        IF NEW.destination_account_id IS DISTINCT FROM OLD.destination_account_id THEN
            SELECT account_type INTO NEW.destination_account_type FROM bank_account WHERE wallet_id = NEW.wallet_id AND id = NEW.destination_account_id;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER bank_transfer_capture_types BEFORE INSERT OR UPDATE OF source_account_id, destination_account_id
ON bank_transfer FOR EACH ROW EXECUTE FUNCTION capture_transfer_account_types();
