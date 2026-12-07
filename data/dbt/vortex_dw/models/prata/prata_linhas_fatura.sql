{#
  Typed, deduplicated invoice lines of real products.
  - Types: InvoiceDate from the Excel serial to a timestamp rounded to the second; Price to three
    decimals (one product sells at 0.001); StockCode trimmed and upper-cased ('m' is the same 'M').
  - Duplicates: the two sheets overlap on 2010-12-01 to 2010-12-09 (22,523 identical lines), and each
    sheet also repeats lines; one line is kept per identical content, the older sheet first.
  - Filters, after deduplication: price above zero, and no service lines (postage, fees, manual entries,
    vouchers), listed in the seed stock_codes_servico plus every gift_* voucher code.
#}
with typed as (
    select
        source_sheet,
        trim(invoice) as invoice,
        upper(trim(stock_code)) as stock_code,
        nullif(trim(description), '') as description,
        cast(cast(quantity as double) as integer) as quantity,
        timestamp '1899-12-30'
            + to_seconds(cast(round(cast(invoice_date as double) * 86400) as bigint)) as invoice_ts,
        cast(round(cast(price as double), 3) as decimal(12, 3)) as price,
        cast(cast(customer_id as double) as bigint) as customer_id,
        trim(country) as country
    from {{ ref('bronze_online_retail') }}
),

keyed as (
    select
        md5(concat_ws('|',
            invoice, stock_code, coalesce(description, ''), quantity, invoice_ts, price,
            coalesce(cast(customer_id as varchar), ''), country
        )) as linha_id,
        *
    from typed
),

deduplicated as (
    select *
    from keyed
    qualify row_number() over (partition by linha_id order by source_sheet) = 1
)

select
    linha_id,
    source_sheet,
    invoice,
    starts_with(invoice, 'C') as is_cancelamento,
    stock_code,
    description,
    quantity,
    invoice_ts,
    price,
    customer_id,
    country
from deduplicated
where price > 0
    and stock_code not in (select upper(stock_code) from {{ ref('stock_codes_servico') }})
    and not starts_with(stock_code, 'GIFT_')
