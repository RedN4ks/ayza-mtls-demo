# Manual mTLS Rotation Test

This is the manual procedure to verify that Ayza's hot-reload feature does
what it promises: that you can rotate the client certificate on disk
arbitrarily often while traffic is flowing, and the webapp keeps serving
without SSL handshake failures or downtime.

The Arquillian integration test (`mvn verify`) only proves the wiring is
correct on a single happy-path call. **The procedure below is the real
proof.**

---

## How the test PKI is shaped

Realistic mTLS rotation uses a stable CA with rotating leaf certs:

| Thing                           | TTL      | Rotated? |
|---------------------------------|----------|----------|
| Test CA (`ca.key`, `ca.crt`)    | 10 years | No       |
| Server identity (`server-*.p12`) | 10 years | No       |
| Webapp truststore               | 10 years | No       |
| **Client identity (P12)**       | minutes  | **Yes**  |

Because every rotated client cert is signed by the same CA WireMock already
trusts, the server side never has to learn about new material. That's how
real mTLS rotation (cert-manager, Vault Agent, SPIRE, Istio) works — the
CA is the trust contract, the leaf is ephemeral.

---

## Setup (one-time)

```bash
# 1. Build everything
mvn package -DskipTests

# 2. Generate the long-lived PKI (CA + server + truststores)
./scripts/bootstrap-pki.sh

# 3. Generate an initial client identity (60-minute TTL — long enough for setup)
./scripts/rotate-client-cert.sh 60
```

Open **three terminals** for the actual test run:

| Terminal | What runs there                                 |
|----------|--------------------------------------------------|
| T1       | `mvn exec:java@mock-upstream`  (WireMock on :18443) |
| T2       | `mvn tomee:run`  (webapp on :8080/demo, reload polls every 1 min) |
| T3       | The test commands below (curl, rotate scripts) |

The `tomee-maven-plugin` config in `pom.xml` already sets all the system
properties — identity/truststore paths, upstream URL, `mtls.admin.enabled=true`,
`mtls.reload.interval.minutes=1`, `mtls.debug=true`.

---

## Verification toolkit

Throughout the manifest, you'll lean on three things:

- **`./tools/CertInspector.java target/pki/client-identity.p12`**
  Says what's currently on disk.
  Run with `java --source 25 tools/CertInspector.java <path>`.

- **`curl http://localhost:8080/demo/api/admin/identity`**
  Says what's currently *in the JVM's KeyManager* (i.e. what the webapp would
  actually present on its next outbound handshake). This is the in-memory
  source of truth, independent of disk.

- **`curl http://localhost:8080/demo/api/orders`**
  Exercises the full chain. A 200 means the JVM's current cert successfully
  passed WireMock's mTLS check.

Cross-check the serial number across all three to know that disk, JVM, and
wire are all in agreement.

---

## Test 1 — Baseline (cold mTLS handshake)

```bash
# T3
./scripts/rotate-client-cert.sh 60               # fresh cert, 60-min TTL
java --source 25 tools/CertInspector.java target/pki/client-identity.p12
curl -s http://localhost:8080/demo/api/admin/identity | jq .
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
```

**Pass:**
- `CertInspector` and `/api/admin/identity` report the same serial.
- `/api/orders` returns `200`.
- T1 (WireMock): one new HTTPS request logged.
- T2 (TomEE): no `ERROR`, no `SSLHandshakeException`.

---

## Test 2 — Rotation while idle (the easy case)

```bash
# T3
OLD_SERIAL=$(curl -s http://localhost:8080/demo/api/admin/identity | jq -r .serial)
./scripts/rotate-client-cert.sh 5                # new cert, 5-min TTL
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl | jq .
NEW_SERIAL=$(curl -s http://localhost:8080/demo/api/admin/identity | jq -r .serial)
echo "old=$OLD_SERIAL  new=$NEW_SERIAL"
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
```

**Pass:**
- `$NEW_SERIAL` differs from `$OLD_SERIAL`.
- The serial returned by `POST /admin/reload-ssl` matches `CertInspector`'s view of disk.
- `/api/orders` returns `200`.
- T2: one log line `mTLS material reloaded; current identity: IdentitySummary[serial=<NEW_SERIAL>...]`.

---

## Test 3 — Rotation under sustained load (the real test)

This is the one that proves the connection pool survives.

In **T3** start a request loop:
```bash
while true; do
  curl -s -o /dev/null -w "%{http_code} %{time_total}s\n" \
       http://localhost:8080/demo/api/orders
  sleep 0.1
done
```

