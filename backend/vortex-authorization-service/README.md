# Vortex Authorization Service

Serviço de autorização e autenticação do sistema Vortex, implementado com Quarkus e focado em alta performance e segurança.

## 🔐 Visão Geral

Este serviço oferece autenticação JWT completa, incluindo registro de usuários, login, refresh tokens e recuperação de senha, integrado com messaging para auditoria de eventos de segurança.

### Funcionalidades Principais
- ✅ **Registro de usuários** com validação robusta
- ✅ **Autenticação JWT** com access e refresh tokens
- ✅ **Recuperação de senha** por email
- ✅ **Rate limiting** para proteção contra ataques
- ✅ **Auditoria de segurança** via messaging
- ✅ **Validação de políticas** de senha complexa
- ✅ **Criptografia BCrypt** com 12 rounds

## 🛠 Tecnologias

- **Java 27** - Linguagem principal
- **Quarkus 3.40** - Framework reativo
- **PostgreSQL** - Banco de dados (H2 para testes, menos o `RefreshTokenPostgresTest`)
- **BCrypt** - Criptografia de senhas
- **JWT** - Autenticação stateless
- **Jakarta Bean Validation** - Validação de dados
- **Panache** - ORM simplificado
- **SmallRye Messaging** - Integração com Kafka/RabbitMQ

## 🚀 Quick Start

