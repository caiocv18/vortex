-- O que o chat do estoque enxerga (ADR 0021): três views, lidas pelo role vortex_chat_ro. A view roda com os direitos do
-- dono dela, então o role lê o resultado sem ter acesso às tabelas. Quem concede a leitura é o afterMigrate, porque o role
-- nasce fora do Flyway e pode não existir ainda.
-- O SqlGuard lista estas mesmas colunas. E uma migração que mude o tipo de uma coluna usada aqui tem de apagar e recriar
-- a view, ou o PostgreSQL recusa o ALTER TABLE.

CREATE VIEW v_saldo_produto AS
SELECT p.id AS produto_id,
       p.descricao,
       t.nome AS tipo_produto,
       p.valor_fornecedor,
       p.quantidade_em_estoque
FROM produto p
JOIN tipo_produto t ON t.id = p.tipo_produto_id;

CREATE VIEW v_movimentos AS
SELECT m.id AS movimento_id,
       m.data_movimento,
       m.tipo_movimentacao,
       m.quantidade_movimentada,
       m.valor_venda,
       m.produto_id,
       p.descricao AS produto_descricao
FROM movimento_estoque m
JOIN produto p ON p.id = m.produto_id;

-- A mesma conta de ProdutoRepository.lucroPorProduto, o GET /api/relatorios/lucro-por-produto: mudou uma, muda a outra
CREATE VIEW v_lucro_produto AS
SELECT p.id AS produto_id,
       p.descricao,
       COALESCE(SUM(m.quantidade_movimentada), 0) AS total_unidades_vendidas,
       COALESCE(SUM(m.valor_venda * m.quantidade_movimentada), 0) AS receita_total,
       COALESCE(SUM(m.valor_venda * m.quantidade_movimentada), 0)
           - COALESCE(SUM(p.valor_fornecedor * m.quantidade_movimentada), 0) AS lucro_total
FROM produto p
LEFT JOIN movimento_estoque m ON m.produto_id = p.id AND m.tipo_movimentacao = 'SAIDA'
GROUP BY p.id, p.descricao, p.valor_fornecedor;
