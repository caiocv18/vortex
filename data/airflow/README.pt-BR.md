# Airflow local

Apache Airflow 3.4 em Docker para o módulo de dados ([ADR 0008](../../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md): o Cloud Composer cobra por hora, então o orquestrador roda local). Usa o LocalExecutor no lugar da stack Celery oficial (Redis, worker e Flower pedem uns 4 GB), para caber na VM WSL de 6 GB ao lado do Vortex leve e do Kafka.

| Serviço | Papel | Limite de memória |
|---|---|---|
| `airflow-postgres` | Banco de metadados (Postgres 16, sem porta publicada: a 5432 é do `vortex-auth-db`) | 256 MB |
| `airflow-apiserver` | UI e API REST em `http://localhost:8090` (a 8080 é do backend principal), 1 worker | 768 MB |
| `airflow-scheduler` | Scheduler e LocalExecutor, `parallelism` 4; toda task roda aqui | 1536 MB |
| `airflow-dag-processor` | Lê a pasta `dags/` | 512 MB |
| `airflow-triggerer` | Tasks deferrable | 384 MB |
| `airflow-init` | Migra o banco, passa `logs/`, `data/raw`, `data/warehouse` e `data/artifacts` para o `AIRFLOW_UID` e cria o pool `duckdb_writer` (1 slot), depois sai | nenhum |