### Pré-requisitos
- Java 27 (o `./mvnw` traz o Maven)
- Docker, para o PostgreSQL local e para o `RefreshTokenPostgresTest`, que sobe um PostgreSQL 18 pelo Testcontainers e falha sem ele. O H2 só roda nos testes
- O par de chaves RSA, criado uma vez: [Chaves RSA do JWT](#chaves-rsa-do-jwt)

### Execução Local
```bash
# Modo desenvolvimento (perfil dev: PostgreSQL local do docker-compose.auth.yml, com a senha local)
docker compose -f ../../infra/docker/docker-compose.auth.yml up -d auth-db
./mvnw quarkus:dev

# Build para produção. O perfil prod lê POSTGRES_DB_PASSWORD sem padrão e recusa uma senha fraca
./mvnw package
POSTGRES_DB_URL=jdbc:postgresql://<host>:5432/vortex_auth POSTGRES_DB_PASSWORD='<senha forte do banco>' \
  java -jar target/quarkus-app/quarkus-run.jar
```

### Usando o Launcher Principal
```bash
# Do diretório raiz do projeto. Sobe este serviço junto com o resto do Vortex e cria as chaves RSA
./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

## 📡 API Endpoints

### Base URL
- **Development**: `http://localhost:8081/api/auth`
- **Documentation**: `http://localhost:8081/q/swagger-ui`
- **Health Check**: `http://localhost:8081/q/health`

### Autenticação

#### POST /api/auth/register
Registra novo usuário no sistema.

**Request Body:**
```json
{
  "email": "user@example.com",
  "username": "johndoe",
  "password": "SecurePass@123",
  "confirmPassword": "SecurePass@123"
}
```

**Response (201):**
```json
{
  "success": true,
  "message": "Registration successful",
  "data": {
    "accessToken": "eyJhbGciOiJSUzI1NiJ9...",
    "refreshToken": "eyJhbGciOiJSUzI1NiJ9...",
    "tokenType": "Bearer",
    "expiresIn": 900,
    "user": {
      "id": "550e8400-e29b-41d4-a716-446655440000",
      "email": "user@example.com",
      "username": "johndoe",
      "isActive": true,
      "isVerified": true,
      "roles": ["USER"]
    }
  },
  "timestamp": "2026-12-22T09:00:00-03:00"
}
```

#### POST /api/auth/login
Autentica usuário existente.

**Request Body:**
```json
{
  "identifier": "user@example.com", // email ou username
  "password": "SecurePass@123"
}
```

**Response (200):** o mesmo envelope do cadastro (`success`, `message`, `data` e `timestamp`), com `"message": "Login successful"`. O `validate-token` é o único que responde sem o envelope.

#### POST /api/auth/refresh
Renova access token usando refresh token. O serviço confere a assinatura com o par de chaves atual, o emissor, a validade e o tipo `refresh`, e só então procura o token no banco, onde a sessão dele não pode estar revogada. Todas essas recusas respondem o mesmo 401, sem dizer o motivo. Falha do serviço (banco fora, por exemplo) é 500, e o token continua valendo.

A resposta tem o mesmo envelope do login e traz um **refresh token novo**: o cliente passa a usar esse, e o anterior foi trocado ([ADR 0022](../../docs/adr/0022-refresh-token-rotation-and-reuse-detection.md)).

- O token já trocado ainda renova por 10 segundos, para duas abas que renovam juntas. Depois disso ele é tratado como cópia: a sessão inteira é revogada, com `REFRESH_TOKEN_REUSED` em `auth.audit_logs`, e o token mais novo também passa a receber 401.
- Renovar não estende a sessão: ela vence 7 dias depois do login.

**Request Body:**
```json
{
  "refreshToken": "eyJhbGciOiJSUzI1NiJ9..."
}
```

#### POST /api/auth/logout
Revoga a sessão: todos os refresh tokens dela, qualquer que seja o enviado. O access token já emitido continua valendo até expirar.

**Request Body:**
```json
{
  "refreshToken": "eyJhbGciOiJSUzI1NiJ9..."
}
```

#### POST /api/auth/forgot-password
Inicia processo de recuperação de senha.

**Request Body:**
```json
{
  "email": "user@example.com"
}
```

#### POST /api/auth/reset-password
Reset senha usando token de recuperação.

**Request Body:**
```json
{
  "token": "reset_token_here",
  "password": "NewSecurePass@456",
  "confirmPassword": "NewSecurePass@456"
}
```

#### POST /api/auth/validate-token
Valida se um JWT token é válido.

**Request Body:**
```json
{
  "token": "eyJhbGciOiJSUzI1NiJ9..."
}
```

**Response:**
```json
{
  "valid": true,
  "userId": "550e8400-e29b-41d4-a716-446655440000",
  "username": "johndoe",
  "roles": ["USER"]
}
```

## 🏗 Arquitetura

### Estrutura do Projeto
```
src/main/java/br/com/vortex/authorization/
├── config/           # Configurações (Messaging)
├── dto/              # Data Transfer Objects
├── entity/           # Entidades JPA (User, Role, Token, etc.)
├── event/            # Eventos de auditoria
├── resource/         # Controllers REST (JAX-RS)
├── security/         # JWT e Password services
└── service/          # Lógica de negócio
```

### Entidades Principais

#### User
- `id` (UUID) - Identificador único
- `email` (String, unique) - Email do usuário
- `username` (String, unique) - Nome de usuário
- `isActive` (Boolean) - Status ativo
- `isVerified` (Boolean) - Email verificado
- `createdAt` / `updatedAt` - Timestamps

#### Credential
- `user` (User) - Relacionamento com usuário
- `passwordHash` (String) - Hash BCrypt da senha
- `createdAt` / `updatedAt` - Timestamps

#### RefreshToken
- `user` (User) - Relacionamento com usuário
- `tokenHash` (String, unique) - SHA-256 do token, em hexadecimal. O token em claro só existe na resposta
- `familyId` (UUID) - Sessão a que o token pertence: um por login ou cadastro
- `rotatedAt` (OffsetDateTime) - Data da troca por outro token; nula no token em uso
- `expiresAt` (OffsetDateTime) - Data de expiração, a mesma em toda a família
- `revoked` (Boolean) - Status de revogação. Uma linha revogada basta para a família não valer mais

#### Role
- `name` (String) - Nome da role (USER, ADMIN)
- `description` (String) - Descrição da role

### Políticas de Senha
```yaml
Comprimento: 8-128 caracteres
Obrigatório:
  - Pelo menos 1 letra maiúscula
  - Pelo menos 1 letra minúscula  
  - Pelo menos 1 número
  - Pelo menos 1 caracter especial (!@#$%^&*()_+-=[]{}|;:,.<>?)
```

### JWT Configuration
- **Algorithm**: RS256 (RSA with SHA-256)
- **Access Token TTL**: 15 minutos (`JWT_ACCESS_TOKEN_EXPIRATION`)
- **Refresh Token TTL**: 7 dias a partir do login (`JWT_REFRESH_TOKEN_EXPIRATION`)
- **Tolerância ao reuso**: 10 segundos depois da troca (`JWT_REFRESH_TOKEN_REUSE_TOLERANCE`; `0s` desliga)
- **Keys**: RSA 2048-bit (privateKey.pem / publicKey.pem), ver [Chaves RSA do JWT](#chaves-rsa-do-jwt)

### Chaves RSA do JWT

O serviço assina os tokens com `src/main/resources/jwt/privateKey.pem` e os confere com `src/main/resources/jwt/publicKey.pem`. No `application.properties` são `smallrye.jwt.sign.key.location=jwt/privateKey.pem` e `mp.jwt.verify.publickey.location=jwt/publicKey.pem`, caminhos no classpath. Os dois arquivos ficam fora do git (`*.pem` no `.gitignore`) e entram no jar pelo `mvn package`, em `jwt/`.

- O `start-vortex.sh` gera o par quando ele falta.
- Para gerar à mão, de dentro de `backend/vortex-authorization-service`:

```bash
mkdir -p src/main/resources/jwt
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out src/main/resources/jwt/privateKey.pem
openssl pkey -in src/main/resources/jwt/privateKey.pem -pubout -out src/main/resources/jwt/publicKey.pem
```

O `genpkey` grava a chave privada em PKCS#8 (`BEGIN PRIVATE KEY`), o formato que o SmallRye JWT lê.

**Troca do par.** O par que esteve no git em julho de 2025 está registrado em [docs/security/exposed-keys.md](../../docs/security/exposed-keys.md) (em inglês), e o serviço não sobe com ele. Se a chave privada vazou, a ordem importa:

1. Pare primeiro o serviço de aplicação e o de alertas, e só depois o de autorização. Os dois primeiros guardam uma cópia da chave pública (`AUTH_JWT_PUBLIC_KEY_LOCATION`), lida uma vez na subida. Com a cópia antiga, sempre que a chamada ao `validate-token` falha (autorização fora do ar, lenta ou com erro, ou circuito aberto no de aplicação), eles aceitam qualquer token assinado com a chave vazada, com os papéis que o token disser.
2. Com os três parados, gere o par novo e reempacote o serviço de autorização. As chaves vão dentro do jar: reiniciar sem `./mvnw package`, ou sem refazer a imagem, volta com o par antigo. O `start-vortex.sh` e o `quarkus:dev` reempacotam sozinhos, e com as chaves fora do classpath basta trocar os arquivos. Não é preciso revogar os refresh tokens no banco: o `POST /api/auth/refresh` confere a assinatura, então o par novo recusa todos os que o antigo assinou, e quem estava logado entra de novo com a senha.
3. Dê a chave pública nova aos outros dois e suba os três. Para conferir que o jar levou o par novo, este comando, de dentro do módulo, não pode mostrar diferença: `unzip -p target/quarkus-app/app/*.jar jwt/publicKey.pem | diff - src/main/resources/jwt/publicKey.pem`. Um access token antigo recusado não prova a troca: ele vence em 15 minutos com qualquer par.

**Checkout antigo.** Até a atualização de novembro de 2026 as chaves ficavam em `src/main/resources/META-INF/resources/`, pasta que o Quarkus serve como arquivo estático: `GET /privateKey.pem` entregava a chave de assinatura. O git não move arquivo ignorado, então num checkout antigo mova os dois `.pem` para `src/main/resources/jwt/` e apague os de `META-INF/resources/`. Sem isso o serviço sobe do mesmo jeito, porque uma chave ausente ou ilegível só vira erro no primeiro uso, mas todo login e todo cadastro falham com 500. Apague também a pasta `target/` do módulo: o Maven não tira de `target/classes` o que sumiu da origem, e o `GET /privateKey.pem` continuaria respondendo.

Mover o par só serve se ninguém mais alcançava a máquina e se ele nunca esteve no git. Fora disso, trate como vazamento: apague as duas chaves de `META-INF/resources/` e faça a troca do par. Se elas ficarem lá, o `start-vortex.sh` move o par antigo em vez de gerar um novo. Com o par registrado em [docs/security/exposed-keys.md](../../docs/security/exposed-keys.md), ou sem o `openssl` para comparar, ele para com erro, sem mover nada.

Para usar chaves fora do classpath (montadas num container, por exemplo), sobrescreva os dois caminhos pelas variáveis `SMALLRYE_JWT_SIGN_KEY_LOCATION` e `MP_JWT_VERIFY_PUBLICKEY_LOCATION`, com o prefixo `file:` (`file:/run/secrets/privateKey.pem`).

A suíte de testes não usa essas chaves: ela tem um par próprio, versionado, em `src/test/resources/jwt-test/`.

## 🧪 Testes

### Estratégia Implementada

#### Testes de Registro de Usuário (42 testes)
- **3 categorias**: Unitários, Integração e Validação
- **Environment isolado** sem dependências externas
- **BCrypt testing** com configuração de 12 rounds
- **JaCoCo Coverage** com relatórios HTML, XML e CSV automáticos
- **Quality Gates** com cobertura mínima configurada

#### Testes de Recuperação de Senha (56 testes) ✅ 100% ESTÁVEIS
- **4 categorias especializadas**: Service, Resource, Security, Validation
- **Cobertura completa** do fluxo de password recovery
- **Testes de segurança** focados em vulnerabilidades e ataques
- **Validação abrangente** de DTOs e políticas de senha
- **Correções implementadas**: Rate limiting, token invalidation, concurrent handling, timing attacks

### Execução dos Testes

#### Testes de Registro
```bash
# Script especializado (recomendado)
./scripts/run-auth-registration-tests.sh --all

# Testes unitários apenas
./scripts/run-auth-registration-tests.sh --unit

# Com cobertura de código JaCoCo
./scripts/run-auth-registration-tests.sh --coverage

# Modo CI completo (coverage + reports)
./scripts/run-auth-registration-tests.sh --ci

# Modo watch para desenvolvimento
./scripts/run-auth-registration-tests.sh --watch
```

#### Testes de Recuperação de Senha
```bash
# Todos os testes de password recovery (56 testes)
./scripts/run-auth-password-recovery-tests.sh --all

# Por categoria específica
./scripts/run-auth-password-recovery-tests.sh --unit        # Service tests (15)
./scripts/run-auth-password-recovery-tests.sh --integration # Resource tests (15)
./scripts/run-auth-password-recovery-tests.sh --security    # Security tests (8)
./scripts/run-auth-password-recovery-tests.sh --validation  # Validation tests (18)

# Com cobertura de código JaCoCo
./scripts/run-auth-password-recovery-tests.sh --coverage

# Modo CI completo (coverage + reports)
./scripts/run-auth-password-recovery-tests.sh --ci

# Modo watch para desenvolvimento
./scripts/run-auth-password-recovery-tests.sh --watch

# Execução rápida (skip tests lentos)
./scripts/run-auth-password-recovery-tests.sh --quick
```

#### Maven Tradicional
```bash
# Todos os testes
mvn test

# Apenas testes específicos
mvn test -Dtest="*PasswordRecovery*"
mvn test -Dtest="SimplePasswordServiceTest"

# Com cobertura manual
mvn test jacoco:report
```

### Cobertura de Testes

#### Registro de Usuário
- **SimplePasswordServiceTest**: 24 testes (validação e criptografia)
- **ValidationTest**: 10 testes (DTOs com Bean Validation)
- **SimpleAuthServiceTest**: 8 testes (estruturas e TestDataBuilder)

#### Recuperação de Senha
- **PasswordRecoveryServiceTest**: 15 testes (lógica de negócio)
- **PasswordRecoveryResourceTest**: 15 testes (endpoints REST)
- **PasswordRecoverySecurityTest**: 8 testes (segurança e vulnerabilidades)
- **PasswordRecoveryValidationTest**: 18 testes (validação de DTOs)

### Relatórios de Cobertura
- **HTML Visual**: `coverage-reports/auth-registration/index.html`
- **XML CI/CD**: `coverage-reports/auth-registration/jacoco.xml`
- **CSV Dados**: `coverage-reports/auth-registration/jacoco.csv`
- **Cobertura Atual**: ~64% PasswordService (área principal dos testes)

## 🔧 Configuração

### Variáveis de Ambiente
```bash
# Database
QUARKUS_DATASOURCE_USERNAME=vortex_auth
QUARKUS_DATASOURCE_PASSWORD=secure_password
QUARKUS_DATASOURCE_JDBC_URL=jdbc:postgresql://localhost:5432/vortex_auth

# JWT (padrão: jwt/privateKey.pem e jwt/publicKey.pem no classpath)
SMALLRYE_JWT_SIGN_KEY_LOCATION=file:/path/to/privateKey.pem
MP_JWT_VERIFY_PUBLICKEY_LOCATION=file:/path/to/publicKey.pem

# Proxy reverso: IPs ou CIDRs cujo X-Forwarded-For vale como IP do cliente.
# Sem a variável, nenhum proxy é confiável e o cabeçalho é ignorado.
TRUSTED_PROXIES=10.0.0.5

# Eventos de autenticação (precisa do perfil kafka ou rabbitmq, e nos dois o padrão é true)
AUTH_EVENT_ENABLED=false

# RabbitMQ (perfil rabbitmq). O launcher já passa as cinco; à mão, usuário e senha são os do docker-compose.rabbitmq.yml
RABBITMQ_HOST=localhost
RABBITMQ_PORT=5672
RABBITMQ_USERNAME=...
RABBITMQ_PASSWORD=...
RABBITMQ_VHOST=vortex-vhost

# Password Policy
AUTH_PASSWORD_MIN_LENGTH=8
AUTH_PASSWORD_MAX_LENGTH=128
AUTH_PASSWORD_REQUIRE_UPPERCASE=true
AUTH_PASSWORD_REQUIRE_LOWERCASE=true
AUTH_PASSWORD_REQUIRE_NUMBERS=true
AUTH_PASSWORD_REQUIRE_SPECIAL_CHARS=true

# Rate Limiting do login
AUTH_RATE_LIMIT_LOGIN_ATTEMPTS=5
AUTH_RATE_LIMIT_WINDOW_MINUTES=15

# Papel de quem se cadastra: USER (padrão) ou VIEWER, que só lê.
# Qualquer outro valor, inclusive vazio, impede a subida.
# O docker-compose.auth.yml não repassa a variável: no container dele, toda conta nova nasce USER, sem aviso.
AUTH_DEFAULT_ROLE=USER
```

### Profiles Disponíveis
- `dev` - PostgreSQL local, logging debug
- `leve` - PostgreSQL local, pool pequeno e e-mail só no log; é o do `java -jar` do launcher
- `test` - H2 in-memory, só nos testes
- `prod` - PostgreSQL, configurações de produção
- `kafka` e `rabbitmq` - somados a um dos outros (`leve,kafka`), ligam o conector e a publicação dos eventos

### Messaging Configuration
Os eventos saem pelo canal `user-events` e ficam ligados por padrão nos perfis `kafka` e `rabbitmq`, por exemplo com `-Dquarkus.profile=leve,kafka`. `AUTH_EVENT_ENABLED=false` desliga, e sem perfil de mensageria eles ficam desligados.

- **Kafka**, tópico `vortex-user-events`: o pipeline de `data/` junta o `username` desses eventos com o `userId` dos movimentos do app.
- **RabbitMQ**, exchange `vortex.user.events` (topic, durável), com a chave de roteamento `user.auth.auth`: ligue a fila por `user.auth.*` e separe os eventos pelo campo `eventType`. `AUTH_EVENT_ROUTING_KEY` troca a última parte. A exchange só é declarada no primeiro evento; quem subir antes a declara igual.

```properties
# application.properties (perfil kafka)
%kafka.mp.messaging.outgoing.user-events.connector=smallrye-kafka
%kafka.mp.messaging.outgoing.user-events.topic=vortex-user-events
# Produtor idempotente: o kafka-clients exige acks=all
%kafka.kafka.acks=all
%kafka.kafka.enable.idempotence=true
```

- Um evento só sai depois do commit da transação que o gerou; no rollback ele é descartado.
- Nenhum evento leva o refresh token. O `sessionId` de login e logout é o id da família do refresh token: identifica a sessão, não a renova e é o mesmo depois de qualquer número de renovações.
- No modo dev o `AuthEventConsumer` de exemplo também lê o canal, junto com o conector (`@Broadcast` no emissor).

## 📊 Monitoring & Health

### Health Checks
```bash
curl http://localhost:8081/q/health
```

**Response:**
```json
{
  "status": "UP",
  "checks": [
    {
      "name": "Database connections health check",
      "status": "UP"
    },
    {
      "name": "Messaging health check",
      "status": "UP"
    }
  ]
}
```

### Metrics
Não há endpoint de métricas nem métrica de negócio. Com `VORTEX_OTEL_ENABLED=true`, as métricas da JVM e do HTTP saem por OTLP ([docs/observability](../../docs/observability/README.pt-BR.md)).

### Code Coverage (JaCoCo)
- **Endpoint**: `coverage-reports/auth-registration/index.html`
- **Formats**: HTML (visual), XML (CI/CD), CSV (data analysis)
- **Configuração**: Plugin Maven integrado com quality gates
- **Critérios**: 100% de linhas e de branches

### Logging
```yaml
# Structured logging em JSON
quarkus.log.console.json=true
quarkus.log.level=INFO
quarkus.log.category."br.com.vortex.authorization".level=DEBUG
```

## 🔒 Segurança

### Rate Limiting
O limite vale para o login e barra também o `forgot-password`. Por padrão são 5 falhas em 15 minutos (`AUTH_RATE_LIMIT_LOGIN_ATTEMPTS`, `AUTH_RATE_LIMIT_WINDOW_MINUTES`).

- As falhas recentes contam por e-mail **ou** por IP: 5 falhas de um IP bloqueiam esse IP para qualquer conta, e 5 falhas numa conta a bloqueiam de qualquer IP.
- A tentativa barrada pelo limite não conta como falha nova. O bloqueio acaba sozinho quando as falhas que o causaram saem da janela, mesmo que alguém continue tentando.
- A falha é gravada no mesmo commit do login, na conexão que ele já usa: logins errados simultâneos não esgotam o pool.
- O IP é o da conexão. O `X-Forwarded-For` só vale vindo de um endereço de `TRUSTED_PROXIES`, que por padrão não tem nenhum; um valor que não é IP literal é descartado. Atrás de um proxy, ele deve sobrescrever o cabeçalho (no nginx, `proxy_set_header X-Forwarded-For $remote_addr`), porque o Quarkus usa o primeiro valor da lista.
- Login com falha interna (banco fora, pool esgotado, chave ausente) responde 500 com mensagem genérica, não 401.

### Auditoria
Todos os eventos são auditados via messaging:
- `UserCreatedEvent` - Novo usuário registrado
- `UserLoggedInEvent` - Login bem-sucedido
- `UserLoggedOutEvent` - Logout do usuário
- `PasswordChangedEvent` - Senha alterada
- `PasswordResetRequestedEvent` - Reset de senha solicitado

### Headers de Segurança
```yaml
quarkus.http.cors.enabled=true
quarkus.http.cors.origins=${CORS_ALLOWED_ORIGINS:http://localhost:3001,http://localhost:5173,http://localhost:4173,http://localhost:3000}
quarkus.http.cors.headers=accept,authorization,content-type,x-requested-with
quarkus.http.cors.methods=GET,POST,PUT,DELETE,OPTIONS
```

## 🚀 Deploy

### Docker Build
```bash
mvn package
docker build -f src/main/docker/Dockerfile.jvm -t vortex/auth-service .
docker run -p 8081:8081 vortex/auth-service
```

### Native Build
```bash
mvn package -Pnative
docker build -f src/main/docker/Dockerfile.native -t vortex/auth-service-native .
```

### Kubernetes
O chart Helm de [`charts/vortex`](../../charts/vortex/README.md) sobe este serviço com o perfil `leve`, junto do PostgreSQL dele e do resto do modo leve. O par RSA e a senha do banco vêm de dois Secrets criados antes da instalação. O porquê está no [ADR 0023](../../docs/adr/0023-helm-chart-for-the-light-mode.md).

## 🛠 Desenvolvimento

### IDE Setup
- **IntelliJ IDEA**: Import como projeto Maven
- **VS Code**: Extension Pack for Java + Quarkus

### Debug Mode
```bash
mvn quarkus:dev -Ddebug=true
# Connect debugger to port 5005
```

### Live Reload
O Quarkus oferece hot reload automático em modo dev:
```bash
mvn quarkus:dev
# Modificações em código são aplicadas automaticamente
```

## 📋 TODO / Roadmap

### Próximas Implementações
- [ ] Email verification flow
- [ ] OAuth2 integration (Google, GitHub)
- [ ] Multi-factor authentication (MFA)
- [ ] Password history validation
- [ ] Account lockout mechanism
- [ ] CAPTCHA integration
- [ ] Session management dashboard

### Melhorias Técnicas
- [x] JaCoCo plugin para coverage reports (✅ Implementado)
- [x] Comprehensive password recovery test suite (✅ 56 testes estáveis)
- [x] Security vulnerability testing (✅ Rate limiting, timing attacks, token reuse)
- [x] Concurrent operation testing (✅ Thread-safe token handling)
- [ ] Performance benchmarks com JMH
- [ ] Load testing com Gatling
- [ ] Security scanning com OWASP ZAP
- [ ] Contract testing com Pact
- [ ] Integração com SonarQube para métricas avançadas

## 🐛 Troubleshooting

### Problemas Comuns

#### Port 8081 já em uso
```bash
# Verificar processos na porta
lsof -i :8081

# Matar processo específico
kill -9 <PID>

# Ou usar porta alternativa
mvn quarkus:dev -Dquarkus.http.port=8082
```

#### Database connection failed
```bash
# Verificar o container do PostgreSQL
docker ps --filter name=vortex-auth-db

# Subir, de dentro deste módulo
docker compose -f ../../infra/docker/docker-compose.auth.yml up -d auth-db
```

#### JWT keys not found
As chaves ficam em `src/main/resources/jwt/` (não na raiz de `src/main/resources` nem em `META-INF/resources`). Onde ficam, como gerar e como migrar um checkout antigo: [Chaves RSA do JWT](#chaves-rsa-do-jwt).

#### Tests failing
```bash
# Executar testes com debug
mvn test -X

# Apenas testes específicos
mvn test -Dtest="SimplePasswordServiceTest"

# Com profile específico
mvn test -Dquarkus.test.profile=test
```

## 📚 Referências

### Documentação
- [Quarkus Framework](https://quarkus.io/guides/)
- [JWT.io](https://jwt.io/) - JWT debugging
- [BCrypt](https://en.wikipedia.org/wiki/Bcrypt) - Password hashing
- [Jakarta Bean Validation](https://jakarta.ee/specifications/bean-validation/)
- [Panache ORM](https://quarkus.io/guides/hibernate-orm-panache)

### Security
- [OWASP Authentication Guidelines](https://owasp.org/www-project-authentication-cheat-sheet/)
- [OAuth 2.0 RFC](https://tools.ietf.org/html/rfc6749)
- [JWT Best Practices](https://tools.ietf.org/html/rfc8725)

---

## 📝 Licença

Este projeto faz parte do sistema Vortex - TCC PUCRS.

---

*Última atualização: Implementação completa do serviço de autorização com 42 testes de criação de conta e 56 testes de recuperação de senha - todos os testes passando com 100% de estabilidade.*