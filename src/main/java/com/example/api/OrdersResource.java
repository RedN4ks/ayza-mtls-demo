package com.example.api;

import com.example.mtls.MtlsHttpClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.http.HttpResponse;

/**
 * Single JAX-RS root resource for all {@code /orders} endpoints. Each sub-path
 * demonstrates a different HTTP client wired to the same Ayza {@code SSLContext},
 * proving that mTLS hot-reload is client-agnostic.
 *
 * <ul>
 *   <li>{@code GET /api/orders}          — JDK {@code HttpClient} (java.net.http)</li>
 *   <li>{@code GET /api/orders/legacy}   — legacy {@code HttpURLConnection}</li>
 *   <li>{@code GET /api/orders/jaxrs}    — Jakarta REST {@code Client}</li>
 *   <li>{@code GET /api/orders/mp-rest}  — MicroProfile REST Client</li>
 * </ul>
 */
@Path("/orders")
@ApplicationScoped
public class OrdersResource {

    private static final Logger LOG = LoggerFactory.getLogger(OrdersResource.class);

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "upstream.url")
    String upstreamUrl;

    @Inject
    LegacyOrdersResource legacyOrdersResource;

    @Inject
    JaxRsClientOrdersResource jaxRsClientOrdersResource;

    @Inject
    MpRestOrdersResource mpRestOrdersResource;

    /** JDK {@code HttpClient} (java.net.http) — the original Ayza demo client. */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response listOrders() {
        try {
            HttpResponse<String> upstream = mtlsHttpClient.get(upstreamUrl + "/v1/orders");
            return Response.status(upstream.statusCode())
                    .entity(upstream.body())
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        } catch (Exception e) {
            LOG.error("Upstream call failed: {}", e.toString());
            String body = String.format(
                    "{\"error\":\"upstream call failed\",\"message\":\"%s\"}",
                    escape(e.getMessage()));
            return Response.status(502)
                    .entity(body)
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        }
    }

    /** Legacy {@code HttpURLConnection} — per-request SSLSocketFactory from Ayza SSLContext. */
    @GET
    @Path("/legacy")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listOrdersLegacy() {
        return legacyOrdersResource.listOrders();
    }

    /** Jakarta REST {@code Client} — built once, hot-reload via shared SSLContext. */
    @GET
    @Path("/jaxrs")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listOrdersJaxRs() {
        return jaxRsClientOrdersResource.listOrders();
    }

    /** MicroProfile REST Client — proxy built once, hot-reload via shared SSLContext. */
    @GET
    @Path("/mp-rest")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listOrdersMpRest() {
        return mpRestOrdersResource.listOrders();
    }

    private static String escape(String v) {
        return v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
