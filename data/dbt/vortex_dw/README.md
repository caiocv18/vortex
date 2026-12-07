# vortex_dw

A dbt project on a local DuckDB file that turns the Online Retail II dataset into the demo data of the Vortex. The Airflow DAG `retail_ingest` ([data/airflow](../../airflow/README.md)) downloads the source, runs `dbt build` from a venv of its own inside the Airflow image (dbt and Airflow pin conflicting dependencies) and emits the Asset `retail_raw`.

## Source and license

Chen, Daqing (2012). *Online Retail II* [Dataset]. UCI Machine Learning Repository. <https://doi.org/10.24432/C5CG6D>. Licensed under [Creative Commons Attribution 4.0 International (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/).

The DAG downloads the zip from `https://archive.ics.uci.edu/static/public/502/online+retail+ii.zip` into `data/raw/` (git-ignored) and refuses any file whose SHA-256 differs from the one measured on 2026-12-07, since a new file would change every count below. The models type, deduplicate and filter the lines; nothing else is changed in the data.

## Layers

| Schema | Model | What it holds | Rows (2026-12-07) |
|---|---|---|---|
| `bronze` | `bronze_online_retail` | Both sheets of the workbook as text, read with `read_xlsx` of DuckDB's `excel` extension (`all_varchar`, so type inference never drops a line) | 1,067,371 |
| `prata` | `prata_linhas_fatura` | Typed lines, one per identical content, price above zero, no service codes | 1,021,254 |
| `prata` | `prata_vendas` | Lines of invoices that are not cancellations | 1,003,340 |
| `prata` | `prata_devolucoes` | Lines of cancelled invoices (Invoice starting with C) | 17,914 |
| `ref` | `stock_codes_servico` (seed) | Codes that are not products: postage, fees, discounts, manual entries, samples, tests | 17 |

What prata removes, measured on the file:

- **Duplicates**: 34,335 lines repeat another line exactly, 22,523 of them because both sheets hold 2010-12-01 to 2010-12-09. One copy is kept, from the older sheet.
- **Price at or below zero**: stock adjustments and bad-debt entries.
- **Service lines**: the codes in `seeds/stock_codes_servico.csv` plus every `gift_*` voucher. `DCGS*` codes are real products of the online shop and stay.

The workbook's headers are `Invoice`, `StockCode`, `Description`, `Quantity`, `InvoiceDate`, `Price`, `Customer ID` and `Country` (the UCI page says `InvoiceNo` and `UnitPrice`). With `all_varchar`, `InvoiceDate` arrives as the Excel serial (days since 1899-12-30) and `Price` as the full binary float, so prata rounds the date to the second and the price to three decimals (one product sells at 0.001).

## Tests

`dbt build` runs every test: `not_null`, `unique` on `linha_id` (the MD5 of the typed line), `accepted_values` on the sheet, and two generic tests in `tests/generic/`: `row_count_equals` (bronze holds exactly 1,067,371 rows) and `expression_is_true` (prices above zero, sales never on a C invoice and always with positive units, returns always on a C invoice with negative units).

## Run outside Airflow

The DAG is the normal path. To iterate on a model, create a venv from the same lock and point it at the files the DAG wrote:

```bash
uv venv -p 3.12 /tmp/dbt-venv && VIRTUAL_ENV=/tmp/dbt-venv uv pip install --require-hashes -r data/dbt/requirements.txt
cd data/dbt/vortex_dw
DBT_PROFILES_DIR=. /tmp/dbt-venv/bin/dbt build      # reads ../../raw, writes ../../warehouse/vortex_dw.duckdb
```

Stop the DAG first: DuckDB takes one writer per file, which is also why every Airflow task that writes to the warehouse runs in the pool `duckdb_writer` (1 slot).

## Dependencies

`data/dbt/requirements.in` holds the top-level pins and `requirements.txt` is compiled from it with hashes (`uv pip compile`, command in its header); the image installs it with `--require-hashes --only-binary :all:`. dbt-core stays on 1.11: 1.12 needs `dbt-core-experimental-parser`, published as an sdist only.
