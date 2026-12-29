# 🏗️ Infraestrutura Vortex

Esta pasta contém todos os componentes de infraestrutura do projeto Vortex, organizados de forma modular e reutilizável. Todos os arquivos usam o **Docker Compose v2** (`docker compose`, sem hífen), toda imagem tem versão fixa, todo serviço tem `mem_limit` e `restart: "no"`, e todo container se chama `vortex-...`, menos o `otel-lgtm` e o `otelcol` da observabilidade: o launcher para e remove todo container com "vortex" no nome antes de subir, e esses têm de sobreviver às reinicializações. A pilha da demo, em `cloud/`, tem as próprias regras: reinicia sozinha com a instância e está descrita, em inglês, no [README dela](cloud/README.md).

## 📁 Estrutura

```
infra/
├── docker/                 # Configurações Docker Compose
│   ├── docker-compose.yml             # Backend + Oracle Free (ambiente prd do launcher)
│   ├── docker-compose.override.yml    # Overrides locais (aplicado junto quando não há -f)
│   ├── docker-compose.leve.yml        # nginx estático do modo leve (vortex-static)
│   ├── docker-compose.auth.yml        # PostgreSQL + backend e frontend de autorização
│   ├── docker-compose.full.yml        # Stack completa (Backend + Oracle + Frontend)
│   ├── docker-compose.full-kafka.yml  # Stack completa com Kafka integrado
│   ├── docker-compose.full-rabbitmq.yml # Stack completa com RabbitMQ integrado
│   ├── docker-compose.kafka.yml       # Kafka + Confluent Platform 8.4 atrás de profiles
│   ├── docker-compose.kafka-simple.yml # Kafka nativo em KRaft (o do launcher)
│   ├── docker-compose.rabbitmq.yml    # RabbitMQ standalone
│   ├── docker-compose.observabilidade.yml # otelcol (OTLP 4317/4318) na frente do grafana/otel-lgtm (Grafana na 3030), subido à mão; ADR 0009 e 0012
│   ├── docker-compose.observabilidade.grafana-cloud.yml # override: o otelcol também manda ao Grafana Cloud (--env-file infra/observability/.env)
│   ├── nginx/static.conf              # Servidor estático dos dois frontends (5173 e 3001)
│   └── Dockerfile.backend             # Build do backend (JDK 27, roda na JRE 27 Alpine)
├── observability/          # Config do otelcol (ADR 0012, docs/observability)
│   ├── otelcol.yaml                   # OTLP 4317/4318, memory_limiter, batch, exporter para o otel-lgtm
│   ├── otelcol.grafana-cloud.yaml     # Mesclado por cima: basicauth e exporter do Grafana Cloud
│   └── .env.example                   # Variáveis do Grafana Cloud, vazias (o .env fica fora do git)
├── cloud/                  # A pilha da demo pública na EC2: compose.yml, gateway, coletor, initdb e render-env.sh (cloud/README.md)
├── kafka/                  # Apache Kafka
│   ├── fix-kafka-issues.sh           # Script de correção do Kafka
│   └── application-kafka-test.properties # Configurações de teste
├── rabbitmq/               # RabbitMQ
│   ├── 20-vortex.conf                # Teto de memória, disk_free_limit e log do container
│   └── application-rabbitmq-test.properties # Configurações de teste
├── oracle/                 # Oracle Database
│   └── init/                          # Scripts de inicialização (/container-entrypoint-initdb.d)
│       └── 01-init-schema.sql        # Privilégios do vortex_user
├── sqs/                   # Amazon SQS (futuro)
├── docs/                  # Documentação de infraestrutura
│   ├── README-KAFKA.md               # Documentação do Kafka
│   ├── README-RABBITMQ.md            # Documentação do RabbitMQ
│   ├── README-ORACLE.md              # Documentação do Oracle
│   └── README-SQS.md                 # SNS e SQS na nuvem (ADR 0018)
└── scripts/               # Scripts de gerenciamento
    ├── start-kafka.sh                # Iniciar apenas Kafka
    ├── start-rabbitmq.sh             # Iniciar apenas RabbitMQ
    ├── start-oracle.sh               # Iniciar apenas Oracle
    └── stop-infra.sh                 # Parar toda infraestrutura (down sem -v)
```

