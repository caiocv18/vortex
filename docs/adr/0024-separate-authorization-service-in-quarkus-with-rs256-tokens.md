# 24. A separate authorization service, in Quarkus, with RS256 tokens

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

This record is written after the fact. The authorization service entered the repository on 2025-07-05 (`da1bb6a`). An [archived chat](../archive/chats/Integracao_Autorizacao_Aplicacao.md) of that month, in Portuguese, compares a shared database with separate ones and REST with messaging, and picks separate databases and REST. No document says why the service is in Quarkus or why it signs with RS256. The reason for Quarkus below is the owner's answer, given on 2026-12-28. The rest is read from today's code.

Facts that frame the decision, as of 2026-12-28:

- Sign-up, sign-in, password recovery, refresh tokens and the audit log live in `backend/vortex-authorization-service`, with a PostgreSQL database of its own.
- Two other backends have to know who is calling and with which roles: the application service (Java, Spring Boot) and the alerting service of [ADR 0013](0013-stock-alerts-in-a-kotlin-service.md) (Kotlin, Spring Boot).
- For a request with a token, both ask `POST /api/auth/validate-token`, which reads the account and its roles from the database.
- An access token lives 15 minutes and carries the user name, the e-mail, the roles and whether the account is active. A refresh token lives 7 days.

## Decision

- **Authentication is a service of its own**, with its own database, process, port and image. Password hashes and refresh tokens never reach the process or the database of the inventory, and a service that has to check a user depends on this one, not on the application service.
- **It is written in Quarkus, while the application service is in Spring Boot, to learn Quarkus.** That is the only reason the owner gives, and the repository records no technical comparison between the two.
- **Tokens are signed with RS256.** Only the authorization service holds the private key. Whoever checks a token needs the public key, which cannot sign one.
- **Tokens are checked at the source while it answers.** `validate-token` refuses a deactivated account and answers with the roles of that moment. The alerting service asks every time. The application service has a circuit breaker: after repeated failures or slow answers it stops asking for 30 seconds.
- **Without an answer, the token is checked locally** with the public key: signature, issuer, expiration and the claims that only an access token has (`AuthTokenVerifier` in the application service, `VerificadorTokenLocal` in the alerting service). The roles then come from the token, so a role taken away or an account deactivated after it was issued still counts until it expires. Without a key, every token is refused.

## Alternatives considered

Weighed for this record. In July 2025 only the database and the way to call the service were compared.

- **Authentication inside the application service.** One process and one database less. The alerting service would then depend on the application service to check a token, and the same database would hold the stock and the passwords.
- **Spring Boot here too.** One framework to update and one set of conventions. It would have taught nothing about Quarkus.
- **A ready identity provider, such as Keycloak or Amazon Cognito.** Sign-in, second factor and key rotation maintained by someone else, and the usual choice for a product. It would replace this service, and with it the code written to learn the framework.
- **HS256, with a secret that the services share.** Every service able to check a token could also create one. The first fallback of the application service was a version of this, for a few hours on 2026-11-07 (`c1ef121`, fixed in `1f4b035`): it used an HMAC secret of its own, refused the real tokens and accepted any token forged with the default secret.
- **Only the local check, without asking the source.** No extra call and no dependency at runtime, but a deactivated account or a removed role would always keep working until the token expires.

## Consequences

- Two frameworks to keep up to date. Each has its own majors, test tools, configuration names and telemetry support ([ADR 0009](0009-native-opentelemetry-without-an-agent.md)).
- A request with a token costs one call to this service and a read of its database.
- While the authorization service is down, nobody signs in or renews a session. The other services, when they have the public key, keep answering whoever holds a valid access token until it expires: 15 minutes after it was issued, plus 30 seconds of clock tolerance.
- A logout does not cut the access token. `validate-token` looks at the account, not at the session, so the token works until it expires.
- The public key is a copy in each service, read at startup. After a key change, a service left with the old copy still accepts tokens of the old key while the authorization service does not answer, so the three change together.
- Whoever has the private key can create any token. Two pairs are public in this repository: one leaked in July 2025, which the three services refuse, and the test pair, kept on purpose, which no check refuses and which must never sign outside the tests ([exposed keys](../security/exposed-keys.md)).
- In light mode, with its AOT cache, this service starts in 2.8 to 2.9 s under a 224 MB heap limit, and the application service in 5.8 s under 320 MB ([launcher guide](../../README-LAUNCHER.md), in Portuguese). The two do different work, so the numbers do not compare the frameworks, and they were not a reason for the choice.

## References

- `backend/vortex-authorization-service/.../security/JwtService.java`, `service/AuthService.java`
- `backend/vortex-application-service/.../service/AuthServiceClient.java`, `service/AuthTokenVerifier.java`, `config/security/JwtAuthenticationFilter.java`
- `backend/vortex-alerting-service/.../seguranca/ValidadorToken.kt`, `VerificadorTokenLocal.kt`
- [Authentication guide](../authentication/README.md) and [role matrix](../security/roles.md)
