-- Stop before any destructive change when a subcategory has no reliable parent.
DO $$
DECLARE
    table_name text;
    inconsistent_id uuid;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['cash_transaction', 'transaction_series', 'card_purchase',
            'card_purchase_series', 'cash_series_metadata_revision', 'card_series_metadata_revision']
    LOOP
        EXECUTE format('select t.id from %I t left join subcategory s '
                || 'on s.id = t.subcategory_id and s.wallet_id = t.wallet_id '
                || 'left join category c on c.id = s.category_id and c.wallet_id = s.wallet_id '
                || 'where t.subcategory_id is not null and (s.id is null or c.id is null '
                || 'or (t.category_id is not null and t.category_id <> s.category_id)) limit 1', table_name)
                INTO inconsistent_id;
        IF inconsistent_id IS NOT NULL THEN
            RAISE EXCEPTION 'subcategory classification inconsistent in % row %', table_name, inconsistent_id;
        END IF;
    END LOOP;
    FOREACH table_name IN ARRAY ARRAY['cash_transaction', 'transaction_series', 'card_purchase',
            'card_purchase_series', 'cash_series_metadata_revision', 'card_series_metadata_revision']
    LOOP
        EXECUTE format('update %I t set category_id = s.category_id from subcategory s '
                || 'where t.subcategory_id = s.id and t.wallet_id = s.wallet_id and t.category_id is null', table_name);
    END LOOP;
END $$;
