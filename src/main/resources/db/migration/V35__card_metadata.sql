alter table payment_card add column brand varchar(100), add column last_four_digits varchar(4),
    add column default_account_id uuid;
alter table payment_card add constraint card_last_four_check
    check (last_four_digits is null or last_four_digits ~ '^[0-9]{4}$');
alter table payment_card add constraint card_default_account_fk
    foreign key (wallet_id, default_account_id) references bank_account (wallet_id, id);
