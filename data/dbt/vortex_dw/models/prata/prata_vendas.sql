-- Sale lines: invoices that are not cancellations, with units leaving the shop
select *
from {{ ref('prata_linhas_fatura') }}
where not is_cancelamento
    and quantity > 0
