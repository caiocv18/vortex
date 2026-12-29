-- POST de movimento com Idempotency-Key (emenda do ADR 0016): a chave repetida devolve o movimento que já existe. Ela é
-- única por usuário, para ninguém receber o movimento de outra pessoa. produto_id e movimento_id ficam sem FK de propósito,
-- como em reposicao: a chave tem de sobreviver à exclusão do movimento, ou a repetição recriaria o que uma pessoa desfez.
CREATE SEQUENCE movimento_idempotente_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE movimento_idempotente (
    id BIGINT NOT NULL,
    usuario VARCHAR(255) NOT NULL,
    chave_idempotencia UUID NOT NULL,
    produto_id BIGINT NOT NULL,
    tipo_movimentacao VARCHAR(255) NOT NULL,
    quantidade INTEGER NOT NULL,
    criado_em TIMESTAMP(6) NOT NULL,
    movimento_id BIGINT,
    CONSTRAINT pk_movimento_idempotente PRIMARY KEY (id),
    CONSTRAINT uk_movimento_idempotente_usuario_chave UNIQUE (usuario, chave_idempotencia),
    CONSTRAINT ck_movimento_idempotente_tipo_movimentacao CHECK (tipo_movimentacao IN ('ENTRADA', 'SAIDA'))
);
