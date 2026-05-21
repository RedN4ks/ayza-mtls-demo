package com.example.api;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * MicroProfile REST Client interface for the upstream mTLS orders endpoint.
 * Used programmatically via {@link org.eclipse.microprofile.rest.client.RestClientBuilder}
 * so the SSLContext comes from Ayza (see {@link MpRestOrdersResource}).
 */
@RegisterRestClient
public interface UpstreamOrdersClient {

    @GET
    @Path("/v1/orders")
    @Produces(MediaType.APPLICATION_JSON)
    String getOrders();
}
