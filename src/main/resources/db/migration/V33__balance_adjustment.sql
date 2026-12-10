create table bank_balance_adjustment (
    id uuid primary key,
    wallet_id uuid not null,
    account_id uuid not null,
    reason varchar(500) not null,
    foreign key (wallet_id, account_id) references bank_account (wallet_id, id)
);
