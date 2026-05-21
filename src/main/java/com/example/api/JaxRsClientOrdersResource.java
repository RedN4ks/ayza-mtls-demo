package com.example.api;

import com.example.mtls.MtlsHttpClient;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * CDI service bean that demonstrates mTLS calls via the Jakarta REST (JAX-RS) {@link Client} API.
 * Exposed as {@code GET /api/orders/jaxrs} via {@link OrdersResource}.
 *
 * <p>The {@link Client} is built once at startup with Ayza's {@code SSLContext}.
 * Because that context wraps {@code HotSwappableX509ExtendedKeyManager}, every
 * new TLS handshake automatically uses the currently loaded identity — the
 * client instance never needs to be rebuilt after a cert rotation.
 */
@ApplicationScoped
public class JaxRsClientOrdersResource {

    private static final Logger LOG = LoggerFactory.getLogger(JaxRsClientOrdersResource.class);

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "upstream.url")
    String upstreamUrl;

    private Client jaxRsClient;

    @PostConstruct
    void init() {
        jaxRsClient = ClientBuilder.newBuilder()
                .sslContext(mtlsHttpClient.getSslFactory().getSslContext())
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    @PreDestroy
    void destroy() {
        if (jaxRsClient != null) {
            jaxRsClient.close();
        }
    }

    public Response listOrders() {
        try {
            try (Response upstream = jaxRsClient
                    .target(upstreamUrl + "/v1/orders")
                    .request(MediaType.APPLICATION_JSON)
                    .get()) {
                String body = upstream.readEntity(String.class);
                return Response.status(upstream.getStatus())
                        .entity(body)
                        .type(MediaType.APPLICATION_JSON)
                        .build();
            }
        } catch (Exception e) {
            LOG.error("Upstream JAX-RS client call failed: {}", e.toString());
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
