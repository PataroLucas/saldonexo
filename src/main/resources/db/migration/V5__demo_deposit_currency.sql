ALTER TABLE transfers DROP CONSTRAINT transfers_legacy_shape;
ALTER TABLE transfers ADD CONSTRAINT transfers_legacy_shape CHECK (
 (kind='LEGACY' AND currency IS NULL AND actor_id IS NULL) OR
 (kind='DEMO_DEPOSIT' AND source IS NULL AND destination IS NOT NULL
  AND currency IS NOT NULL AND currency IN ('BRL','USD') AND actor_id IS NOT NULL) OR
 (kind IN ('RESERVE','REDEEM','TRANSFER') AND source IS NOT NULL AND destination IS NOT NULL
  AND source<>destination AND currency IS NOT NULL AND currency IN ('BRL','USD') AND actor_id IS NOT NULL)
);
DROP INDEX transfers_one_demo_deposit_per_actor;
CREATE UNIQUE INDEX transfers_one_demo_deposit_per_actor_currency
 ON transfers(actor_id,currency) WHERE kind='DEMO_DEPOSIT';
