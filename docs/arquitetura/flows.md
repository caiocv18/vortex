# Runtime flows

*[Leia em português](flows.pt-BR.md)*

## Signing in

```mermaid
sequenceDiagram
    autonumber
    actor U as Inventory user
    participant S as Sign-in app
    participant A as Authorization service
    participant I as Inventory app
    participant P as Application service

    U->>S: e-mail and password
    S->>A: POST /api/auth/login
    A-->>S: access and refresh tokens (RSA-signed JWT)
    A-)A: user event, when a broker profile is on
    S->>I: redirect, refresh token in the URL fragment
    I->>I: reads and clears the fragment before the router
    I->>A: POST /api/auth/refresh
    A-->>I: new access and refresh tokens
    I->>P: GET /api/... with Authorization: Bearer
    P->>A: POST /api/auth/validate-token (JwtAuthenticationFilter)
    alt authorization service answers
        A-->>P: valid, username, roles
    else call fails (fallback of AuthServiceClient)
        P->>P: AuthTokenVerifier checks the signature with the public key
    end
    P-->>I: data allowed by the role matrix
```

## Renewing the session

```mermaid
sequenceDiagram
    autonumber
    participant I as Inventory app
    participant A as Authorization service
    participant D as Auth database

    I->>A: POST /api/auth/refresh, the stored refresh token
    A->>A: checks signature, issuer, expiration and type
    A->>D: finds the row by the SHA-256 of the token, in a family with no revoked row
    alt first use, or rotated less than 10 s ago
        A->>D: marks the row as rotated, adds the next one to the family
        A-->>I: new access and refresh tokens
    else rotated before that: a copy
        A->>D: revokes the family, writes REFRESH_TOKEN_REUSED to the audit log
        A-->>I: 401, and the app goes to the sign-in page
    else the service fails
        A-->>I: 500, and the app keeps the session
    end
```

A family is a session: it starts at the sign-in, keeps that expiration however many times it is renewed, and
ends as a whole on logout, password reset or reuse
([ADR 0022](../adr/0022-refresh-token-rotation-and-reuse-detection.md)).

## A stock movement

```mermaid
sequenceDiagram
    autonumber
    actor U as Inventory user
    participant I as Inventory app
    participant P as Application service
    participant D as Inventory database
    participant B as Broker (Kafka profile)

    U->>I: records an inbound or outbound movement
    I->>P: POST /api/movimentos
    P->>D: saves the movement, updates the stock
    P-->>I: 201 Created with the movement
    opt broker available
        P-)B: vortex.movimento.estoque
        P-)B: vortex.auditoria
        P-)B: vortex.alertas.estoque, when the stock runs out
        B-)P: listeners in the vortex-*-group consumer groups
        P->>P: EventosNegocioHandler reacts to each event
    end
```

The broker is optional: with none available, `MovimentoEstoqueService` saves the movement and skips the
events. With RabbitMQ the same events go through that broker; with the `sqs` profile they go to one SNS topic,
and each consumer reads them from its own SQS queue ([ADR 0018](../adr/0018-events-through-sns-and-sqs-in-the-cloud.md)).

## An unusual withdrawal reaches Turnward

```mermaid
sequenceDiagram
    autonumber
    participant B as Broker (Kafka profile)
    participant A as Alerting service
    participant D as Alerts database
    participant T as Turnward webhook

    B-)A: vortex.movimento.estoque, a withdrawal
    A->>D: reads the product's latest 30 withdrawals
    A->>D: one transaction: the movement as processed,<br/>the alert born PENDENTE (or SUPRIMIDA in the cooldown)
    loop every 2 s, oldest pending first
        A->>D: reads the pending alerts
        A->>T: POST /webhooks/alertmanager (Alertmanager v4)
        alt 2xx, a new turn or the one it already had
            A->>D: ENVIADA
        else 4xx other than 408 and 429
            A->>D: RECUSADA, never sent again
        else 5xx, 408, 429, a redirect or no answer
            A->>A: stops the round, the alert stays PENDENTE
        end
    end
```

Turnward derives the turn from the labels and `startsAt`, which come from the stored alert, so sending
it again after a crash or a lost answer opens no second turn
([ADR 0017](../adr/0017-unusual-withdrawals-and-alert-delivery-from-the-database.md)). Without
`ALERTING_WEBHOOK_URL` the alerts are only stored.