## 🖼️ Imagens

| Serviço | Imagem | mem_limit |
|---------|--------|-----------|
| PostgreSQL (auth) | `postgres:18.7-alpine` | 256m |
| nginx estático (modo leve) | `nginx:1.30.9-alpine` | 32m |
| Kafka | `apache/kafka-native:4.4.0` (GraalVM, KRaft, sem ZooKeeper) | 384m |
| Kafka UI (profile `ui`) | `kafbat/kafka-ui:v1.5.1` | 384m |
| Kafka Connect, Schema Registry, ksqlDB, ferramentas (profiles) | `confluentinc/cp-*:8.4.1` | 384m a 768m |
| RabbitMQ | `rabbitmq:4.4.1-management-alpine` | 256m |
| Oracle | `gvenzl/oracle-free:23.26.4-slim-faststart` | 3g (o teto de 2 GB do Oracle Free cobre só SGA e PGA) |
| Backends (build) | `eclipse-temurin:27-jdk` | |
| Backends (runtime) | `eclipse-temurin:27-jre-alpine` | 768m (app) / 512m (auth) |
| Frontends (build / runtime) | `node:26.14.0-alpine` / `nginxinc/nginx-unprivileged:1.30.6-alpine` (UID 101, porta 8080) | 32m |

## 🚀 Scripts Disponíveis

### Scripts Específicos

```bash
# Iniciar apenas Kafka
./infra/scripts/start-kafka.sh

# Iniciar apenas RabbitMQ
./infra/scripts/start-rabbitmq.sh

# Iniciar apenas Oracle
./infra/scripts/start-oracle.sh

# Parar toda infraestrutura
./infra/scripts/stop-infra.sh
```

### Script Principal (na raiz)

```bash
# Iniciar sistema completo (interativo) - inclui autenticação
./start-vortex.sh

# Modo leve, o mais econômico (cerca de 650 MB no total)
./start-vortex.sh --modo leve -e dev -m none --no-interaction

# Iniciar com opções específicas (o -e prd exige JWT_SECRET, ORACLE_PASSWORD e ORACLE_APP_USER_PASSWORD
# fortes exportados antes; ver o README-LAUNCHER.md)
./start-vortex.sh -e prd -m kafka --logs

# Iniciar apenas aplicação principal (o serviço de autorização sobe sempre)
./start-vortex.sh --backend-only

# Parar todos os serviços
./start-vortex.sh --stop

# Corrigir problemas do Kafka
./start-vortex.sh --fix-kafka
```

## 🐳 Configurações Docker

> [!IMPORTANT]
> Os compose de prd (`docker-compose.yml`, `full`, `full-kafka` e `full-rabbitmq`) exigem `JWT_SECRET` (o backend no perfil `prd` recusa o segredo padrão) e as duas senhas do Oracle, `ORACLE_PASSWORD` (SYS e SYSTEM) e `ORACLE_APP_USER_PASSWORD` (`vortex_user`), sem padrão. O Compose interpola o arquivo inteiro em todo comando, então sem elas até o `down` e o `up -d db` param com `required variable ... is missing a value`. Exporte antes: `export JWT_SECRET="$(openssl rand -base64 48)" ORACLE_PASSWORD="$(openssl rand -hex 24)" ORACLE_APP_USER_PASSWORD="$(openssl rand -hex 24)"`. O `./infra/scripts/stop-infra.sh` passa valores neutros às três sozinho; o `./infra/scripts/start-oracle.sh` passa um neutro só ao `JWT_SECRET` e confere as duas senhas, que viram as do banco na primeira subida do volume.
>
> Eles também montam, só leitura, a chave pública do serviço de autorização (`backend/vortex-authorization-service/src/main/resources/jwt/publicKey.pem`) em `/app/keys/auth-public-key.pem`. Ela fica fora do git; o `start-vortex.sh` gera o par quando falta. Sem o arquivo, o `up` falha com o caminho, em vez de criar uma pasta no lugar.

