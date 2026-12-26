CREATE TABLE requests (
 actor_id UUID NOT NULL REFERENCES users(id),
 key TEXT NOT NULL CHECK (length(key) BETWEEN 1 AND 100),
 canonical_request TEXT NOT NULL,
 status INTEGER NOT NULL,
 response_json JSONB NOT NULL,
 operation_id UUID NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 PRIMARY KEY(actor_id,key)
);
