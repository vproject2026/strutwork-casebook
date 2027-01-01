-- Three tables that never join: each stands for a separate system with its own view of an order.
create table orders (reference varchar(40) primary key, status varchar(12) not null, amount_cents bigint not null);
create table payments (reference varchar(40) primary key, status varchar(12) not null, amount_cents bigint not null);
create table reservations (reference varchar(40) primary key, status varchar(12) not null, sku varchar(40) not null, quantity bigint not null);
