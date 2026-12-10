alter table cash_transaction add column reversal_of_id uuid;
alter table cash_transaction alter column description type varchar(265);
alter table cash_transaction drop constraint cash_expense_goal_check;
alter table cash_transaction add constraint cash_expense_goal_check
    check (kind <> 'EXPENSE' or goal_code is not null or reversal_of_id is not null);
alter table cash_transaction add constraint cash_reversal_origin_fk
    foreign key (wallet_id, reversal_of_id) references cash_transaction (wallet_id, id);
create unique index cash_reversal_once on cash_transaction(wallet_id, reversal_of_id)
    where reversal_of_id is not null;
