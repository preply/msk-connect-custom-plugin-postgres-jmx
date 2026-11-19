CREATE TABLE public.customers (
    id         SERIAL PRIMARY KEY,
    name       TEXT NOT NULL,
    email      TEXT,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Needed so UPDATE/DELETE events carry the full old row
ALTER TABLE public.customers REPLICA IDENTITY FULL;

CREATE TABLE public.db_connection_test (
    id      INT PRIMARY KEY,
    comment TEXT
);
