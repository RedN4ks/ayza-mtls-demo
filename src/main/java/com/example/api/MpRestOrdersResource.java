package com.example.api;

import com.example.mtls.MtlsHttpClient;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.RestClientBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.concurrent.TimeUnit;

/**
 * CDI service bean that demonstrates mTLS calls via the MicroProfile REST Client API.
 * Exposed as {@code GET /api/orders/mp-rest} via {@link OrdersResource}.
 *
 * <p>The typed proxy ({@link UpstreamOrdersClient}) is built once via
 * {@link RestClientBuilder} at startup using Ayza's {@code SSLContext}.
 * Just like the JDK {@code HttpClient} and JAX-RS {@code Client} variants, the
 * underlying {@code HotSwappableX509ExtendedKeyManager} ensures the next
 * handshake after a cert rotation automatically presents the new identity —
 * no proxy rebuild required.
 */
@ApplicationScoped
public class MpRestOrdersResource {

    private static final Logger LOG = LoggerFactory.getLogger(MpRestOrdersResource.class);

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "upstream.url")
    String upstreamUrl;

    private UpstreamOrdersClient upstreamClient;

    @PostConstruct
    void init() {
        upstreamClient = RestClientBuilder.newBuilder()
                .baseUri(URI.create(upstreamUrl))
                .sslContext(mtlsHttpClient.getSslFactory().getSslContext())
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build(UpstreamOrdersClient.class);
    }

    public Response listOrders() {
        try {
            String body = upstreamClient.getOrders();
            return Response.ok(body)
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        } catch (Exception e) {
            LOG.error("Upstream MicroProfile REST client call failed: {}", e.toString());
            String body = String.format(
                    "{\"error\":\"upstream call failed\",\"message\":\"%s\"}",
                    escape(e.getMessage()));
            return Response.status(502)
                    .entity(body)
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        }
    }

    private static String escape(String v) {
        return v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
