-- Reposições pedidas por agentes pelo MCP (ADR 0016). produto_id e movimento_id ficam sem FK de propósito: a chave de
-- idempotência tem de sobreviver à exclusão do movimento, ou a repetição recriaria uma entrada desfeita.
CREATE SEQUENCE reposicao_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE reposicao (
    id BIGINT NOT NULL,
    chave_idempotencia VARCHAR(100) NOT NULL,
    produto_id BIGINT NOT NULL,
    quantidade INTEGER NOT NULL,
    justificativa VARCHAR(500) NOT NULL,
    usuario VARCHAR(255) NOT NULL,
    criada_em TIMESTAMP(6) NOT NULL,
    movimento_id BIGINT,
    CONSTRAINT pk_reposicao PRIMARY KEY (id),
    CONSTRAINT uk_reposicao_chave_idempotencia UNIQUE (chave_idempotencia)
);
