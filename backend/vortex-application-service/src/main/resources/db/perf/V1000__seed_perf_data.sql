-- Dados do teste de carga (perfil perf, location classpath:db/perf; ver load/README.md).
-- Troca os 20 produtos e os 20 movimentos da V2 por 2.000 produtos e 20.000 movimentos, e mantém os 10 tipos.
-- Só para banco descartável: os DELETE abaixo levam tudo o que houver nas duas tabelas.
--
-- Nada aqui usa random() nem a hora do relógio: cada valor sai do número da linha, então todo banco novo recebe
-- as mesmas linhas e duas rodadas de carga medem a mesma coisa. PerfProfileSeedTest confere as contagens e as
-- somas de controle; quem mudar uma fórmula muda aquelas somas e invalida a linha de base de docs/performance.
--
-- Versão 1000 para ficar depois de qualquer V<n> de db/migration/postgres por muito tempo. Uma V3 que chegue a um
-- banco que já tem a 1000 ficaria fora de ordem para o Flyway: recrie o banco de carga em vez de migrá-lo.

DELETE FROM movimento_estoque;
DELETE FROM produto;

-- 2.000 produtos, 200 em cada um dos 10 tipos. valor_fornecedor de 10,00 a 154,00 em passos de 1,50.
INSERT INTO produto (id, descricao, valor_fornecedor, quantidade_em_estoque, tipo_produto_id)
SELECT g,
       'Perf product ' || LPAD(g::text, 4, '0'),
       10.00 + (g % 97) * 1.50,
       100,
       ((g - 1) % 10) + 1
FROM generate_series(1, 2000) AS g;

-- 20.000 movimentos, 10 por produto, em 10 voltas de 2.000: as voltas pares são entradas, as ímpares, saídas.
-- Um minuto entre um movimento e o seguinte, a partir de uma data fixa.
-- Entradas: sem valor de venda
INSERT INTO movimento_estoque (id, data_movimento, tipo_movimentacao, quantidade_movimentada, valor_venda, produto_id)
SELECT g,
       TIMESTAMP '2026-01-01 00:00:00' + g * INTERVAL '1 minute',
       'ENTRADA',
       20,
       NULL,
       ((g - 1) % 2000) + 1
FROM generate_series(1, 20000) AS g
WHERE ((g - 1) / 2000) % 2 = 0;

-- Saídas: de 1 a 5 unidades conforme o produto, vendidas a 35% acima do valor do fornecedor
INSERT INTO movimento_estoque (id, data_movimento, tipo_movimentacao, quantidade_movimentada, valor_venda, produto_id)
SELECT g,
       TIMESTAMP '2026-01-01 00:00:00' + g * INTERVAL '1 minute',
       'SAIDA',
       (p.id % 5) + 1,
       ROUND(p.valor_fornecedor * 1.35, 2),
       p.id
FROM generate_series(1, 20000) AS g
JOIN produto p ON p.id = ((g - 1) % 2000) + 1
WHERE ((g - 1) / 2000) % 2 = 1;

-- Como na V2: o setval só avança cada sequence até o MAX(id), nunca para trás
SELECT setval('produto_seq', m) FROM (SELECT MAX(id) AS m FROM produto) x
WHERE m >= (SELECT last_value FROM produto_seq);
SELECT setval('movimento_estoque_seq', m) FROM (SELECT MAX(id) AS m FROM movimento_estoque) x
WHERE m >= (SELECT last_value FROM movimento_estoque_seq);
