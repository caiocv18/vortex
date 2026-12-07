{#
  Both sheets of the workbook as they come: every cell read as text (all_varchar), so no row is lost to
  type inference. Invoice and StockCode mix numbers and letters, InvoiceDate arrives as the Excel date
  serial and Price as the full binary float; prata casts all of them.
#}
{% set sheets = ['Year 2009-2010', 'Year 2010-2011'] %}

{% for sheet in sheets %}
select
    '{{ sheet }}' as source_sheet,
    "Invoice" as invoice,
    "StockCode" as stock_code,
    "Description" as description,
    "Quantity" as quantity,
    "InvoiceDate" as invoice_date,
    "Price" as price,
    "Customer ID" as customer_id,
    "Country" as country
from read_xlsx('{{ var("retail_xlsx") }}', sheet = '{{ sheet }}', all_varchar = true)
{% if not loop.last %}union all{% endif %}
{% endfor %}
