package com.example.api;

import com.example.mtls.MtlsHttpClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.HttpsURLConnection;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * CDI service bean that demonstrates mTLS calls via the legacy {@link HttpURLConnection} API.
 * Exposed as {@code GET /api/orders/legacy} via {@link OrdersResource}.
 *
 * <p>A new connection is opened on every call. The SSLSocketFactory is obtained from Ayza's
 * live {@code SSLContext} at connection time, so every new connection automatically uses
 * whatever client cert is currently loaded — the hot-reload is transparent.
 */
@ApplicationScoped
public class LegacyOrdersResource {

    private static final Logger LOG = LoggerFactory.getLogger(LegacyOrdersResource.class);

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "upstream.url")
    String upstreamUrl;

    public Response listOrders() {
        try {
            URL url = new URL(upstreamUrl + "/v1/orders");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            if (conn instanceof HttpsURLConnection httpsConn) {
                // Obtain the SSLSocketFactory from Ayza's live SSLContext.
                // Because the SSLContext wraps HotSwappableX509ExtendedKeyManager,
                // the factory always reflects the currently loaded identity.
                httpsConn.setSSLSocketFactory(
                        mtlsHttpClient.getSslFactory().getSslContext().getSocketFactory());
            }
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(10_000);

            int statusCode = conn.getResponseCode();
            InputStream rawStream = statusCode < 400
                    ? conn.getInputStream()
                    : conn.getErrorStream();
            InputStream inputStream = rawStream != null ? rawStream : InputStream.nullInputStream();
            String body;
            try (inputStream) {
                body = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            }
            conn.disconnect();

            return Response.status(statusCode)
                    .entity(body)
                    .type(MediaType.APPLICATION_JSON)
                    .build();
        } catch (Exception e) {
            LOG.error("Upstream legacy call failed: {}", e.toString());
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
