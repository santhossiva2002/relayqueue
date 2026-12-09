CREATE TABLE events (
  id UUID PRIMARY KEY,
  payload JSONB NOT NULL,
  status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','DELIVERED','FAILED')),
  cycle INTEGER NOT NULL DEFAULT 1,
  tried INTEGER NOT NULL DEFAULT 0,
  due_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX events_pending ON events (due_at, id) WHERE status = 'PENDING';
CREATE TABLE attempts (
  event_id UUID NOT NULL REFERENCES events(id),
  cycle INTEGER NOT NULL,
  attempt_no INTEGER NOT NULL,
  attempted_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  outcome TEXT NOT NULL,
  http_status INTEGER,
  PRIMARY KEY (event_id, cycle, attempt_no)
);
