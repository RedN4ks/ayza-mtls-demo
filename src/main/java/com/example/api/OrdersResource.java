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
 * The single business endpoint. Calls the upstream mTLS-protected service via
 * {@link MtlsHttpClient} and mirrors its response.
 */
@Path("/orders")
@ApplicationScoped
public class OrdersResource {

    private static final Logger LOG = LoggerFactory.getLogger(OrdersResource.class);

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "upstream.url")
    String upstreamUrl;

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

    private static String escape(String v) {
        return v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
