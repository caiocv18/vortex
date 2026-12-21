-- Unusual withdrawals and the delivery of alerts to a webhook (ADR 0017). Same SQL for H2 and PostgreSQL 18.

-- The withdrawals already handled are the history the rule compares with; null on inbound and on older rows
ALTER TABLE movimento_processado ADD COLUMN produto_id BIGINT;
ALTER TABLE movimento_processado ADD COLUMN quantidade_saida INTEGER;
CREATE INDEX ix_processado_produto ON movimento_processado (produto_id, movimento_id DESC);

ALTER TABLE alerta_estoque ADD COLUMN quantidade_saida INTEGER;
ALTER TABLE alerta_estoque ADD COLUMN limite_saida INTEGER;
-- Alerts from before this migration are never sent
ALTER TABLE alerta_estoque ADD COLUMN notificacao VARCHAR(20) DEFAULT 'DESLIGADA' NOT NULL;
ALTER TABLE alerta_estoque ADD COLUMN notificado_em TIMESTAMP WITH TIME ZONE;

-- One movement can be an unusual withdrawal and also take the product out of stock
ALTER TABLE alerta_estoque DROP CONSTRAINT uk_alerta_movimento;
ALTER TABLE alerta_estoque ADD CONSTRAINT uk_alerta_movimento_nivel UNIQUE (movimento_id, nivel);

CREATE INDEX ix_alerta_notificacao ON alerta_estoque (notificacao, id);
CREATE INDEX ix_alerta_produto_nivel ON alerta_estoque (produto_id, nivel, criado_em DESC);
