# Ayza mTLS Demo

A small Jakarta EE 10 / TomEE 10 webapp showing how to hot-reload mTLS material
with the [Ayza](https://github.com/Hakky54/ayza) library — no client rebuild,
no connection-pool reset, no downtime.

The webapp exposes four business endpoints, each using a different HTTP client,
all sharing the same Ayza-managed `SSLContext`:

| Endpoint                    | HTTP client                          |
|-----------------------------|--------------------------------------|
| `GET /demo/api/orders`      | `java.net.http.HttpClient` (JDK 11+) |
| `GET /demo/api/orders/legacy`  | `HttpURLConnection` (legacy Java)  |
| `GET /demo/api/orders/jaxrs`   | Jakarta REST `Client` (JAX-RS)     |
| `GET /demo/api/orders/mp-rest` | MicroProfile REST Client           |

Every endpoint calls the same mTLS-protected upstream (a WireMock instance
running locally for the demo). A background scheduler periodically re-reads the
client identity P12 from disk and atomically swaps it into the live SSL context.
All four HTTP clients benefit from the hot-reload without any rebuild.

## What's in here

```
ayza-mtls-demo/
├── pom.xml
├── README.md                          ← this file
├── .gitignore
├── scripts/
│   ├── bootstrap-pki.sh               ← one-shot: CA + server + truststores
│   └── rotate-client-cert.sh          ← rewrite client-identity.p12 with new cert
├── tools/
│   └── CertInspector.java             ← single-file Java; inspect P12 contents
├── docs/
│   └── MANUAL_ROTATION_TEST.md        ← the manual test manifest (the deliverable)
├── src/main/java/com/example/
│   ├── JaxRsApplication.java          ← @ApplicationPath("/api")
│   ├── mtls/
│   │   ├── MtlsHttpClient.java        ← @ApplicationScoped — owns SSLFactory + JDK HttpClient
│   │   └── IdentitySummary.java       ← record returned by /admin endpoints
│   └── api/
│       ├── OrdersResource.java        ← GET /orders          (JDK HttpClient)
│       ├── LegacyOrdersResource.java  ← GET /orders/legacy   (HttpURLConnection)
│       ├── JaxRsClientOrdersResource.java ← GET /orders/jaxrs    (JAX-RS Client)
│       ├── MpRestOrdersResource.java  ← GET /orders/mp-rest  (MicroProfile REST Client)
│       ├── UpstreamOrdersClient.java  ← @RegisterRestClient interface (MP REST)
│       └── AdminResource.java         ← POST /admin/reload-ssl, GET /admin/identity
├── src/main/resources/META-INF/microprofile-config.properties
├── src/main/webapp/WEB-INF/beans.xml
└── src/test/
    ├── java/com/example/
    │   ├── it/OrdersEndpointIT.java         ← the single Arquillian IT
    │   └── testtools/MockUpstreamServer.java ← standalone WireMock for manual test
    └── resources/
        ├── arquillian.xml
        └── logback-test.xml
```

## Prerequisites

- **JDK 25** (IBM Semeru Open JDK 25 recommended; `maven.compiler.source/target=25`)
- **Maven 3.9+**
- **openssl 1.1.1+** and **keytool** (ships with the JDK)
- **bash** (Windows users: WSL or Git Bash)
- **jq** (optional, but the manual test manifest assumes it for pretty-printing)

The first `mvn` invocation downloads ~150 MB of dependencies (TomEE
distribution, Arquillian, WireMock, etc.). After that everything is local.

## Quick start — automated test

```bash
# 1. Bootstrap the PKI (CA, server identity, truststores; 10-year TTL)
./scripts/bootstrap-pki.sh

# 2. Generate an initial client identity (60-min TTL is fine for the IT)
./scripts/rotate-client-cert.sh 60

# 3. Run the Arquillian integration test
mvn verify
```

What `mvn verify` does:
- Compiles the WAR.
- Failsafe starts. `OrdersEndpointIT`:
  - In `@BeforeAll`, boots WireMock on `https://localhost:18443` with mTLS
    required (server cert + truststore from `target/pki/`).
  - In `@Deployment`, builds a WAR with the 5 production classes and a
    synthesized `microprofile-config.properties` pointing at the on-disk PKI.
  - Arquillian unzips TomEE Plume into `target/`, starts it on a random
    port, and deploys the WAR.
  - `@RunAsClient` issues `GET /api/orders` and asserts 200 with the
    upstream payload.

Pass criterion: a single green `OrdersEndpointIT` and no warnings/errors
about Ayza's SSL setup in the Surefire/Failsafe output.

## Manual rotation test

This is what you actually want to read end-to-end:

    → docs/MANUAL_ROTATION_TEST.md

The short version: three terminals (WireMock, TomEE, commands), seven test
scenarios covering happy path, sustained-load rotation, last-second
rotation, expired cert, corrupt P12, and session-cache invalidation.

## Manual run without the test

If you just want to poke at it interactively:

```bash
# T1
./scripts/bootstrap-pki.sh && ./scripts/rotate-client-cert.sh 60
mvn exec:java@mock-upstream             # WireMock on :18443

# T2 (new terminal)
mvn tomee:run                            # webapp on :8080/demo

# T3 (new terminal)
curl http://localhost:8080/demo/api/orders            # JDK HttpClient
curl http://localhost:8080/demo/api/orders/legacy     # HttpURLConnection
curl http://localhost:8080/demo/api/orders/jaxrs      # JAX-RS Client
curl http://localhost:8080/demo/api/orders/mp-rest    # MicroProfile REST Client
curl http://localhost:8080/demo/api/admin/identity | jq .
./scripts/rotate-client-cert.sh 5
curl -X POST http://localhost:8080/demo/api/admin/reload-ssl | jq .
curl http://localhost:8080/demo/api/orders
```

## How the rotation works

The bean uses Ayza's *swappable* identity and trust material:

```java
SSLFactory.builder()
    .withIdentityMaterial(identityPath, password)
    .withTrustMaterial(truststorePath, password)
    .withSwappableIdentityMaterial()
    .withSwappableTrustMaterial()
    .build();
```

The resulting `SSLContext` wraps `HotSwappableX509ExtendedKeyManager` and
`HotSwappableX509ExtendedTrustManager`. The `HttpClient` is built once with
that context and never rebuilt.

The reload tick:

```java
SSLFactory refreshed = SSLFactory.builder()
    .withIdentityMaterial(identityPath, password)
    .withTrustMaterial(truststorePath, password)
    .build();
SSLFactoryUtils.reload(baseSslFactory, refreshed);
```

`SSLFactoryUtils.reload(...)` atomically rewires the inner managers and
invalidates the SSL session cache. The `HttpClient` keeps serving on the
same context — connection pool intact, no rebuild — but the next handshake
uses the new identity.

## Configuration

All paths/passwords are supplied via MicroProfile Config — JVM properties
or environment variables. Defaults in
`src/main/resources/META-INF/microprofile-config.properties`:

| Property                          | Default | Purpose                                   |
|-----------------------------------|---------|-------------------------------------------|
| `mtls.identity.path`              | *(must set)* | Absolute path to client P12              |
| `mtls.identity.password`          | *(must set)* | Password for client P12                  |
| `mtls.truststore.path`            | *(must set)* | Absolute path to truststore P12          |
| `mtls.truststore.password`        | *(must set)* | Password for truststore                  |
| `upstream.url`                    | *(must set)* | Base URL of the upstream mTLS server     |
| `mtls.reload.interval.minutes`    | 60      | Scheduler period                          |
| `mtls.admin.enabled`              | false   | Exposes `/api/admin/*` endpoints          |
| `mtls.debug`                      | false   | Ayza's `withLoggingIdentityMaterial()`    |

`mvn tomee:run` sets all of these on its forked JVM. The Arquillian
`@Deployment` writes them into the WAR's config file.

## Troubleshooting

- **`mvn verify` fails with "Test PKI not ready"** — run
  `./scripts/bootstrap-pki.sh` then `./scripts/rotate-client-cert.sh 60`.
- **`rotate-client-cert.sh` fails with "no test CA"** — bootstrap hasn't
  been run yet.
- **TomEE port already in use** during `mvn tomee:run` — change the port
  with `mvn tomee:run -Dtomee-plugin.http=8081`.
- **WireMock port 18443 in use** — kill the process or change `https.port`
  in `MockUpstreamServer` (and `upstream.url`).
- **CertificateExpiredException right after a rotation** — your rotation
  TTL was too short. Use at least a couple of minutes.
- **`Failed to reload mTLS material`** with no obvious cause — check the
  file mtime on `target/pki/client-identity.p12`; the rotate script writes
  it atomically (`mv` from a tmp file), so this shouldn't race, but if you
  edit it by hand make sure you do likewise.
