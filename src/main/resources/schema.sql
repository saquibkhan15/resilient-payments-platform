CREATE TABLE IF NOT EXISTS inventory (
  sku VARCHAR(80) PRIMARY KEY,
  available INTEGER NOT NULL CHECK (available >= 0),
  price_cents BIGINT NOT NULL CHECK (price_cents > 0),
  outage_quota INTEGER NOT NULL DEFAULT 0,
  outage_reserved INTEGER NOT NULL DEFAULT 0 CHECK (outage_reserved >= 0)
);
CREATE TABLE IF NOT EXISTS demo_control (
  id INTEGER PRIMARY KEY,
  mode VARCHAR(40) NOT NULL,
  outage BOOLEAN NOT NULL
);
CREATE TABLE IF NOT EXISTS orders (
  id VARCHAR(36) PRIMARY KEY,
  checkout_key VARCHAR(100) NOT NULL UNIQUE,
  sku VARCHAR(80) NOT NULL REFERENCES inventory(sku),
  quantity INTEGER NOT NULL CHECK (quantity > 0),
  amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
  status VARCHAR(40) NOT NULL,
  reserved BOOLEAN NOT NULL,
  outage_reservation BOOLEAN NOT NULL,
  expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
  current_payment VARCHAR(36)
);
CREATE TABLE IF NOT EXISTS payments (
  id VARCHAR(36) PRIMARY KEY,
  order_id VARCHAR(36) NOT NULL REFERENCES orders(id),
  status VARCHAR(40) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE IF NOT EXISTS provider_payments (
  reference VARCHAR(36) PRIMARY KEY,
  amount_cents BIGINT NOT NULL,
  status VARCHAR(40) NOT NULL,
  charge_count INTEGER NOT NULL CHECK (charge_count BETWEEN 0 AND 1)
);
CREATE TABLE IF NOT EXISTS recovery_jobs (
  payment_id VARCHAR(36) PRIMARY KEY REFERENCES payments(id),
  state VARCHAR(20) NOT NULL,
  due_at TIMESTAMP WITH TIME ZONE NOT NULL,
  lease_until TIMESTAMP WITH TIME ZONE,
  lease_token VARCHAR(36),
  poll_count INTEGER NOT NULL DEFAULT 0,
  failures INTEGER NOT NULL DEFAULT 0,
  last_error VARCHAR(100)
);
CREATE TABLE IF NOT EXISTS outbox (
  id VARCHAR(36) PRIMARY KEY,
  order_id VARCHAR(36) NOT NULL REFERENCES orders(id),
  event_type VARCHAR(40) NOT NULL,
  delivered BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  UNIQUE(order_id, event_type)
);
CREATE TABLE IF NOT EXISTS fulfilments (
  order_id VARCHAR(36) PRIMARY KEY REFERENCES orders(id),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE IF NOT EXISTS refund_requests (
  order_id VARCHAR(36) PRIMARY KEY REFERENCES orders(id),
  status VARCHAR(40) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
