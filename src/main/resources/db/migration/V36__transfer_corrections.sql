create table bank_transfer_correction (
    id uuid primary key,
    wallet_id uuid not null,
    transfer_id uuid not null,
    replacement_id uuid not null unique,
    foreign key (wallet_id, transfer_id) references bank_transfer (wallet_id, id)
);
