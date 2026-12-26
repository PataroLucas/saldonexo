CREATE TABLE IF NOT EXISTS accounts (
 id UUID PRIMARY KEY,
 name TEXT NOT NULL,
 type TEXT NOT NULL CHECK (type IN ('ACCOUNT','POCKET')),
 balance NUMERIC(18,2) NOT NULL CHECK (balance >= 0)
);
CREATE TABLE IF NOT EXISTS transfers (
 id UUID PRIMARY KEY,
 source UUID NOT NULL REFERENCES accounts(id),
 destination UUID NOT NULL REFERENCES accounts(id),
 amount NUMERIC(18,2) NOT NULL CHECK (amount > 0),
 created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
 CHECK (source <> destination)
);
CREATE INDEX IF NOT EXISTS transfers_source_idx ON transfers(source,created_at);
CREATE INDEX IF NOT EXISTS transfers_destination_idx ON transfers(destination,created_at);
