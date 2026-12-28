# Exposed keys

A private key that reached this public repository is burned for good: whoever has a copy can sign with it. Each one is recorded here so that nobody signs real tokens with it.

## RSA pair of the authorization service (July 2025)

| | |
|---|---|
| What | An RSA 2048 pair made to sign the JWTs, `privatekey.pem` and `publickey.pem`, in `backend/vortex-authorization-service/src/main/resources/META-INF/resources/` |
| Exposed | 2025-07-07, commit `052e788` |
| Removed | 2025-07-10, commit `023b71c`. It deleted the files, not the history: the tags `v0.1.0` and `v0.1.1` still contain the first commit |
| Public key, SHA-256 | `fc40826a697a7b5cb79afb6531da127d5aea60858932a621c166b0d6ddbed364` (SubjectPublicKeyInfo, DER) |
| Status | Burned. When checked on 2026-12-28, the pair in use was another one |

### Why the history stays as it is

- Rewriting it would give every later commit a new hash and drop its signature.
- The releases `v0.1.0` and `v0.1.1` are immutable, and their tags contain the commit.
- Pull requests, clones and caches keep the old commits, so a rewrite would not bring the copies back.

What protects the system is never using the pair again.

### Checking a key

Only the public half is needed:

```bash
openssl pkey -pubin -in publicKey.pem -outform DER | sha256sum
```

The hash covers the key in DER, not the bytes of the file: hashing the file itself, or the same key in PKCS#1 or inside a certificate, gives another value. The value in the table comes from the history:

```bash
git show 052e788:backend/vortex-authorization-service/src/main/resources/META-INF/resources/publickey.pem \
  | openssl pkey -pubin -outform DER | sha256sum
```

### What refuses it

| Where | What happens |
|---|---|
| Authorization service, `ExposedSigningKeyValidator` | Refuses to start, in every profile, when the key that verifies the tokens or the public half of the key that signs them is the exposed one. A PEM key from the classpath, a file or the configuration, which is what this project uses, is always compared. A key read from an HTTP address or a keystore is not, and a JWK may not be (a set of several keys, or a private one written in the configuration) |
| Application service (`AuthTokenVerifier`) and alerting service (`VerificadorTokenLocal`) | Treat it as an unreadable key: an error in the log and no local token validation, so while the authorization service is down every token is refused |
| `start-vortex.sh` | Stops before the builds when the pair is in `src/main/resources/jwt/`, or when it would be moved there from the old `META-INF/resources/`. Nothing is moved or overwritten. Without `openssl` it cannot compare: it warns and goes on with a pair already in `src/main/resources/jwt/`, which the services still refuse, and it does not move one from the old folder |

Images and checkouts from before these checks, `v0.1.1` included, still accept the pair. To replace a pair, follow "Troca do par" in the [authorization service's README](../../backend/vortex-authorization-service/README.md#chaves-rsa-do-jwt) (in Portuguese).

## Test pair of the authorization service

`backend/vortex-authorization-service/src/test/resources/jwt-test/` holds another RSA 2048 pair, versioned on purpose since 2026-11-07 (commit `eec5b58`, also in the tags `v0.1.0` and `v0.1.1`). Only the test suite uses it. Its private key is just as public, so it must never sign tokens in a running environment, and **none of the checks above refuses it**.

Public key, SHA-256: `bc1067eaebe4377f5f92ff7a66472c8b891c29fd8f30d968f2ccbe99bd7fec06` (SubjectPublicKeyInfo, DER).
