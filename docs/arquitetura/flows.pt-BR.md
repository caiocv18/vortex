# Fluxos em execução

*[Read in English](flows.md)*

## Login

```mermaid
sequenceDiagram
    autonumber
    actor U as Usuário do estoque
    participant S as App de login
    participant A as Serviço de autorização
    participant I as App de estoque
    participant P as Serviço de aplicação

    U->>S: e-mail e senha
    S->>A: POST /api/auth/login
    A-->>S: access e refresh token (JWT assinado com RSA)
    A-)A: evento de usuário, com um perfil de broker ligado
    S->>I: redireciona, refresh token no fragmento da URL
    I->>I: lê e limpa o fragmento antes do router
    I->>A: POST /api/auth/refresh
    A-->>I: access token novo
    I->>P: GET /api/... com Authorization: Bearer
    P->>A: POST /api/auth/validate-token (JwtAuthenticationFilter)
    alt o serviço de autorização responde
        A-->>P: valid, username, roles
    else a chamada falha (fallback do AuthServiceClient)
        P->>P: AuthTokenVerifier confere a assinatura com a chave pública
    end
    P-->>I: dados que a matriz de papéis permite
```

## Um movimento de estoque

```mermaid
sequenceDiagram
    autonumber
    actor U as Usuário do estoque
    participant I as App de estoque
    participant P as Serviço de aplicação
    participant D as Banco do estoque
    participant B as Broker (perfil kafka)

    U->>I: registra uma entrada ou saída
    I->>P: POST /api/movimentos
    P->>D: grava o movimento e atualiza o estoque
    P-->>I: 201 Created com o movimento
    opt broker disponível
        P-)B: vortex.movimento.estoque
        P-)B: vortex.auditoria
        P-)B: vortex.alertas.estoque, quando o estoque zera
        B-)P: listeners nos consumer groups vortex-*-group
        P->>P: EventosNegocioHandler reage a cada evento
    end
```

O broker é opcional: sem nenhum disponível, o `MovimentoEstoqueService` grava o movimento e pula os
eventos. Com RabbitMQ, os mesmos eventos passam por aquele broker; com o perfil `sqs`, vão para um tópico SNS só,
e cada consumidor os lê da própria fila SQS ([ADR 0018](../adr/0018-events-through-sns-and-sqs-in-the-cloud.md)).

## Uma saída anômala chega ao Turnward

```mermaid
sequenceDiagram
    autonumber
    participant B as Broker (perfil kafka)
    participant A as Serviço de alertas
    participant D as Banco de alertas
    participant T as Webhook do Turnward

    B-)A: vortex.movimento.estoque, uma saída
    A->>D: lê as últimas 30 saídas do produto
    A->>D: uma transação: o movimento como processado,<br/>o alerta nascido PENDENTE (ou SUPRIMIDA no cooldown)
    loop a cada 2 s, do pendente mais antigo
        A->>D: lê os alertas pendentes
        A->>T: POST /webhooks/alertmanager (Alertmanager v4)
        alt 2xx, turno novo ou o que já existia
            A->>D: ENVIADA
        else 4xx que não seja 408 nem 429
            A->>D: RECUSADA, nunca reenviado
        else 5xx, 408, 429, redirecionamento ou sem resposta
            A->>A: encerra a rodada, o alerta segue PENDENTE
        end
    end
```

O Turnward deriva o turno dos rótulos e do `startsAt`, que saem do alerta gravado, então reenviar depois
de uma queda ou de uma resposta perdida não abre um segundo turno
([ADR 0017](../adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)). Sem
`ALERTING_WEBHOOK_URL`, os alertas só ficam gravados.
