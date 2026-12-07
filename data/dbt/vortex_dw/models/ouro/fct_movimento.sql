{#
  Stock movements in the Vortex's terms: a sale line leaves stock (SAIDA), a return comes back
  (ENTRADA). Returns of a code that was never sold have no Produto and stay out.

  data_vitrine moves every date forward by the same whole number of weeks, so the newest week of the
  source lands on the week of data_referencia (the build date unless the var is set) and every
  movement keeps its weekday and its distance to Christmas. The last days of the series may fall later
  in the current week than today.
#}
{% set data_referencia = var('data_referencia', run_started_at.strftime('%Y-%m-%d')) %}

with movimentos as (
    select linha_id, invoice, stock_code, 'SAIDA' as tipo_movimento, quantity as quantidade, price, invoice_ts
    from {{ ref('prata_vendas') }}
    union all
    select linha_id, invoice, stock_code, 'ENTRADA', -quantity, price, invoice_ts
    from {{ ref('prata_devolucoes') }}
),

deslocamento as (
    select date_diff(
        'week',
        date_trunc('week', max(invoice_ts)),
        date_trunc('week', cast('{{ data_referencia }}' as date))
    ) as semanas
    from movimentos
)

select
    m.linha_id as movimento_id,
    m.stock_code as produto_id,
    m.tipo_movimento,
    m.quantidade,
    m.price as valor_unitario,
    m.invoice,
    m.invoice_ts as data_original,
    m.invoice_ts + to_weeks(cast(d.semanas as integer)) as data_vitrine,
    d.semanas as semanas_deslocadas
from movimentos as m
cross join deslocamento as d
inner join {{ ref('dim_produto') }} as p on p.produto_id = m.stock_code
