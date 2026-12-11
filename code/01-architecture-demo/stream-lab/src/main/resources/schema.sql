DROP TABLE IF EXISTS processed_event;

CREATE TABLE processed_event (
    event_id VARCHAR(64) NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    consumer_name VARCHAR(64) NOT NULL,
    processed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id, consumer_name)
);