{#
  One Vortex Produto per StockCode that was ever sold.
  - descricao: the most frequent Description of the code (it varies between lines), ties broken
    alphabetically so a rebuild never flips it.
  - tipo_produto: the seed categorias matches whole words of that description; the lowest prioridade
    wins (a CHRISTMAS CANDLE is Natal e Páscoa, a HEART MUG is Cozinha e Mesa), and no match is OUTROS.
  - valor_fornecedor: the median sale price divided by 1.35, because the Vortex adds a fixed 35% margin
    on every SAIDA, so the sale price it computes comes back close to the original. Two decimals, as
    produto.valor_fornecedor in the application, and never below 0.01.
#}
with descricoes as (
    select stock_code, description, count(*) as linhas
    from {{ ref('prata_vendas') }}
    where description is not null
    group by stock_code, description
),

descricao_frequente as (
    select stock_code, description as descricao
    from descricoes
    qualify row_number() over (partition by stock_code order by linhas desc, description) = 1
),

palavras as (
    select distinct d.stock_code, palavra
    from descricao_frequente as d,
        unnest(regexp_split_to_array(upper(d.descricao), '[^A-Z]+')) as t(palavra)
),

categoria as (
    select p.stock_code, c.tipo_produto
    from palavras as p
    inner join {{ ref('categorias') }} as c on c.palavra_chave = p.palavra
    qualify row_number() over (partition by p.stock_code order by c.prioridade, c.palavra_chave) = 1
),

precos as (
    select
        stock_code,
        quantile_cont(price, 0.5) as preco_mediano,
        sum(quantity) as quantidade_vendida,
        min(invoice_ts) as primeira_venda,
        max(invoice_ts) as ultima_venda
    from {{ ref('prata_vendas') }}
    group by stock_code
)

select
    p.stock_code as produto_id,
    coalesce(d.descricao, p.stock_code) as descricao,
    coalesce(c.tipo_produto, 'OUTROS') as tipo_produto,
    cast(round(p.preco_mediano, 3) as decimal(12, 3)) as preco_mediano,
    cast(greatest(round(p.preco_mediano / 1.35, 2), 0.01) as decimal(12, 2)) as valor_fornecedor,
    p.quantidade_vendida,
    p.primeira_venda,
    p.ultima_venda
from precos as p
left join descricao_frequente as d on d.stock_code = p.stock_code
left join categoria as c on c.stock_code = p.stock_code
