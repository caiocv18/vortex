# Vortex Authentication Service

Authentication and authorization for the Vortex inventory management system.

## Architecture

The authentication service consists of two main components:

### Backend (Quarkus) - Port 8081
- **Location**: `backend/vortex-authorization-service/`
- **Technology**: Quarkus 3.40 (Java 27)
- **Database**: PostgreSQL 18 with `auth` schema
- **Authentication**: JWT (JSON Web Tokens) with refresh tokens
- **API Documentation**: Available at `http://localhost:8081/q/swagger-ui`

### Frontend (React) - Port 3001
- **Location**: `frontend/vortex-authorization-service/`
- **Technology**: React 19 with TypeScript, Vite, TailwindCSS
- **Pages**: Login, Registration, Password Recovery
- **State Management**: React Context API

## Features

### Authentication Features
- ✅ User registration. The account is marked as verified at sign-up: there is no verification e-mail yet
- ✅ Login with email/username and password
- ✅ JWT access tokens (15 minutes) and refresh tokens (7 days), rotated on every use
- ✅ Password recovery through an e-mailed link, valid for 1 hour. In the `dev` and `leve` profiles the mailer is a mock, and the e-mail only goes to the service log; `prod` needs `QUARKUS_MAILER_HOST` and `AUTH_FRONTEND_URL`, the base of the link (`http://localhost:3001` by default)
- ✅ Rate limiting of failed logins (5 per 15 minutes)
- ✅ Password policy enforcement

### Security Features
- ✅ BCrypt password hashing
- ✅ Refresh token revocation on logout, on password reset and on the reuse of a rotated token
- ✅ Audit log of successful logins, sign-ups, logouts, password resets and reused refresh tokens
- ✅ IP-based rate limiting
- ✅ CORS configuration
- ✅ Security headers on the sign-in app, when its nginx container or CloudFront serves it. The API and the launcher's static server send none

### User Management
- ✅ Role-based access control (ADMIN, USER, MANAGER, VIEWER)
- No endpoint manages profiles, activation or sessions. Login, refresh and token validation refuse an account with `is_active = false`, but that flag and the roles change only in the database

## Database Schema

The service uses a dedicated `auth` schema in PostgreSQL with the following tables:

- `auth.users` - User accounts
- `auth.credentials` - Password hashes
- `auth.roles` - User roles
- `auth.user_roles` - User-role associations
- `auth.refresh_tokens` - The SHA-256 of each refresh token, never the token, with its family (the session) and the date it was rotated. Rotated, revoked and expired rows stay: no code deletes one
- `auth.password_reset_tokens` - Password reset tokens
- `auth.audit_logs` - Authentication events
- `auth.login_attempts` - Login attempts, successful and failed (`success`); the rate limit counts only the failed ones

## API Endpoints

### Authentication Endpoints
- `POST /api/auth/login` - User login
- `POST /api/auth/register` - User registration
- `POST /api/auth/logout` - User logout
- `POST /api/auth/refresh` - Exchange the refresh token for a new access token and a new refresh token
- `POST /api/auth/forgot-password` - Request password reset
- `POST /api/auth/reset-password` - Reset password with token
- `POST /api/auth/validate-token` - Validate an access token and return the user and the roles. The application and alerting services call it on every request

### Health & Monitoring
- `GET /q/health` - Service health check
- `GET /q/swagger-ui` - API documentation

## Test Users

No profile seeds users. The service's tests load `src/test/resources/import.sql`, only in the `%test` profile, and it inserts just the `USER` and `ADMIN` roles; each test creates the users it needs. Every other profile uses `quarkus.hibernate-orm.schema-management.strategy=none`, so Hibernate runs no load script outside tests. A local run has no seed users: sign up, then change your role as described in [Trying other roles locally](../security/roles.md#trying-other-roles-locally).

## Getting Started

### Development Setup

1. **Start the services** with the launcher, which also serves the sign-in app and the main application:
```bash
# From project root
./start-vortex.sh -e dev -c full -m kafka
```

