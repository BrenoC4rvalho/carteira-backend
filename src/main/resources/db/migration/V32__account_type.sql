alter table bank_account add column account_type varchar(32) not null default 'CHECKING'
    check (account_type in ('CHECKING', 'INVESTMENT', 'EMERGENCY_RESERVE'));