### Backend + Oracle (Produção)
```bash
cd infra/docker
docker compose up -d
```

O `vortex-app` entra também nas redes `vortex-simple` (Kafka do `docker-compose.kafka-simple.yml`) e `vortex-rabbitmq-network` (RabbitMQ do `docker-compose.rabbitmq.yml`); o launcher liga um ou outro com `KAFKA_ENABLED` e `RABBITMQ_ENABLED`.

### Stack Completa
```bash
cd infra/docker
docker compose -f docker-compose.full.yml up -d
```

O app abre na `http://localhost:3000` e manda quem não entrou para o login, que não faz parte desta stack: suba também os Serviços de Autenticação, abaixo. O mesmo vale para as duas stacks com mensageria.

### Stack com Kafka Integrado
```bash
cd infra/docker
docker compose -f docker-compose.full-kafka.yml up -d
```

### Stack com RabbitMQ Integrado
```bash
cd infra/docker
docker compose -f docker-compose.full-rabbitmq.yml up -d
```

### Apenas Serviços de Autenticação
```bash
cd infra/docker
docker compose -f docker-compose.auth.yml up -d
```

O `auth-backend` roda no perfil `leve` por padrão. Para publicar os eventos do auth (`user.logged_in` e os demais) no tópico `vortex-user-events`, que o pipeline de dados junta aos movimentos, suba o Kafka do `docker-compose.kafka-simple.yml` (broker `kafka:19092` na rede `vortex-simple`) e passe o perfil kafka:

```bash
cd infra/docker
docker compose -f docker-compose.kafka-simple.yml up -d kafka
QUARKUS_PROFILE=leve,kafka docker compose -f docker-compose.auth.yml up -d
```

Mantenha o `leve` na lista: sem ele o auth valida a senha do banco como em produção e recusa a senha local do compose. Outro broker vai em `KAFKA_BOOTSTRAP_SERVERS`.

O PostgreSQL 18 guarda os dados no volume `vortex-auth-db-data-pg18`. O volume antigo `docker_auth-db-data` tem um cluster do PostgreSQL 17 na raiz, e a imagem 18 se recusa a subir em cima dele; ele nunca é apagado. Para trazer os usuários dele, com o Vortex parado: `bash scripts/migrar-auth-db-pg18.sh` (pg_dump do 17 numa cópia do volume e restauração no 18 numa transação só).

### Apenas Kafka
```bash
cd infra/docker
docker compose -f docker-compose.kafka-simple.yml up -d kafka
```

### Apenas RabbitMQ
```bash
cd infra/docker
docker compose -f docker-compose.rabbitmq.yml up -d rabbitmq
```

### nginx estático do modo leve (precisa dos dist/ que o modo leve compila)
```bash
cd infra/docker
docker compose -f docker-compose.leve.yml up -d vortex-static
```

As redes `vortex-simple`, `vortex-kafka-network` e `vortex-rabbitmq-network` são `external`: o `start-vortex.sh` e os scripts de `infra/scripts` criam as três quando faltam (`docker network create <nome>`).

## 📨 Kafka

### Configuração Simplificada (Recomendada)
- Arquivo: `docker-compose.kafka-simple.yml`
- Broker: `localhost:9092` (host) e `kafka:19092` (containers na rede `vortex-simple`)
- KRaft de nó único: o mesmo processo é broker e controller; não há ZooKeeper (a porta 2181 saiu)
- Kafka UI: http://localhost:8090, só com `--profile ui`
- Dados na camada do container: somem no `docker compose down`