2. **Or start only this service by hand**, each block from the project root, in its own terminal. The first time, create the RSA key pair: run the key block of [the service's README](../../backend/vortex-authorization-service/README.md#chaves-rsa-do-jwt) from inside `backend/vortex-authorization-service`:
```bash
docker compose -f infra/docker/docker-compose.auth.yml up -d auth-db
cd backend/vortex-authorization-service
./mvnw quarkus:dev
```
```bash
cd frontend/vortex-authorization-service
npm ci
npm run dev
```

3. **Access the services:**
- Auth Frontend: http://localhost:3001
- Auth Backend API: http://localhost:8081
- API Documentation: http://localhost:8081/q/swagger-ui
- Main Application: http://localhost:5173 (only with the launcher)

### Docker Setup

```bash
# The image copies target/quarkus-app, so build the service first, with its RSA key pair in place
(cd backend/vortex-authorization-service && ./mvnw -B package -DskipTests)
# Mounted by the container: without it, Docker creates the folder as root and the launcher cannot write its logs
mkdir -p logs
# External to this compose file; the launcher creates it too
docker network inspect vortex-simple > /dev/null 2>&1 || docker network create vortex-simple
docker compose -f infra/docker/docker-compose.auth.yml up -d --build

# Or the whole system. The launcher runs the auth backend on the host, and only its PostgreSQL in Docker (prd
# needs a strong JWT_SECRET, and strong SYS/SYSTEM and vortex_user passwords exported before the Oracle volume
# is first started)
export JWT_SECRET="$(openssl rand -base64 48)"
export ORACLE_PASSWORD="$(openssl rand -hex 24)"
export ORACLE_APP_USER_PASSWORD="$(openssl rand -hex 24)"
./start-vortex.sh -e prd -m kafka
```

PostgreSQL 18 keeps its data in the `vortex-auth-db-data-pg18` volume. The old `docker_auth-db-data` volume holds a PostgreSQL 17 cluster the 18 image refuses to start on; it is never deleted, and `bash scripts/migrar-auth-db-pg18.sh` copies its users over (stop the Vortex first). The RSA key pair the service signs tokens with (`src/main/resources/jwt/`, gitignored) is generated by `start-vortex.sh` when missing, never overwriting an existing key.

## Integration with Main Application

The main Vue.js application (port 5173) integrates with the auth service through:

1. **Router Guards**: Require stored tokens before opening a protected route. An expired one is caught by the first API call, whose `401` triggers the refresh or the login page
2. **Auth Store**: Manages authentication state and token refresh. Only a `401` from the refresh ends the session: on a `5xx`, a lost connection or a timeout the tokens stay, and the next call tries again
3. **Auto-redirect**: Unauthenticated users are redirected to login (port 3001)
4. **Token Management**: Automatic token refresh. Both tokens stay in the main application's `localStorage`, an [accepted risk](../security/alert-triage.md#accepted-risks). The sign-in app stores none: it only passes them on, in memory

### Authentication Flow

1. User accesses main application (http://localhost:5173)
2. Router guard looks for stored tokens
3. If there are none, redirects to auth service (http://localhost:3001)
4. User logs in via React auth frontend
5. Auth service redirects back to main app with the tokens in the URL fragment (`#authData=`), the only form the main app accepts. It removes the older ones (`?authData=` and `#access_token=`) from the URL without using their tokens
6. Main app exchanges the refresh token at `POST /api/auth/refresh`, stores that answer and continues normal operation

## Configuration

### Environment Variables

#### Backend Configuration
```properties
# Database: the defaults of the dev and leve profiles. In prod the password has no default, and a weak one stops the boot
POSTGRES_DB_URL=jdbc:postgresql://localhost:5432/vortex_auth
POSTGRES_DB_USERNAME=vortex_auth
POSTGRES_DB_PASSWORD=vortex_auth_password

# JWT: tokens are signed in RS256, and this service does not use JWT_SECRET. The key pair comes from
# src/main/resources/jwt/, or from these two
SMALLRYE_JWT_SIGN_KEY_LOCATION=file:/path/to/privateKey.pem
MP_JWT_VERIFY_PUBLICKEY_LOCATION=file:/path/to/publicKey.pem
JWT_ACCESS_TOKEN_EXPIRATION=15m
JWT_REFRESH_TOKEN_EXPIRATION=7d
JWT_REFRESH_TOKEN_REUSE_TOLERANCE=10s

# Rate Limiting
AUTH_RATE_LIMIT_LOGIN_ATTEMPTS=5
AUTH_RATE_LIMIT_WINDOW_MINUTES=15
```

#### Frontend Configuration
```env
VITE_API_URL=http://localhost:8081
```

## Security Considerations

### Password Policy
- Minimum 8 characters
- At least one uppercase letter
- At least one lowercase letter
- At least one number
- At least one special character

### Token Security
- Access tokens expire in 15 minutes
- Refresh tokens expire 7 days after the sign-in, and renewing the session does not extend that
- Every refresh rotates the token ([ADR 0022](../adr/0022-refresh-token-rotation-and-reuse-detection.md)). A token already rotated still works for 10 seconds, for two tabs that renew together; after that, using it revokes the whole session, because someone holds a copy
- The database stores only the SHA-256 of the refresh token
- The refresh endpoint checks the token's signature, issuer, expiration and type before it looks for the token in the database. With a new key pair, therefore, no open session can be renewed: the old refresh tokens get the same `401` as an unknown one
- Logout revokes every refresh token of the session; an access token already issued keeps working until it expires
- Access tokens carry the user's roles, and no permissions; refresh tokens carry no roles

### Rate Limiting
- Maximum 5 failed logins per 15-minute window; successful ones do not count
- There is no separate lockout: login and the request for a reset link stay refused until fewer than five failures are left in the window. A link already sent still works
- IP-based and email-based tracking

## Monitoring & Logging

### Health Checks
- Backend health: `GET /q/health`
- Database connectivity check

### Audit Logging
Successful logins, sign-ups, logouts, password resets and reused refresh tokens (`REFRESH_TOKEN_REUSED`) are rows of `auth.audit_logs`, with:
- User ID
- Action performed
- IP address and user agent
- Timestamp and additional context

Failed logins are the rows of `auth.login_attempts` with `success = false`.

### Metrics
There is no business metric. With `VORTEX_OTEL_ENABLED=true`, the service exports its JVM and HTTP server metrics over OTLP ([Observability](../observability/README.md)).

## Development

### Adding New Features

1. **Backend Changes**: Add to `backend/vortex-authorization-service/`
2. **Frontend Changes**: Add to `frontend/vortex-authorization-service/`
3. **Database Changes**: Create migration in `src/main/resources/db/migration/`
4. **API Changes**: Update OpenAPI documentation

### Testing

```bash
# Backend tests
(cd backend/vortex-authorization-service && ./mvnw test)

# Frontend tests
(cd frontend/vortex-authorization-service && npm ci && npm test)
```

## Troubleshooting

### Common Issues

1. **Token Expired**: Clear localStorage and login again
2. **CORS Errors**: Check backend CORS configuration
3. **Database Connection**: Verify PostgreSQL is running on port 5432
4. **Port Conflicts**: Use `./scripts/check-ports.sh` to verify port availability

### Logs Location
- Launcher, in every mode and environment: `logs/auth-backend.log`
- Docker: `docker logs vortex-auth-service`

## Contributing

1. Follow existing code structure and patterns
2. Add tests for new features
3. Update documentation
4. Ensure security best practices
5. Test integration with main application
