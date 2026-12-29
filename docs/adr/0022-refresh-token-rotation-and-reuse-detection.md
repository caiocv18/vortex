# 22. Refresh token rotation and reuse detection

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

A refresh token renews a session for seven days, and the inventory app keeps it in `localStorage`, an [accepted risk](../security/alert-triage.md#accepted-risks). Whoever copies one gets the session.

Facts that shaped this decision, as of 2026-12-28:

- `POST /api/auth/refresh` answered the same token it received, so a copy worked for the whole seven days, next to the original and without a trace.
- The JWT was stored in clear in `auth.refresh_tokens`: reading the table was enough to take over every open session.
- The inventory app and the Python client in `data/common` already store the refresh token of each answer. The sign-in app stopped renewing sessions ([alert triage](../security/alert-triage.md#accepted-risks)). No client has to change to receive a new token.
- Two tabs of the inventory app share the `localStorage` and nothing else: when the access token expires, both may send the same refresh token within the same second.
- The endpoint answered 401 to any exception, a database failure included, and the inventory app ends the session on a failed renewal. An outage signed everybody out.

## Decision

- **Every use rotates the token.** The row is marked with `rotated_at` in one conditional `UPDATE`, so only one of two simultaneous requests is the first, and a new row is born in the same family.
- **A family is a session.** Each sign-in or sign-up opens one, and `family_id` is the `sessionId` of the login and logout events, so both still match in the data pipeline after any number of renewals.
- **Reuse ends the family.** A rotated token that comes back means that two parties hold it, and the service cannot tell which one is the user. The whole family is revoked, `REFRESH_TOKEN_REUSED` goes to `auth.audit_logs`, and both parties get the 401 of an unknown token. The refusal commits (`dontRollbackOn`, as in the login), or the revocation would be undone by its own 401.
- **Ten seconds of tolerance**, in `auth.jwt.refresh-token-reuse-tolerance` (`JWT_REFRESH_TOKEN_REUSE_TOLERANCE`). Within it, a token already rotated still answers a new one in the same family, for tabs that renew together.
- **The family keeps the expiration of the sign-in.** Seven days after it, the user signs in again, as before; renewing never extends a session.
- **One revoked row ends the family.** The check looks for any revoked row of the family, not only at the row presented: a renewal that commits right after the revocation's `UPDATE` took its snapshot adds a row that the `UPDATE` never saw.
- **Only the SHA-256 of the token is stored.** The token carries a random id and an RSA signature, so there is nothing to guess and no need for a salt or a slow hash, and the lookup stays an index search.
- **Logout and password reset revoke families.** Any token of the family will do for the logout, so a tab that still holds an older one ends the session too.
- **Migration V7 deletes the open sessions.** Only local databases exist, and everybody signs in once more.
- **Only a 401 ends the session.** A failure of the service answers 500 with a generic message and rolls the rotation back, and the inventory app keeps the session on it, on a lost connection and on a timeout.

## Alternatives considered

- **Revoking on any reuse, without tolerance.** The strictest reading of RFC 9700, but two tabs waking up together would sign the user out.
- **A lock shared by the tabs (Web Locks API) instead of the tolerance.** It covers one browser only, and not a repeated request whose answer was lost.
- **Answering the token already issued to the repeated request.** Both tabs would end up with the same token, but the service would have to keep it in clear or encrypted.
- **Sliding expiration**, a new seven-day period on each use. More comfortable, but a copied token renewed often enough would never expire. The absolute limit is what already existed.
- **Converting the stored tokens in V7** (`sha256` in SQL). It would keep the open sessions of local databases, at the cost of a conversion to prove.
- **The `HttpOnly` cookie first.** It is what takes the token away from scripts, and it comes next: it needs CORS with credentials, CSRF protection on the endpoint and changes in both front ends. Rotation holds with or without it.

## Consequences

- A copied token is found out only when both parties have renewed: while the user is working in the inventory app, within about 15 minutes of the copy's first use. An open but idle tab renews nothing, because the app renews only when one of its requests gets a 401, so the copy goes unnoticed until the next request. If the user never comes back, it lives until the family expires, seven days after the sign-in at most. An access token already issued keeps working until it expires: 15 minutes, plus the 60 seconds of clock skew the validation allows.
- A copy used within ten seconds of the rotation is not detected: it gets a branch of its own in the family, and renews it unnoticed. A logout, a password reset or a reuse on any branch still ends it, and so does the family's expiration.
- When the answer of a renewal is lost and the client repeats it more than ten seconds later, the session ends and the user signs in again.
- A client that keeps the first refresh token, and never the one it receives, loses the session on its second renewal.
- `auth.refresh_tokens` grows by one row per renewal, and no code deletes a row yet.
- The service's test suite now needs Docker: `RefreshTokenPostgresTest` proves the race and the migration on PostgreSQL 18.

## References

- `backend/vortex-authorization-service/.../service/AuthService.java`, `entity/RefreshToken.java`
- `backend/vortex-authorization-service/src/main/resources/db/migration/V7__Hash_and_rotate_refresh_tokens.sql`
- `frontend/vortex-application-service/src/stores/auth.ts`, `src/api/config.ts`
- [RFC 9700, section 4.14.2](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2), "Refresh Token Protection: Recommendations"
