-- Previsões semanais de demanda, gravadas em lote por quem roda o modelo. É uma por produto, semana e modelo: o lote que
-- volta atualiza a linha. A FK apaga em cascata porque a previsão não é histórico: ela não pode segurar a exclusão do
-- produto, como um movimento segura.

-- O incremento é o allocationSize da entidade: um lote de 1.000 busca 20 números, e não 1.000
CREATE SEQUENCE previsao_semanal_seq START WITH 1 INCREMENT BY 50;

-- O índice do UNIQUE começa por produto_id, então também serve à consulta por produto e à exclusão em cascata
CREATE TABLE previsao_semanal (
    id BIGINT NOT NULL,
    produto_id BIGINT NOT NULL,
    semana DATE NOT NULL,
    modelo VARCHAR(100) NOT NULL,
    quantidade_prevista NUMERIC(12, 2) NOT NULL,
    limite_inferior NUMERIC(12, 2) NOT NULL,
    limite_superior NUMERIC(12, 2) NOT NULL,
    gerado_em TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_previsao_semanal PRIMARY KEY (id),
    CONSTRAINT uk_previsao_semanal_produto_semana_modelo UNIQUE (produto_id, semana, modelo),
    CONSTRAINT fk_previsao_semanal_produto FOREIGN KEY (produto_id) REFERENCES produto (id) ON DELETE CASCADE
);