A imagem (`Dockerfile`, `airflow-local:3.4.1`, 4,4 GB) é a `apache/airflow:3.4.1-python3.12`, que já traz os providers Amazon e Google 23.1.0, mais os providers Apache Kafka e Apache Beam 6.3.2, instalados do `requirements.txt` travado por hash ([Dependências](#dependências)) nas versões das constraints 3.4.1 do Airflow. Cinco dessas constraints quebram o `apache-beam[gcp]==2.78.0` que o `data/pipeline` fixa; o `constraint-overrides.txt` as troca pelas versões do `data/pipeline/uv.lock` e fixa o próprio Beam, e o build termina em `pip check`. Além disso, a imagem traz o pytest (para `tests/`) e venvs próprios em `/opt/dbt-venv` (dbt-duckdb) e `/opt/soda-venv` (Soda Core 4), instalados do `data/dbt/requirements.txt` e do `data/soda/requirements.txt` travados por hash (os contextos de build `dbt` e `soda` do compose), mais a extensão `excel` do DuckDB em `/opt/duckdb-extensions`, para nenhum run baixá-la.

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

O DuckDB aceita um escritor por arquivo e recusa leitor enquanto um escritor segura o arquivo, então toda task que abre o warehouse roda no `duckdb_writer`, cujo slot único o airflow-init cria. Os containers só enxergam `data/raw`, `data/warehouse`, `data/artifacts`, `data/dbt`, `data/soda` (só leitura), `data/common/src` (só leitura), `data/pipeline/src` (só leitura) e `data/pipeline/tests/fixtures` (só leitura), por bind mounts: o `data/.env` guarda a chave HMAC do pipeline. Crie as três pastas ignoradas pelo git antes do primeiro `up`, senão o Docker as cria como root:

```bash
mkdir -p ../raw ../warehouse ../artifacts
curl -s -X POST localhost:8090/api/v2/dags/retail_ingest/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Medido em 07/12/2026: o primeiro run verde só com bronze e prata levou cerca de 1 minuto (download em 21 s, `dbt build` em 37 s com 32 nós) e chegou a 768 MiB de pico no container do scheduler; o DAG completo, com o zip já em `data/raw`, levou 48 s (`dbt build` em 29 s com 63 nós, Soda em 2 s com 12 checagens, docs em 5 s) e chegou a 939 MiB. Por isso o limite do scheduler passou de 768 MB para 1536 MB. Um `.env` que já existe mantém o próprio `AIRFLOW_SCHEDULER_MEM`: suba o valor lá.

## retail_carga

Envia um recorte da camada ouro pela API do Vortex, como faria um cliente, e prova um evento por movimento em `vortex.movimento.estoque`. O recorte são os 200 produtos mais vendidos das últimas 8 semanas do dataset: por produto e semana, uma `SAIDA` com as unidades vendidas e uma `ENTRADA` com as devolvidas, mais uma `ENTRADA` sintética no início da semana que mantém o estoque em 11 ou mais (com 10, a aplicação gera um alerta a cada movimento). O código é o [data/common](../common), montado só para leitura.

| Task | O que faz | Pool |
|---|---|---|
| `carregar` | Abre ou retoma a carga, cria os tipos e os produtos, envia os movimentos e compara ids, quantidades e estoque com a API; pelo `/opt/dbt-venv`, que tem o DuckDB | `duckdb_writer` |
| `conferir_eventos` | Lê o tópico em `kafka:19092` sem entrar em grupo e falha com evento faltante, repetido ou diferente; pelo Python do próprio Airflow, que tem o `confluent-kafka` | `default_pool` |

Ele precisa do Vortex no ar com `-m kafka`, do warehouse do `retail_ingest` e de um usuário próprio, que um script cadastra uma vez, gravando a senha aleatória no `.env`:

```bash
../scripts/create-retail-loader.sh && docker compose up -d airflow-scheduler
curl -s -X POST localhost:8090/api/v2/dags/retail_carga/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Os parâmetros são `vortex_base_url`, `vortex_auth_url`, `n_produtos` e `n_semanas`. A API aceita uma `Idempotency-Key` no movimento, mas não no tipo nem no produto, e a carga não a envia. Como ela se mantém idempotente sem a chave:

- O schema `carga` do warehouse congela o plano inteiro quando a carga abre. Cada movimento é gravado como `PENDENTE` antes do POST e como `ENVIADO`, com o id do 201, depois dele: uma segunda execução não envia nada.
- Uma execução que morreu, ou um POST que ficou sem resposta, deixa um `PENDENTE`. A execução seguinte o procura na API por produto, tipo e quantidade, e só envia se ele não estiver lá 90 s depois do POST (sem broker, a API segura o movimento por 60 s antes de gravar); dois candidatos derrubam a execução.
- O modo leve recria o H2 a cada subida: quando nenhum produto da carga está na API, a execução abre uma carga nova. Quando só parte deles está, ou quando a API tem uma carga que o warehouse não conhece, ela falha.

Nenhuma task repete sozinha (cinco logins errados em 15 minutos bloqueiam o usuário): dispare o DAG de novo. Dois limites: só uma carga pode rodar por vez, e a API carimba cada movimento com a hora atual, então as 8 semanas ordenam a carga, mas não aparecem nos relatórios por período.

Medido em 15/12/2026: 200 produtos e 3463 movimentos (1572 vendas, 319 devoluções e 1572 reposições), 3463 eventos e 172 s numa carga nova, 8 s numa segunda execução, sem nenhum POST. Uma carga morta entre o 201 e a gravação no registro foi retomada sem duplicar nada.

## vortex_events

Roda o pipeline Beam do [data/pipeline](../README.md) no DirectRunner sobre as fixtures dos testes dele, só com saída local: sem projeto do Google Cloud, sem credencial e sem o Vortex no ar. O código e as fixtures são montados só para leitura, e o `apache-beam[gcp]==2.78.0`, a versão que o `data/pipeline` fixa, já está na imagem.

| Task | O que faz | Pool |
|---|---|---|
| `rodar_pipeline` | `python -m vortex_pipeline --runner=DirectRunner` no Python do próprio Airflow: um NDJSON por tabela e o `quarantine/rejected.ndjson`, em `data/artifacts/vortex-events/<run>/` | `default_pool` |
| `conferir_saida` | Falha quando uma das quatro tabelas falta, vem vazia ou com uma linha a menos, ou quando a quarentena não tem as sete linhas das fixtures que devem ser recusadas, cada uma com o seu motivo | `default_pool` |

```bash
curl -s -X POST localhost:8090/api/v2/dags/vortex_events/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
wc -l ../artifacts/vortex-events/*/*.ndjson
```

- **Nome da pasta:** o run id com `:` e `+` trocados por `-`. Um run disparado com `"logical_date":null`, como acima, não tem data lógica que sirva de nome.
- **Chave HMAC:** uma nova a cada run, criada no shell da task e nunca gravada nem impressa. As fixtures são sintéticas, então ninguém precisa religar esses pseudônimos a uma pessoa, e o `data/.env` continua fora dos containers. Os pseudônimos de dois runs não batem.
- **Prism:** o Beam entrega o trabalho do DirectRunner a este runner em Go, que o primeiro run de um container novo baixa dos releases do Apache Beam no GitHub para `~/.apache_beam` (zip de 26 MB, 67 MB descompactado). Quando o download falha, o Beam cai para o runner em Python e o run termina verde do mesmo jeito.
- **Ambiente:** o download não é fixado por hash, então, do ambiente do scheduler, o comando recebe só o `PATH` e o `HOME`, nunca o segredo JWT, a senha do banco de metadados nem o login do `retail_carga`. Isso não é uma sandbox: o Prism continua rodando no container do scheduler, com o mesmo usuário.

Medido em 29/12/2026, treze runs em três containers novos: de 13 a 80 s cada um, os mais lentos numa máquina ocupada. Baixar e descompactar o Prism levou 3,5 s, por isso o cache dele não tem um volume próprio. O container do scheduler tinha uns 270 MiB parado e chegou a uns 550 MiB de pico no primeiro run e a 838 MiB no máximo, abaixo do limite de 1536 MB; numa série de oito runs, o pico se estabilizou em uns 800 MiB a partir do quarto. Um run ao mesmo tempo que o `retail_ingest` (939 MiB sozinho) não foi medido: dispare um depois do outro.

**O que falta para a carga no BigQuery.** Ela não está aqui porque entregaria uma credencial e a chave HMAC real ao scheduler, onde rodam as tasks de todos os DAGs, para carregar linhas sintéticas que o `data/scripts/sandbox.sh load` já carrega a partir do host. Uma task para isso precisa de:

- a stack `gcp/data` aplicada, com o id do projeto e o e-mail do `pipeline-launcher` no ambiente do scheduler;
- as Application Default Credentials do operador montadas só para leitura, para personificar o `pipeline-launcher` (a organização proíbe chave de service account);
- a chave HMAC real: com uma descartável, as linhas novas não se ligam às que já estão nas tabelas;
- uma amostra real como entrada: as partições expiram pela data do evento (30 dias na camada raw, 60 na curated), e as fixtures são de novembro de 2026;
- um parâmetro desligado por padrão e nenhum retry, porque toda carga acrescenta linhas.

## Testes

Os testes (`tests/`) conferem a integridade dos DAGs (todo DAG importa sem erro, declara dono e `retries` e só usa pools conhecidos, o formato do `retail_ingest`, do `retail_carga` e do `vortex_events`, o checksum e a extração do download) e rodam o `hello` e o `vortex_events` do começo ao fim com `dag.test()`; uma segunda rodada do pipeline, sobre fixtures com uma linha a menos, tem de reprovar na conferência. Usam um SQLite e uma pasta de saída descartáveis, nunca o banco de metadados nem os artefatos da stack. Dentro da imagem:

```bash
docker compose run --rm --no-deps --entrypoint "" airflow-scheduler python -m pytest /opt/airflow/tests -q -p no:cacheprovider
```

Esse comando pula o entrypoint da imagem, então a pasta do usuário é `/`, onde o Beam não consegue guardar o Prism: ali o `vortex_events` roda no runner em Python do Beam. No CI e na stack, ele roda no Prism.

No CI, o job `data-airflow` do `data.yml` roda a mesma suíte sobre os pacotes travados por hash, depois do Ruff com as regras do `ruff.toml` (as `AIR` recusam o que o Airflow 3 removeu ou depreciou). Ele não constrói a imagem: mudança no `Dockerfile` ou no `docker-compose.yaml` ainda pede `docker compose build` e o comando acima.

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

Tudo o que se ajusta fica no `.env` (copiado do `.env.example`, ignorado pelo git): `AIRFLOW_UID`, `AIRFLOW__API__WORKERS` (`[api] workers`), `AIRFLOW__CORE__PARALLELISM`, a senha do banco de metadados, o segredo JWT da execution API e um limite de memória por serviço. Um `.env` que já existe mantém os limites com que foi criado: ponha nele `AIRFLOW_DAG_PROCESSOR_MEM=512m` e `AIRFLOW_TRIGGERER_MEM=384m`, como no `.env.example`, porque o healthcheck dos dois roda dentro dessa memória.

## Dependências

O `requirements.in` guarda os pacotes de primeiro nível e o `requirements.txt` é compilado dele com hashes; a imagem o instala com `--require-hashes --only-binary :all:`. Depois de mudar o `requirements.in` ou o `constraint-overrides.txt`, compile de novo com o [uv](https://docs.astral.sh/uv/) 0.13 e reconstrua a imagem:

```bash
../scripts/lock-airflow.sh && docker compose up -d --build
```

O script lê as constraints da versão do Airflow fixada no `requirements.in`. Alguns pacotes não têm constraint lá (o `google-cloud-sql`, por exemplo): ficam na versão travada até o script rodar com `--upgrade-package <nome>`. O workflow `data` também roda o script, e falha quando o lock não corresponde ao `requirements.in` e ao `constraint-overrides.txt`.

Para mudar de Airflow:

1. Leia as notas da versão nova e compare o compose oficial dela (`https://airflow.apache.org/docs/apache-airflow/<versão>/docker-compose.yaml`) com o da versão em uso: o `docker-compose.yaml` daqui deriva dele.
2. Troque a imagem base no `Dockerfile`, a tag da imagem no `docker-compose.yaml` e, no `requirements.in`, a versão do Airflow e as dos dois providers fixados, pelas que estão nas constraints da versão nova (`https://raw.githubusercontent.com/apache/airflow/constraints-<versão>/constraints-3.12.txt`).
3. Rode o script. Se ele parar com "No solution found", uma constraint da versão nova quebra o Beam: ponha o pacote que a mensagem aponta no `constraint-overrides.txt`, na versão do `data/pipeline/uv.lock`, e rode de novo.
4. Rode uma vez sem cada um dos overrides antigos, menos o `apache-beam`, e tire os que já não são necessários: eles só seguram um pacote numa versão velha.
5. Se o lock mudou o `confluent-kafka`, mude também o pin dele no `data/common/pyproject.toml` e rode `uv lock` lá.
6. Procure os textos que ainda citam a versão antiga (`git grep -nF <versão antiga>`): comentários e os dois READMEs, que também trazem as versões dos providers e os números abaixo.
7. Reconstrua com `docker compose up -d --build` e rode os [testes](#testes). A imagem antiga fica no disco até um `docker image rm airflow-local:<versão antiga>`.

O build para quando o lock é de outra versão que não a da imagem base. Um banco de metadados que já existe não pede nada à mão: o `airflow-init` roda o `airflow db migrate` antes de os outros serviços subirem. Ele segue mesmo quando isso falha, então leia o `docker compose logs airflow-init` depois da primeira subida.

- **O que os hashes cobrem:** todo arquivo que o pip baixa. Em 22/12/2026 eram 37 dos 306 pacotes; a imagem base já tem os outros 269 na versão travada, e o pip os mantém sem conferir hash.
- **O único pacote construído do código-fonte:** o `google-apitools`, com o setuptools da imagem. Num build isolado, o padrão do pip, o setuptools mais novo viria do PyPI sem conferência de hash.
- **Arquiteturas:** o lock serve para amd64 e arm64. Ele lista os hashes de todos os arquivos de cada versão, e compilar para `aarch64-manylinux_2_28` dá o mesmo arquivo. Só a imagem amd64 foi construída.
