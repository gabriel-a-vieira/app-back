-- Quem cancelou e quando (base para os relatorios de cancelamento).
-- Cancelamentos anteriores a esta versao ficam nulos: a informacao nunca foi gravada.
ALTER TABLE appointment
    ADD COLUMN IF NOT EXISTS cancelled_at TIMESTAMP;

ALTER TABLE appointment
    ADD COLUMN IF NOT EXISTS cancelled_by VARCHAR(20);

ALTER TABLE appointment
    ADD COLUMN IF NOT EXISTS cancelled_by_user_id VARCHAR(38);
