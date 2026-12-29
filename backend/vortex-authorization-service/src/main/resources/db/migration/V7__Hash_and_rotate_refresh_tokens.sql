-- O refresh token deixa de ser gravado em claro e passa a ser trocado a cada uso (ADR 0022).
-- As sessões abertas caem: o token em claro sai do banco, e quem estava logado entra de novo com a senha.
DELETE FROM auth.refresh_tokens;

-- A unique constraint e o índice idx_refresh_tokens_token saem junto com a coluna.
ALTER TABLE auth.refresh_tokens DROP COLUMN token;

ALTER TABLE auth.refresh_tokens
    ADD COLUMN token_hash VARCHAR(64) NOT NULL, -- SHA-256 em hexadecimal
    ADD COLUMN family_id UUID NOT NULL,         -- um por login ou cadastro; é o sessionId dos eventos
    ADD COLUMN rotated_at TIMESTAMP WITH TIME ZONE,
    ADD CONSTRAINT refresh_tokens_token_hash_key UNIQUE (token_hash);

CREATE INDEX idx_refresh_tokens_family_id ON auth.refresh_tokens(family_id);
