ALTER TABLE users
    ADD COLUMN username VARCHAR(100),
    ADD COLUMN password_hash VARCHAR(255),
    ADD COLUMN local_demo BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX users_normalized_email_unique ON users (lower(email));
CREATE UNIQUE INDEX users_normalized_username_unique ON users (lower(username));
