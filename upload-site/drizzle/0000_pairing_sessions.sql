CREATE TABLE pairing_sessions (
  id TEXT PRIMARY KEY,
  mac TEXT NOT NULL,
  code_hash TEXT NOT NULL,
  token_hash TEXT NOT NULL,
  public_key TEXT NOT NULL,
  expires INTEGER NOT NULL,
  envelope TEXT,
  UNIQUE(mac, code_hash)
);
--> statement-breakpoint
CREATE INDEX pairing_expiry ON pairing_sessions(expires);
