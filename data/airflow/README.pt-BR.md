# Airflow local

Apache Airflow 3.4 em Docker para o módulo de dados ([ADR 0008](../../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md): o Cloud Composer cobra por hora, então o orquestrador roda local). Usa o LocalExecutor no lugar da stack Celery oficial (Redis, worker e Flower pedem uns 4 GB), para caber na VM WSL de 6 GB ao lado do Vortex leve e do Kafka.

| Serviço | Papel | Limite de memória |
|---|---|---|
| `airflow-postgres` | Banco de metadados (Postgres 16, sem porta publicada: a 5432 é do `vortex-auth-db`) | 256 MB |
| `airflow-apiserver` | UI e API REST em `http://localhost:8090` (a 8080 é do backend principal), 1 worker | 768 MB |
| `airflow-scheduler` | Scheduler e LocalExecutor, `parallelism` 4; toda task roda aqui | 1536 MB |
| `airflow-dag-processor` | Lê a pasta `dags/` | 384 MB |
| `airflow-triggerer` | Tasks deferrable | 256 MB |
| `airflow-init` | Migra o banco, passa `logs/`, `data/raw`, `data/warehouse` e `data/artifacts` para o `AIRFLOW_UID` e cria o pool `duckdb_writer` (1 slot), depois sai | nenhum |

A imagem (`Dockerfile`, `airflow-local:3.4.0`, 3,6 GB) é a `apache/airflow:3.4.0-python3.12` mais os providers Amazon, Apache Kafka, Apache Beam 6.3.1 e Google 22.8.0, instalados com as constraints 3.4.0 do Airflow. Essas constraints foram fechadas para o `apache-beam==2.78.0rc1`, e o `data/pipeline` fixa `apache-beam[gcp]==2.77.0`; o `constraint-overrides.txt` troca essa linha e as cinco que quebram o Beam 2.77.0 pelas versões do `data/pipeline/uv.lock`, e o build termina em `pip check`. Além disso, a imagem traz o pytest (para `tests/`) e venvs próprios em `/opt/dbt-venv` (dbt-duckdb) e `/opt/soda-venv` (Soda Core 4), instalados do `data/dbt/requirements.txt` e do `data/soda/requirements.txt` travados por hash (os contextos de build `dbt` e `soda` do compose), mais a extensão `excel` do DuckDB em `/opt/duckdb-extensions`, para nenhum run baixá-la.

## Como rodar

O Kafka do `start-vortex.sh -m kafka` responde como `kafka:19092` na rede `vortex-simple`, que o launcher cria; o host é `host.docker.internal`. Suba o Vortex uma vez antes, para a rede existir.

```bash
cd data/airflow
sed -e "s/^AIRFLOW_UID=.*/AIRFLOW_UID=$(id -u)/" \
    -e "s/^AIRFLOW_POSTGRES_PASSWORD=.*/AIRFLOW_POSTGRES_PASSWORD=$(openssl rand -hex 24)/" \
    -e "s/^AIRFLOW__API_AUTH__JWT_SECRET=.*/AIRFLOW__API_AUTH__JWT_SECRET=$(openssl rand -hex 32)/" \
    .env.example > .env                                               # uma vez; sem ele, logs/ fica com dono root
docker compose up -d --build                                       # o primeiro build leva alguns minutos
docker compose ps                                                  # todos healthy, airflow-init com exit 0
```

Abra `http://localhost:8090`. O simple auth manager deixa todo visitante entrar como admin, então esta configuração é só para uso local. Dispare o `hello` pela UI, ou:

