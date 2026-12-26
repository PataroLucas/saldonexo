CREATE TABLE IF NOT EXISTS users (
 id UUID PRIMARY KEY,
 login TEXT NOT NULL UNIQUE,
 password_hash TEXT NOT NULL
);
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS owner_id UUID REFERENCES users(id);
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS parent_id UUID;
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS goal NUMERIC(18,2);
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS currency CHAR(3);
ALTER TABLE accounts ADD COLUMN IF NOT EXISTS state TEXT NOT NULL DEFAULT 'LEGACY';
ALTER TABLE accounts ADD CONSTRAINT accounts_state_check CHECK (state IN ('LEGACY','ACTIVE'));
ALTER TABLE accounts ADD CONSTRAINT accounts_currency_check CHECK ((state='LEGACY') OR (currency='BRL' AND owner_id IS NOT NULL));
ALTER TABLE accounts ADD CONSTRAINT accounts_id_owner_unique UNIQUE(id,owner_id);
ALTER TABLE accounts ADD CONSTRAINT accounts_parent_owner_fk FOREIGN KEY(parent_id,owner_id) REFERENCES accounts(id,owner_id);
ALTER TABLE transfers ALTER COLUMN source DROP NOT NULL;
ALTER TABLE transfers ADD COLUMN IF NOT EXISTS kind TEXT NOT NULL DEFAULT 'LEGACY';
ALTER TABLE transfers ADD COLUMN IF NOT EXISTS actor_id UUID REFERENCES users(id);
ALTER TABLE transfers ADD COLUMN IF NOT EXISTS currency CHAR(3);
ALTER TABLE transfers ADD CONSTRAINT transfers_kind_check CHECK (kind IN ('LEGACY','DEMO_DEPOSIT','RESERVE','REDEEM','TRANSFER'));
ALTER TABLE transfers ADD CONSTRAINT transfers_legacy_shape CHECK (
 (kind='LEGACY' AND currency IS NULL AND actor_id IS NULL) OR
 (kind='DEMO_DEPOSIT' AND source IS NULL AND destination IS NOT NULL AND currency='BRL' AND actor_id IS NOT NULL) OR
 (kind IN ('RESERVE','REDEEM','TRANSFER') AND source IS NOT NULL AND destination IS NOT NULL AND source<>destination AND currency='BRL' AND actor_id IS NOT NULL)
);
CREATE UNIQUE INDEX IF NOT EXISTS transfers_one_demo_deposit_per_actor ON transfers(actor_id) WHERE kind='DEMO_DEPOSIT';
