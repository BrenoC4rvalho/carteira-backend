create table card_series_metadata_revision (
    id uuid primary key,
    wallet_id uuid not null,
    series_id uuid not null,
    start_index integer not null check (start_index > 0),
    revision_number bigint not null,
    individual boolean not null,
    description varchar(255) not null,
    goal_code varchar(40) not null,
    category_id uuid,
    subcategory_id uuid,
    foreign key (wallet_id, series_id) references card_purchase_series (wallet_id, id),
    foreign key (wallet_id, category_id) references category (wallet_id, id),
    foreign key (wallet_id, category_id, subcategory_id) references subcategory (wallet_id, category_id, id)
);
