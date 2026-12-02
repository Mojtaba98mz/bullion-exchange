-- One PostgreSQL server locally, but a separate database and user per service: no service reads another's tables.
CREATE USER ledger WITH PASSWORD 'ledger';
CREATE DATABASE ledger OWNER ledger;
CREATE USER trading WITH PASSWORD 'trading';
CREATE DATABASE trading OWNER trading;
