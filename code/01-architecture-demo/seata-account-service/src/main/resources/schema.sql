DROP TABLE IF EXISTS tcc_account_log;
DROP TABLE IF EXISTS account;

CREATE TABLE account (
    id BIGINT PRIMARY KEY,
    available_balance DECIMAL(19, 2) NOT NULL,
    frozen_balance DECIMAL(19, 2) NOT NULL
);

INSERT INTO account (id, available_balance, frozen_balance)
VALUES (1, 1000.00, 0.00);

CREATE TABLE tcc_account_log (
    xid VARCHAR(128) PRIMARY KEY,
    amount DECIMAL(19, 2) NOT NULL,
    status VARCHAR(32) NOT NULL
);