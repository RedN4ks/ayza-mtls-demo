package com.example.mtls;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.enterprise.concurrent.ManagedScheduledExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import nl.altindag.ssl.SSLFactory;
import nl.altindag.ssl.util.SSLFactoryUtils;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.X509ExtendedKeyManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Paths;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Application-scoped service that owns:
 *
 * <ul>
 *   <li>A single {@link SSLFactory} built with <em>swappable</em> identity and
 *       trust material. Its {@code SSLContext} is built once and never replaced.</li>
 *   <li>A single {@link HttpClient} built around that {@code SSLContext}.
 *       Reused across the lifetime of the webapp so we keep the connection pool
 *       warm.</li>
 *   <li>A periodic reload task scheduled on the container-managed scheduler.
 *       Every {@code mtls.reload.interval.minutes} the task re-reads the
 *       identity and truststore from disk and asks Ayza to atomically swap the
 *       managers behind the {@code SSLContext}.</li>
 * </ul>
 *
 * <p>The hot reload feature is the entire point of this demo: when an external
 * agent (cert-manager, Vault Agent, a rotate script) rewrites
 * {@code mtls.identity.path}, this bean picks up the new cert without anything
 * else in the webapp noticing — no client rebuild, no connection pool reset,
 * no downtime.
 */
@ApplicationScoped
public class MtlsHttpClient {

    private static final Logger LOG = LoggerFactory.getLogger(MtlsHttpClient.class);

    @Inject @ConfigProperty(name = "mtls.identity.path")
    String identityPath;

    @Inject @ConfigProperty(name = "mtls.identity.password")
    String identityPassword;

    @Inject @ConfigProperty(name = "mtls.truststore.path")
    String truststorePath;

    @Inject @ConfigProperty(name = "mtls.truststore.password")
    String truststorePassword;

    @Inject @ConfigProperty(name = "mtls.reload.interval.minutes", defaultValue = "60")
    long reloadIntervalMinutes;

    @Inject @ConfigProperty(name = "mtls.debug", defaultValue = "false")
    boolean debugLogging;

    /** Container-managed scheduler. TomEE injects one configured for the webapp. */
    @Resource
    ManagedScheduledExecutorService scheduler;

    private SSLFactory sslFactory;
    private HttpClient httpClient;
    private ScheduledFuture<?> reloadTask;

    @PostConstruct
    void init() {
        LOG.info("Initializing mTLS HTTP client (reload every {} min, debug={})",
                reloadIntervalMinutes, debugLogging);

        this.sslFactory = buildSwappableSslFactory();

        // Built ONCE. Ayza ensures the SSLContext reference stays stable across
        // rotations; the inner KeyManager/TrustManager are swapped in place.
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .sslContext(sslFactory.getSslContext())
                .sslParameters(sslFactory.getSslParameters())
                .build();

        this.reloadTask = scheduler.scheduleAtFixedRate(
                this::safeReload,
                reloadIntervalMinutes, reloadIntervalMinutes, TimeUnit.MINUTES);

        LOG.info("Initial identity: {}", currentIdentitySummary());
    }

    private SSLFactory buildSwappableSslFactory() {
        SSLFactory.Builder builder = SSLFactory.builder()
                .withIdentityMaterial(Paths.get(identityPath), identityPassword.toCharArray())
                .withTrustMaterial(Paths.get(truststorePath), truststorePassword.toCharArray())
                .withSwappableIdentityMaterial()
                .withSwappableTrustMaterial();

        if (debugLogging) {
            // Ayza will log which alias / cert chain it selects on each handshake.
            builder.withLoggingIdentityMaterial();
        }
        return builder.build();
    }

    /**
     * Re-reads identity + trust material from disk and asks Ayza to atomically
     * swap them into the existing {@code SSLFactory}. If anything fails (file
     * missing, corrupt P12, wrong password), the existing material stays in
     * place — the service keeps serving with whatever cert was last good.
     */
    private void safeReload() {
        try {
            SSLFactory refreshed = SSLFactory.builder()
                    .withIdentityMaterial(Paths.get(identityPath), identityPassword.toCharArray())
                    .withTrustMaterial(Paths.get(truststorePath), truststorePassword.toCharArray())
                    .build();
            SSLFactoryUtils.reload(sslFactory, refreshed);
            LOG.info("mTLS material reloaded; current identity: {}", currentIdentitySummary());
        } catch (Exception e) {
            LOG.error("Failed to reload mTLS material; keeping current one", e);
        }
    }

    /**
     * Hook exposed via the admin endpoint so the manual test manifest can force
     * an immediate reload instead of waiting for the scheduler.
     */
    public IdentitySummary reloadNow() {
        safeReload();
        return currentIdentitySummary();
    }

    /**
     * Returns a snapshot of whatever certificate the underlying {@code KeyManager}
     * would present right now. This is the in-JVM source of truth — independent
     * of what's currently on disk. Useful to verify whether a reload has actually
     * propagated.
     */
    public IdentitySummary currentIdentitySummary() {
        X509ExtendedKeyManager km = sslFactory.getKeyManager()
                .orElseThrow(() -> new IllegalStateException("No KeyManager present"));

        String alias = null;
        for (String keyType : new String[]{"RSA", "EC", "DSA"}) {
            String[] candidates = km.getClientAliases(keyType, null);
            if (candidates != null && candidates.length > 0) {
                alias = candidates[0];
                break;
            }
        }
        if (alias == null) {
            return new IdentitySummary("<no client alias>", "<none>", null);
        }

        X509Certificate[] chain = km.getCertificateChain(alias);
        if (chain == null || chain.length == 0) {
            return new IdentitySummary(alias, "<no chain>", null);
        }
        X509Certificate leaf = chain[0];
        return new IdentitySummary(
                leaf.getSubjectX500Principal().getName(),
                leaf.getSerialNumber().toString(16),
                leaf.getNotAfter().toInstant().toString());
    }

    @PreDestroy
    void shutdown() {
        if (reloadTask != null) {
            reloadTask.cancel(true);
        }
        // The JDK HttpClient has no close() and uses daemon threads.
    }

    /** Exposes the live SSLFactory so other HTTP client beans can share the same hot-swappable SSLContext. */
    public SSLFactory getSslFactory() {
        return sslFactory;
    }

    /** Public API used by JAX-RS resources. */
    public HttpResponse<String> get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
