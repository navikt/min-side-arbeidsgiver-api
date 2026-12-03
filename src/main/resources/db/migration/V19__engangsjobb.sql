create table engangsjobb (
    navn    text        primary key,
    startet timestamptz not null default now()
);