```bash
curl -s -X POST localhost:8090/api/v2/dags/hello/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

## retail_ingest

Carrega o Online Retail II (UCI, dataset 502, CC BY 4.0) no warehouse DuckDB com o projeto dbt [data/dbt/vortex_dw](../dbt/vortex_dw/README.md):

| Task | O que faz | Pool |
|---|---|---|
| `download_retail_zip` | Baixa o zip para `data/raw/`, a menos que o que já está lá tenha o SHA-256 fixado, recusa qualquer outro arquivo, extrai só o `online_retail_II.xlsx` e emite o Asset `retail_raw` | `default_pool` |
| `dbt_build` | `dbt build` (bronze, prata, ouro e os testes delas) pelo `/opt/dbt-venv`, gravando `data/warehouse/vortex_dw.duckdb` | `duckdb_writer` |
| `soda_scan` | Contrato do Soda Core `data/soda/checks.yml` na `ouro.vendas_semanais`, só leitura, pelo `/opt/soda-venv`; uma checagem reprovada derruba a task | `duckdb_writer` |
| `dbt_docs` | `dbt docs generate --static`, copiado para `data/artifacts/dbt-docs/index.html` (abre direto do arquivo, com a linhagem de bronze a ouro), depois emite o Asset `retail_ouro` | `duckdb_writer` |

O DuckDB aceita um escritor por arquivo e recusa leitor enquanto um escritor segura o arquivo, então toda task que abre o warehouse roda no `duckdb_writer`, cujo slot único o airflow-init cria. Os containers só enxergam `data/raw`, `data/warehouse`, `data/artifacts`, `data/dbt` e `data/soda` (só leitura), por bind mounts: o `data/.env` guarda a chave HMAC do pipeline. Crie as três pastas ignoradas pelo git antes do primeiro `up`, senão o Docker as cria como root:

```bash
mkdir -p ../raw ../warehouse ../artifacts
curl -s -X POST localhost:8090/api/v2/dags/retail_ingest/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Medido em 07/12/2026: o primeiro run verde só com bronze e prata levou cerca de 1 minuto (download em 21 s, `dbt build` em 37 s com 32 nós) e chegou a 768 MiB de pico no container do scheduler; o DAG completo, com o zip já em `data/raw`, levou 48 s (`dbt build` em 29 s com 63 nós, Soda em 2 s com 12 checagens, docs em 5 s) e chegou a 939 MiB. Por isso o limite do scheduler passou de 768 MB para 1536 MB. Um `.env` que já existe mantém o próprio `AIRFLOW_SCHEDULER_MEM`: suba o valor lá.

## Testes

Os testes de integridade dos DAGs (`tests/`: todo DAG importa sem erro e só usa pools conhecidos, o formato do `retail_ingest`, o checksum e a extração do download) rodam dentro da imagem, sem banco de metadados:

```bash
docker compose run --rm --no-deps --entrypoint "" airflow-scheduler python -m pytest /opt/airflow/tests -q -p no:cacheprovider
```

Rodam só local: o CI de DAG entra na fase 2.

Para parar, `docker compose down` (com `-v` só para apagar o banco de metadados). Os containers se chamam `airflow-*` de propósito: o `start-vortex.sh --stop` remove todo container com `vortex` no nome e deixa estes no ar.

Não suba junto com a stack de observabilidade (`infra/docker/docker-compose.observabilidade.yml`, uns 1,4 GB): as três não cabem mais na VM.

## Memória medida

29/11/2026, VM WSL com 5928 MB, `./start-vortex.sh --modo leve -e dev -m kafka --no-interaction` mais esta stack, ociosa depois de um run verde do `hello` (`docker stats --no-stream` e `free -m`):

| O quê | Memória |
|---|---|
| `airflow-apiserver` | 303 MB |
| `airflow-scheduler` | 382 MB |
| `airflow-dag-processor` | 224 MB |
| `airflow-triggerer` | 135 MB |
| `airflow-postgres` | 61 MB |
| **Total do Airflow** | **1105 MB** |
| Vortex leve com Kafka (2 JVMs, `vortex-kafka-simple`, `vortex-auth-db`, `vortex-static`) | 939 MB |
| Disponível na VM (`free -m`) | 3176 MB (antes do Airflow: 4098 MB) |

O retrato é de memória ociosa, não de pico sob carga: cada task em execução acrescenta um processo sob o scheduler, até o `AIRFLOW__CORE__PARALLELISM`.

## Ajustes

Tudo o que se ajusta fica no `.env` (copiado do `.env.example`, ignorado pelo git): `AIRFLOW_UID`, `AIRFLOW__API__WORKERS` (`[api] workers`), `AIRFLOW__CORE__PARALLELISM`, a senha do banco de metadados, o segredo JWT da execution API e um limite de memória por serviço.
