ALTER TABLE accounts DROP CONSTRAINT accounts_currency_check;
ALTER TABLE accounts ADD CONSTRAINT accounts_currency_check
 CHECK (state='LEGACY' OR (currency IS NOT NULL AND currency IN ('BRL','USD') AND owner_id IS NOT NULL));
ALTER TABLE accounts ADD CONSTRAINT accounts_active_shape_check CHECK (
 state='LEGACY' OR
 (state='ACTIVE' AND owner_id IS NOT NULL AND currency IN ('BRL','USD') AND
  ((type='ACCOUNT' AND parent_id IS NULL AND goal IS NULL) OR
   (type='POCKET' AND parent_id IS NOT NULL AND goal IS NOT NULL AND goal > 0)))
);
ALTER TABLE accounts ADD CONSTRAINT accounts_id_owner_currency_unique UNIQUE(id,owner_id,currency);
ALTER TABLE accounts ADD CONSTRAINT accounts_id_currency_unique UNIQUE(id,currency);
ALTER TABLE accounts ADD CONSTRAINT accounts_parent_owner_currency_fk
 FOREIGN KEY(parent_id,owner_id,currency) REFERENCES accounts(id,owner_id,currency);

ALTER TABLE transfers DROP CONSTRAINT transfers_legacy_shape;
ALTER TABLE transfers ADD CONSTRAINT transfers_legacy_shape CHECK (
 (kind='LEGACY' AND currency IS NULL AND actor_id IS NULL) OR
 (kind='DEMO_DEPOSIT' AND source IS NULL AND destination IS NOT NULL AND currency IS NOT NULL AND currency='BRL' AND actor_id IS NOT NULL) OR
 (kind IN ('RESERVE','REDEEM','TRANSFER') AND source IS NOT NULL AND destination IS NOT NULL
  AND source<>destination AND currency IS NOT NULL AND currency IN ('BRL','USD') AND actor_id IS NOT NULL)
);
ALTER TABLE transfers ADD CONSTRAINT transfers_source_currency_fk FOREIGN KEY(source,currency) REFERENCES accounts(id,currency);
ALTER TABLE transfers ADD CONSTRAINT transfers_destination_currency_fk FOREIGN KEY(destination,currency) REFERENCES accounts(id,currency);
