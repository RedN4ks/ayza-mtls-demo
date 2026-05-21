package com.example.api;

import com.example.mtls.IdentitySummary;
import com.example.mtls.MtlsHttpClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Operational endpoints used by the manual rotation test. Both are gated by
 * {@code mtls.admin.enabled}; if the flag is false (default), they return 404
 * so they can't be hit accidentally in environments that enable this code path.
 *
 * <ul>
 *   <li>{@code POST /api/admin/reload-ssl} — forces an immediate reload from
 *       disk. Returns the resulting {@link IdentitySummary} so the caller can
 *       confirm what's now active in the JVM.</li>
 *   <li>{@code GET /api/admin/identity} — reports the currently-loaded cert
 *       without triggering a reload.</li>
 * </ul>
 */
@Path("/admin")
@ApplicationScoped
public class AdminResource {

    @Inject
    MtlsHttpClient mtlsHttpClient;

    @Inject @ConfigProperty(name = "mtls.admin.enabled", defaultValue = "false")
    boolean adminEnabled;

    @POST
    @Path("/reload-ssl")
    @Produces(MediaType.APPLICATION_JSON)
    public Response reloadSsl() {
        if (!adminEnabled) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        return Response.ok(toJson(mtlsHttpClient.reloadNow())).build();
    }

    @GET
    @Path("/identity")
    @Produces(MediaType.APPLICATION_JSON)
    public Response currentIdentity() {
        if (!adminEnabled) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        return Response.ok(toJson(mtlsHttpClient.currentIdentitySummary())).build();
    }

    private static String toJson(IdentitySummary s) {
        return String.format(
                "{\"subject\":\"%s\",\"serial\":\"%s\",\"notAfter\":\"%s\"}",
                escape(s.subject()), escape(s.serial()), escape(s.notAfter()));
    }

    private static String escape(String v) {
        return v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
