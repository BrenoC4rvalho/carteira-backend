alter table card_series_exception add column target_closing_month varchar(7);
alter table card_series_exception add constraint card_exception_closing_month_format
    check (target_closing_month is null or target_closing_month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$');
