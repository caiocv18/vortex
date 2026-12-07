-- Returns: lines of cancelled invoices (Invoice starting with C), units coming back to the shop
select *
from {{ ref('prata_linhas_fatura') }}
where is_cancelamento
