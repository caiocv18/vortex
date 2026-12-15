{#
  Weekly sales per product on the shifted calendar (weeks start on Monday): what the weekly
  forecast and the batch anomaly detection read. Only weeks with a movement appear. The load through the
  API (DAG retail_carga) reads fct_movimento instead: the weeks here move with every build.
#}
select
    f.produto_id || '|' || cast(date_trunc('week', f.data_vitrine) as date) as venda_semanal_id,
    f.produto_id,
    cast(date_trunc('week', f.data_vitrine) as date) as semana_inicio,
    p.tipo_produto,
    p.valor_fornecedor,
    coalesce(sum(f.quantidade) filter (where f.tipo_movimento = 'SAIDA'), 0) as quantidade_vendida,
    coalesce(sum(f.quantidade) filter (where f.tipo_movimento = 'ENTRADA'), 0) as quantidade_devolvida,
    coalesce(sum(f.quantidade * f.valor_unitario) filter (where f.tipo_movimento = 'SAIDA'), 0)
        as receita_bruta,
    count(distinct f.invoice) filter (where f.tipo_movimento = 'SAIDA') as faturas
from {{ ref('fct_movimento') }} as f
inner join {{ ref('dim_produto') }} as p on p.produto_id = f.produto_id
group by f.produto_id, date_trunc('week', f.data_vitrine), p.tipo_produto, p.valor_fornecedor
