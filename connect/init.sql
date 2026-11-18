-- Demo table captured by the connector (loaded by the postgres container on first start).
CREATE TABLE IF NOT EXISTS public.customers (
    id    SERIAL PRIMARY KEY,
    name  TEXT NOT NULL,
    email TEXT NOT NULL
);
ALTER TABLE public.customers REPLICA IDENTITY FULL;
