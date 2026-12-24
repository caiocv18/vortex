-- Mensagens da fila de movimentos que já viraram movimento. O SQS pode entregar a mesma mais de uma vez, e a chave
-- primária é o que barra a segunda, mesmo quando as duas chegam ao mesmo tempo. Sem ligação com o movimento de propósito:
-- a marca tem de sobreviver à exclusão dele, ou a repetição recriaria o que uma pessoa desfez.
CREATE TABLE operacao_processada (
    operation_id VARCHAR(36) NOT NULL,
    processada_em TIMESTAMP(6) NOT NULL,
    CONSTRAINT pk_operacao_processada PRIMARY KEY (operation_id)
);