Open a **fourth terminal** (T4). For two minutes, every ~10 seconds:
```bash
./scripts/rotate-client-cert.sh 2 \
  && curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl >/dev/null \
  && echo "rotated at $(date +%T)"
```

**Pass criteria:**
- Every line of T3's loop is `200`. Zero `000`, zero `5xx`.
- T3's `%{time_total}` values stay roughly steady (a few ms each). You may
  see brief micro-bumps at rotation moments where new sockets perform a
  fresh handshake — that's expected. No 100x latency spikes.
- T2: no `SSLHandshakeException`, no `CertificateExpiredException`.
- T2: a `mTLS material reloaded` log line for every rotation.

**Fail signature to watch for:** sporadic `502`s from the webapp paired with
`javax.net.ssl.SSLHandshakeException` in T2 would mean the reload is not
atomic. With Ayza's `SSLFactoryUtils.reload(...)` this should never happen.

---

## Test 4 — Last-second rotation

```bash
# T3
./scripts/rotate-client-cert.sh 1                # 60-second TTL
sleep 50                                         # leave ~10s on the clock
java --source 25 tools/CertInspector.java target/pki/client-identity.p12
# (expect "Remaining: 0d 00h 00m 10s" give or take)

./scripts/rotate-client-cert.sh 5                # fresh 5-min cert
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
```

**Pass:** `200`. The reload completed within the ~10s remaining on the old
cert, so there's no moment where neither cert is usable.

---

## Test 5 — Expired-without-rotation (negative case)

```bash
# T3
./scripts/rotate-client-cert.sh 1                # 60-second TTL
sleep 75                                         # past expiry
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
# expect 502
```

The 502 is the JAX-RS resource catching the `SSLHandshakeException` from the
upstream. T2 will log `Upstream call failed: ...CertificateExpiredException`
or a TLS alert from WireMock.

```bash
./scripts/rotate-client-cert.sh 5
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
# expect 200
```

**Pass:** graceful failure during the expiry window, full recovery after
rotation. **No webapp restart required.** This is the entire reason the
feature exists.

---

## Test 6 — Bad rotation (corrupt P12 on disk)

```bash
# T3 — note the current good serial
GOOD=$(curl -s http://localhost:8080/demo/api/admin/identity | jq -r .serial)

# corrupt the file
echo "not a keystore" > target/pki/client-identity.p12

# force a reload — must not crash
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl
curl -s http://localhost:8080/demo/api/admin/identity | jq .

# verify traffic still works on the previous cert
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
```

**Pass:**
- `/api/admin/identity` still reports `serial=$GOOD` — the JVM stayed on the
  last known good cert.
- `/api/orders` still returns `200`.
- T2 logged exactly one `ERROR — Failed to reload mTLS material; keeping
  current one`.

Then recover:
```bash
./scripts/rotate-client-cert.sh 5
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8080/demo/api/orders
```

**Pass:** `200`, new serial reported. A garbage file on disk never took the
service down.

---

## Test 7 — No accidental session resumption with old cert

After a reload, the *very next* request should perform a fresh TLS handshake
— not reuse a cached session pinned to the previous cert.

```bash
# T3 — make sure debug logging is on (it is by default for `mvn tomee:run`)
./scripts/rotate-client-cert.sh 5
curl -s -X POST http://localhost:8080/demo/api/admin/reload-ssl
curl -s -o /dev/null http://localhost:8080/demo/api/orders
```

In **T2**, immediately after the curl, you should see Ayza's logging
identity-material output for a **handshake** (with the new cert's subject
and serial). If you saw nothing on the wire — i.e. a session was reused
under the old cert — that would be a violation of `SSLFactoryUtils.reload`'s
contract.

**Pass:** every rotation invalidates the session cache, every post-rotation
request handshakes anew.

---

## Checklist (one-pager)

| # | Scenario                                | Pass criterion                                          |
|---|------------------------------------------|---------------------------------------------------------|
| 1 | First call after startup                 | 200; serial matches disk + JVM                          |
| 2 | Rotate + reload while idle               | 200; new serial in `admin/identity`                     |
| 3 | Rotate repeatedly under sustained load   | 100% 200s, no SSL exceptions, steady latency            |
| 4 | Rotate seconds before old cert expires   | 200 on the next call                                    |
| 5 | Let cert expire, then rotate             | 502 while expired, full recovery (200) after rotation   |
| 6 | Write garbage P12 to disk, force reload  | Webapp stays on last-good; serves 200; logs ERROR       |
| 7 | After reload, no session resumption      | Next call handshakes; logs show new cert in use         |
