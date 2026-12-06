CREATE TABLE auth_refresh_used (
    session_id uuid NOT NULL REFERENCES auth_session (id),
    token_hash char(64) NOT NULL,
    used_at timestamptz NOT NULL,
    PRIMARY KEY (session_id, token_hash)
);

CREATE TABLE login_attempt (
    email varchar(320) NOT NULL,
    origin varchar(100) NOT NULL,
    attempts integer NOT NULL CHECK (attempts > 0),
    window_start timestamptz NOT NULL,
    PRIMARY KEY (email, origin)
);
