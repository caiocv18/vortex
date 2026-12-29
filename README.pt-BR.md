[English](README.md) · **Português (Brasil)**

# Vortex

[![app-service](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml)
[![auth-service](https://github.com/caiocv18/vortex/actions/workflows/auth-service.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/auth-service.yml)
[![front-app](https://github.com/caiocv18/vortex/actions/workflows/front-app.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/front-app.yml)
[![front-auth](https://github.com/caiocv18/vortex/actions/workflows/front-auth.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/front-auth.yml)
[![launcher](https://github.com/caiocv18/vortex/actions/workflows/launcher.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/launcher.yml)
[![data](https://github.com/caiocv18/vortex/actions/workflows/data.yml/badge.svg?branch=master)](https://github.com/caiocv18/vortex/actions/workflows/data.yml)
[![cobertura do app-service](https://raw.githubusercontent.com/caiocv18/vortex/badges/app-service/coverage.svg)](https://github.com/caiocv18/vortex/actions/workflows/app-service.yml)

O Vortex é um sistema de controle de estoque construído como TCC de uma pós-graduação da PUCRS em desenvolvimento full-stack. Ele cadastra tipos de produto, produtos e movimentações de entrada e saída, e gera relatórios de produtos por tipo e de lucro por produto. Quatro serviços dividem o trabalho: uma API Spring Boot para o estoque, um serviço Quarkus para cadastro e login, e um frontend para cada um.

O objetivo deste repositório é mostrar como o sistema é construído e verificado, não só o que ele faz: CI por serviço, autorização por papel com um teste que codifica a matriz, migrações de banco, um perfil de nuvem endurecido e as decisões por trás de tudo isso.

**Demo pública:** em breve, na AWS.

## Telas

| Painel | Produtos |
|---|---|
| ![Painel](docs/screenshots/dashboard.png) | ![Produtos](docs/screenshots/products.png) |
| **Movimentações de estoque** | **Relatórios** |
| ![Movimentações de estoque](docs/screenshots/movements.png) | ![Relatórios](docs/screenshots/reports.png) |

## Arquitetura

![Visão geral do Vortex: as duas SPAs, os serviços de aplicação e de autorização, seus bancos, o broker opcional e o pipeline de dados até o BigQuery](docs/arquitetura/overview.svg)

A arquitetura como código, com os diagramas C4 de contexto e de containers e os fluxos de login e de
movimento de estoque, fica em [docs/arquitetura](docs/arquitetura/README.pt-BR.md). O check `architecture`
a mantém em dia: o pull request que muda um caminho-chave (Compose, Dockerfiles, Terraform,
`application*.properties`, migrations, pipeline de dados) precisa tocá-la ou levar o rótulo
`arquitetura-sem-mudanca` ([ADR 0011](docs/adr/0011-living-architecture-checked-in-the-pull-request.md)).

| Serviço | Caminho | Porta | Stack |
|---|---|---|---|
| Serviço de aplicação | `backend/vortex-application-service` | 8080 | Java 27, Spring Boot 4.2, Spring Security, JPA, Flyway, springdoc, Spring AI (servidor MCP) |
| Serviço de autorização | `backend/vortex-authorization-service` | 8081 | Java 27, Quarkus 3.40, Hibernate ORM com Panache, Flyway, SmallRye JWT |
| Serviço de alertas | `backend/vortex-alerting-service` | 8082 | Kotlin 2.4 sobre Java 27, Spring Boot 4.2, Spring Kafka, JPA, Flyway; sobe com `-m kafka` ([ADR 0013](docs/adr/0013-stock-alerts-in-a-kotlin-service.md)) |
| App de estoque | `frontend/vortex-application-service` | 5173 | Vue 3.5, Vuetify 4, Vite 8, TypeScript 6, cliente gerado do OpenAPI |
| App de login | `frontend/vortex-authorization-service` | 3001 | React 19, Tailwind CSS 4, Vite 8, TypeScript 6 |

O serviço de aplicação escolhe o banco pelo perfil:

| Perfis | Banco | Uso |
|---|---|---|
| `dev` | H2 em memória, esquema pelo Hibernate | desenvolvimento local |
| `test` (em `src/test/resources`) | H2 em memória, um banco por contexto de teste | a suíte JUnit |
| `dev,postgres` | PostgreSQL, esquema pelo Flyway | execução local em PostgreSQL |
| `cloud,leve,postgres,sqs` | PostgreSQL, esquema pelo Flyway | a demo pública, com Swagger, console do H2 e endpoints de teste fechados |
| `prd` | Oracle Database Free no Docker | a stack Docker completa |

## Como rodar

Requisitos: Linux ou WSL 2, Java 27 (Temurin), Node.js 26 e Docker Engine com Compose v2.

```bash
git clone https://github.com/caiocv18/vortex.git
cd vortex
./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

O modo leve roda os dois backends como jars com cache AOT, serve os dois frontends compilados por um nginx só e mantém os dados principais no H2, em cerca de 650 MB para o sistema inteiro. Abra http://localhost:3001 para criar uma conta e depois use o app de estoque em http://localhost:5173. Para parar tudo, `./start-vortex.sh --stop`.

Outras opções: `--modo dev` para hot reload, `-m kafka`, `-m rabbitmq` ou `-m sqs` para mensageria, e `-e prd` para a stack Docker com Oracle. O [README-LAUNCHER.md](README-LAUNCHER.md) cobre as opções principais e o orçamento de memória; `./start-vortex.sh --help` lista todas.

No Kubernetes, o chart Helm de [charts/vortex](charts/vortex/README.md) (em inglês) instala o modo leve, e o `./scripts/k8s-smoke.sh` prova isso num cluster kind descartável ([ADR 0023](docs/adr/0023-helm-chart-for-the-light-mode.md)).

Sem o launcher, cada linha a partir da raiz do repositório, num terminal próprio:

```bash
docker compose -f infra/docker/docker-compose.auth.yml up -d auth-db
cd backend/vortex-authorization-service && ./mvnw quarkus:dev
cd frontend/vortex-authorization-service && npm ci && npm run dev
cd backend/vortex-application-service && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
cd frontend/vortex-application-service && npm ci && npm run dev
```

O serviço de autorização assina os tokens com um par de chaves RSA que fica fora do git. O launcher cria o par; para criar à mão, rode uma vez o bloco das chaves do [README do serviço](backend/vortex-authorization-service/README.md#chaves-rsa-do-jwt), de dentro de `backend/vortex-authorization-service`, antes do primeiro `quarkus:dev`. O perfil `dev` deixa o serviço de aplicação no H2 com cache local, então ele não precisa de Oracle nem de Redis.

## Segurança

- Cadastro, login, refresh token e recuperação de senha ficam no serviço de autorização.
- O serviço de aplicação valida cada token de `/api/**` no serviço de autorização e autoriza por papel: `VIEWER` lê, `USER` e `MANAGER` também escrevem, `ADMIN` também monitora as filas. A matriz completa e as decisões estão em [docs/security/roles.md](docs/security/roles.md) (em inglês).
- O `EndpointAuthorizationCoverageTest` falha quando um handler não tem regra ou discorda da matriz, e o `RoleAuthorizationIntegrationTest` prova cada célula por HTTP.
- Agentes leem e repõem o estoque por um servidor MCP em `/mcp`: seis tools somente leitura e uma que registra a reposição uma vez por chave de idempotência, com o token e os papéis da API ou uma API key, ligado no `dev` e desligado nos demais perfis ([ADR 0015](docs/adr/0015-read-only-mcp-server-in-the-application-service.md), [ADR 0016](docs/adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)).
- O perfil `cloud` nem registra Swagger, console do H2 e endpoints de teste, nega qualquer caminho fora de `/api/**` e `/health`, e não sobe com o segredo JWT padrão.
- O `master` só aceita mudança por pull request que passe em todos os checks obrigatórios, o do SonarCloud entre eles, com commits assinados e sem bypass, nem para o dono ([ADR 0005](docs/adr/0005-master-ruleset-dependabot-and-immutable-releases.md)).
- Todo pull request passa por uma conferência do que ele traz: o `dependency-review` reprova dependência nova de runtime com aviso de severidade alta ou crítica (no Maven, só quando o próprio pom escreve a versão), e o `gitleaks` reprova segredo que as regras dele reconheçam numa linha adicionada por qualquer commit do histórico, mesmo apagada depois (o [ADR 0020](docs/adr/0020-secret-and-dependency-review-in-pull-requests.md) lista o que cada um deixa passar).
- O CodeQL analisa os workflows, o Java e o TypeScript. O Dependabot abre correções de segurança assim que surge um alerta, além das atualizações mensais agrupadas, que esperam sete dias depois de cada versão nova. Os alertas dele cobrem os lockfiles do npm e a árvore Maven inteira dos três back-ends, que um workflow resolve e envia ao GitHub depois de cada merge; os jars que o parent do Spring Boot e o BOM do Quarkus trazem continuam mudando com a atualização do parent ou do BOM, ou ficam fixados no pom quando a correção não pode esperar.
- Todo alerta tem uma decisão escrita em [docs/security/alert-triage.md](docs/security/alert-triage.md) (em inglês): corrigido, dispensado com motivo (inclusive o risco aceito de guardar tokens no armazenamento do navegador) ou, enquanto a correção espera uma imagem base nova, aberto com data de revisão.
- Os releases são imutáveis, e as tags deles são assinadas.

## Qualidade

Cada serviço tem o próprio workflow no GitHub Actions, que só compila quando aquele serviço muda ([ADR 0001](docs/adr/0001-ci-per-service-with-paths-filter.md)). O SonarCloud analisa todo pull request pelo CI, com a cobertura de todos os módulos ([ADR 0010](docs/adr/0010-sonarcloud-ci-based-analysis.md)).

| Workflow | O que roda |
|---|---|
| `app-service` | `./mvnw -B -ntp verify`: testes unitários e de integração, PostgreSQL 18 pelo Testcontainers, gates do JaCoCo em 100% das linhas e dos branches |
| `auth-service` | `./mvnw -B -ntp verify`: testes em H2, corridas do refresh token e a migração V7 no PostgreSQL 18 pelo Testcontainers, gates do JaCoCo em 100% das linhas e dos branches |
| `alerting-service` | `./mvnw -B -ntp verify`: ktlint, testes com um broker Kafka embutido e PostgreSQL 18 pelo Testcontainers, gates do JaCoCo em 100% das linhas e dos branches |
| `front-app` | ESLint, checagem de tipos com `vue-tsc`, Vitest, build de produção |
| `front-auth` | ESLint, checagem de tipos, Vitest, build de produção |
| `e2e` | A suíte do Playwright contra a pilha real, construída a partir do commit: PostgreSQL, os dois backends e os dois frontends. Teste que só passa na segunda tentativa reprova a execução |
| `launcher` | ShellCheck, `bash -n` e o bit de execução em todo script, mais os testes do próprio launcher |
| `data` | uv com as dependências travadas, Ruff e pytest com cobertura de branches: testes unitários mais uma execução ponta a ponta do pipeline Beam no DirectRunner. Um segundo job testa os DAGs do Airflow com os pacotes da imagem deles |
| `terraform` | `terraform fmt` e `validate` em cada stack e `test` nos que têm testes, contra provedores simulados e sem credencial de nuvem, depois tflint e checkov com todo recurso opcional ligado |
| `security` | `gitleaks` no histórico inteiro e `dependency-review` no que o pull request acrescenta |
| `architecture` | Reprova o pull request que muda um caminho-chave sem mexer na documentação de arquitetura nem num registro de decisão, salvo se levar o rótulo que diz que nada mudou ali |
| `images` | Constrói as três imagens para amd64 e arm64; no `master` e em tag de versão, publica, analisa e assina |
| `dependency-submission` | Depois de cada merge, envia a árvore resolvida do Maven ao grafo de dependências do GitHub |

O badge de cobertura conta instruções (C0 do JaCoCo) do serviço de aplicação, então difere do gate por linhas. Para rodar as mesmas verificações localmente:

```bash
cd backend/vortex-application-service && ./mvnw verify        # precisa de Docker para o Testcontainers
cd backend/vortex-authorization-service && ./mvnw verify      # precisa de Docker para o Testcontainers
cd backend/vortex-alerting-service && ./mvnw verify           # ktlint, Kafka embutido, Testcontainers
cd frontend/vortex-application-service && npx eslint . && npm run type-check && npx vitest run
cd frontend/vortex-authorization-service && npm run lint && npm run type-check && npx vitest run
cd data/pipeline && uv sync --locked && uv run ruff check . && uv run pytest
./scripts/check-terraform.sh                                  # ferramentas: infra/terraform/README.md, seção Checks
```

## Observabilidade

Os dois backends emitem traces, métricas e logs com OpenTelemetry, nativo no Spring Boot e no Quarkus, sem o agente Java ([ADR 0009](docs/adr/0009-native-opentelemetry-without-an-agent.md)). Um trace só acompanha a requisição da API de estoque até o serviço de autorização, com um span para cada comando SQL dos dois lados, e cada linha de log enviada ao Loki leva o id do trace. O export vem desligado; para ver localmente:

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml up -d
VORTEX_OTEL_ENABLED=true ./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

Use o app por um instante e abra o Grafana em http://localhost:3030: Explore → Tempo mostra os traces, e uma linha de log no Loki abre o trace dela pelo `trace_id`. A pilha roda o [grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm) num contêiner só, atrás de um OpenTelemetry Collector, que fica com as portas 4317 e 4318 e também pode mandar tudo ao Grafana Cloud ([ADR 0012](docs/adr/0012-opentelemetry-collector-in-front-with-grafana-cloud-on-demand.md)); ela pede cerca de 1,5 GB além do modo leve. `VORTEX_OTEL_ENDPOINT` aponta o export OTLP (HTTP) para outro destino. Como conferir o collector e ligar a nuvem: [docs/observability](docs/observability/README.pt-BR.md). O Actuator expõe só o `/actuator/health`, e o perfil `cloud` fecha o `/actuator` inteiro.

Os traces e um teste de carga com k6 deram número a um N+1 dos relatórios: de 4.011 consultas para 1, numa massa de 2.000 produtos. As medições estão em [docs/performance/n-plus-one.md](docs/performance/n-plus-one.md), e a história, no artigo [O N+1 que estava no meu TCC](https://medium.com/@caiocv18/o-n-1-que-estava-no-meu-tcc-d0dfff26e1b8).

## Imagens de contêiner

Os pushes no `master` publicam os três backends no GitHub Container Registry, para `linux/amd64` e `linux/arm64` ([ADR 0004](docs/adr/0004-multi-arch-images-on-ghcr.md)):

| Imagem | Serviço | Porta |
|---|---|---|
| `ghcr.io/caiocv18/vortex-application-service` | API de estoque em Spring Boot | 8080 |
| `ghcr.io/caiocv18/vortex-authorization-service` | Cadastro, login e tokens em Quarkus | 8081 |
| `ghcr.io/caiocv18/vortex-alerting-service` | Alertas de estoque em Kotlin | 8082 |

A `edge` acompanha o `master` e é reconstruída toda semana, para trazer as correções da JRE e do Alpine; `sha-<commit>` marca cada push que ganha execução própria, e cada release acrescenta `X.Y.Z`, `X.Y` e `latest`. Todas as imagens rodam com um usuário sem privilégios. Depois de cada publicação, a imagem arm64 do serviço de aplicação precisa responder no `/health` num runner arm64, e o Trivy reporta na aba Security do repositório os achados CRITICAL e HIGH que já têm correção, na variante arm64 de cada imagem.

O workflow assina cada imagem que publica, com o `cosign` e sem chave, e atesta a proveniência dela e um SBOM CycloneDX da variante arm64 ([ADR 0019](docs/adr/0019-signed-images-with-sbom-and-provenance.md), em inglês). O [SECURITY.md](SECURITY.md) (em inglês) traz os comandos que conferem as três imagens e explica como relatar uma vulnerabilidade de forma privada. As imagens publicadas antes disso, inclusive as releases `0.1.0` e `0.1.1`, não têm assinatura.

O serviço de aplicação roda sozinho, em H2:

```bash
docker run --rm -p 8080:8080 -e SPRING_PROFILES_ACTIVE=dev,leve ghcr.io/caiocv18/vortex-application-service:edge
curl http://localhost:8080/health
```

O serviço de autorização precisa do PostgreSQL e do par de chaves do JWT. A imagem não leva nenhum dos dois, então cada implantação os fornece em tempo de execução.

O serviço de alertas sobe sozinho, em H2 e com o Kafka desligado. A API dele aceita os tokens do serviço de autorização: chama o `AUTH_SERVICE_URL` (padrão `http://localhost:8081`) e, enquanto esse serviço está fora, confere o token com a chave pública em `AUTH_JWT_PUBLIC_KEY_LOCATION`, montada em tempo de execução:

```bash
docker run --rm -p 8082:8082 ghcr.io/caiocv18/vortex-alerting-service:edge
curl http://localhost:8082/actuator/health
```

## Pipeline de dados

Um pipeline Apache Beam em Python leva os eventos de estoque e de conta ao BigQuery no Google Cloud ([ADR 0008](docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md), em inglês). Os eventos crus, com dados pessoais, ficam 30 dias num projeto de ingestão. Os curados trocam username e e-mail por pseudônimos HMAC-SHA256 e o endereço IP pela rede dele. Analistas leem só views num segundo projeto, autorizadas no dataset curado, e os pseudônimos continuam cruzando: o mesmo usuário tem o mesmo `user_key` nas movimentações e nos logins.

Ele roda no DirectRunner localmente e como job em lote do Dataflow no Google Cloud, com Cloud Storage para os eventos e a quarentena, a chave no Secret Manager e uma policy tag nas colunas cruas com dados pessoais, atrás de um orçamento e de um kill-switch. Um batch PySpark no Dataproc Serverless (Serverless for Apache Spark) agrega os movimentos curados por dia e produto no BigQuery. Como rodar: [data/README.md](data/README.md) (em inglês).

## Decisões

Os [registros de decisão de arquitetura](docs/adr/README.md) (em inglês) explicam as escolhas que moldam o código, cada uma com as alternativas que perderam e o que ela custa. O índice tem todos. Cinco para começar:

- [Um serviço de autorização separado, em Quarkus, com tokens RS256](docs/adr/0024-separate-authorization-service-in-quarkus-with-rs256-tokens.md)
- [O broker de mensagens é escolhido pelo perfil](docs/adr/0025-message-broker-chosen-by-profile.md)
- [Alertas de estoque num serviço Kotlin separado](docs/adr/0013-stock-alerts-in-a-kotlin-service.md)
- [Um pipeline Beam até o BigQuery, em dois projetos do Google Cloud, com pseudonimização](docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md)
- [Um servidor MCP só de leitura dentro do serviço de aplicação](docs/adr/0015-read-only-mcp-server-in-the-application-service.md), que depois ganhou [uma ferramenta que grava](docs/adr/0016-idempotent-replenishment-and-an-api-key-for-the-mcp-server.md)

## Estrutura do repositório

```text
backend/
  vortex-application-service/     API Spring Boot: estoque, relatórios, mensageria
  vortex-authorization-service/   API Quarkus: contas, tokens, papéis
  vortex-alerting-service/        API Kotlin: regras de estoque mínimo e alertas dos movimentos do Kafka
frontend/
  vortex-application-service/     App de estoque em Vue
  vortex-authorization-service/   App de login em React
data/                             Pipeline Beam, schemas das tabelas e scripts (Google Cloud)
infra/                            Arquivos do Docker Compose, Oracle, Kafka, RabbitMQ, SQS, Terraform
charts/vortex/                    Chart Helm do modo leve
scripts/                          Scripts de teste, de memória e de manutenção
docs/
  adr/                            Registros de decisão de arquitetura
  security/                       Matriz de papéis
  application/                    Snapshot do OpenAPI do serviço de aplicação
  tcc/                            Documentos do TCC
  archive/                        Material histórico
start-vortex.sh                   Launcher
```

## Licença

[Apache License 2.0](LICENSE).

## Autor

[caiocv18](https://github.com/caiocv18) no GitHub.