### Tópicos
Criados pelo próprio backend (`KafkaConfig`) e por auto-create no broker:
- `vortex.movimento.estoque` - Movimentações de estoque
- `vortex.produto.events` - Eventos de produtos
- `vortex.alertas.estoque` - Alertas de estoque baixo
- `vortex.relatorios.events` - Eventos de relatórios
- `vortex.auditoria` - Eventos de auditoria

### Comandos Úteis
A imagem nativa não traz as CLIs do Kafka; use a imagem JVM numa execução avulsa:
```bash
# Listar tópicos
docker run --rm --network vortex-simple apache/kafka:4.4.0 \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --list

# Consumer groups
docker run --rm --network vortex-simple apache/kafka:4.4.0 \
  /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:19092 --list
```

Com o `docker-compose.kafka.yml` (rede `vortex-kafka-network`), as CLIs ficam no container do profile `tools`: `docker exec vortex-kafka-tools kafka-topics --bootstrap-server kafka:19092 --list`.

## 🐰 RabbitMQ

### Configuração Padrão
- Arquivo: `docker-compose.rabbitmq.yml` (mais `rabbitmq/20-vortex.conf`)
- Management UI: http://localhost:15672
- AMQP Port: localhost:5672
- Usuário: vortex / Senha: vortex123
- Virtual Host: vortex-vhost

### Exchanges e Queues
- `vortex.movimento.exchange` - Movimentações de estoque
- `vortex.produto.exchange` - Eventos de produtos
- `vortex.alerta.exchange` - Alertas de estoque
- `vortex.auditoria.exchange` - Eventos de auditoria
- `vortex.user.events` - Eventos do serviço de login (chave `user.auth.auth`), sem fila ligada

### Comandos Úteis
```bash
# Listar filas
docker exec vortex-rabbitmq rabbitmqctl list_queues

# Listar exchanges
docker exec vortex-rabbitmq rabbitmqctl list_exchanges

# Listar bindings
docker exec vortex-rabbitmq rabbitmqctl list_bindings

# Status do RabbitMQ
docker exec vortex-rabbitmq rabbitmq-diagnostics status
```

## 🗄️ Oracle Database

### Configuração
- Imagem: `gvenzl/oracle-free:23.26.4-slim-faststart` (Oracle Database Free 23ai, sem login no registry)
- Porta: 1521
- Serviço (PDB): FREEPDB1
- Usuário da aplicação: vortex_user (`APP_USER`), com a senha de `ORACLE_APP_USER_PASSWORD` na primeira subida do volume, obrigatória e sem padrão
- SYS e SYSTEM: senha de `ORACLE_PASSWORD` na primeira subida do volume, obrigatória e sem padrão
- Volume: `vortex-oracle-data`

### Scripts de Inicialização
O `oracle/init/01-init-schema.sql` roda automaticamente na primeira inicialização do volume e dá os privilégios do `vortex_user`. Tabelas e sequences ficam com o Hibernate; o banco começa sem dados.

Detalhes em [docs/README-ORACLE.md](docs/README-ORACLE.md).

## 🔧 Troubleshooting

### Kafka não inicia
```bash
# Executar correção automática (recria o container; nenhum volume é apagado)
./infra/kafka/fix-kafka-issues.sh

# Ou usar o script principal
./start-vortex.sh --fix-kafka
```

### Oracle demora para iniciar
- A primeira subida baixa a imagem e copia o banco pronto para o volume
- Verifique logs: `docker logs vortex-db -f`
- Aguarde o healthcheck ficar "healthy"

### Portas ocupadas
```bash
# Quem escuta em cada porta (processos do host)
lsof -iTCP:8080 -sTCP:LISTEN

# Portas publicadas por containers
docker ps --format 'table {{.Names}}\t{{.Ports}}'

# Parar todos os serviços
./start-vortex.sh --stop
```

## 🎯 Próximos Passos

- [ ] Implementar configuração SQS
- [ ] Adicionar monitoramento (Prometheus/Grafana)
- [ ] Configurar backup automático Oracle
- [ ] Implementar health checks avançados
- [ ] Adicionar SSL/TLS para produção
