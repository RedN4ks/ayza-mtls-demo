package com.example.testtools;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

import java.nio.file.Path;
import java.nio.file.Paths;

import static com.github.tomakehurst.wiremock.client.WireMock.*;

/**
 * Standalone runner that boots a WireMock HTTPS server requiring client cert
 * authentication. Used during the manual rotation test (see
 * {@code docs/MANUAL_ROTATION_TEST.md}). Start it with:
 *
 * <pre>{@code mvn exec:java@mock-upstream }</pre>
 *
 * <p>Listens on {@code https://localhost:18443} by default. The TLS material
 * comes from {@code target/pki/}, which must have been bootstrapped via
 * {@code scripts/bootstrap-pki.sh} first.
 */
public final class MockUpstreamServer {

    private MockUpstreamServer() {}

    public static void main(String[] args) {
        Path pkiDir = Paths.get(
                System.getProperty("pki.dir",
                        System.getProperty("user.dir") + "/target/pki"));
        int port = Integer.parseInt(System.getProperty("https.port", "18443"));

        WireMockServer server = new WireMockServer(WireMockConfiguration.wireMockConfig()
                .httpDisabled(true)
                .httpsPort(port)
                .keystorePath(pkiDir.resolve("server-identity.p12").toString())
                .keystorePassword("testtest42")
                .keyManagerPassword("testtest42")
                .keystoreType("PKCS12")
                .needClientAuth(true)
                .trustStorePath(pkiDir.resolve("server-truststore.p12").toString())
                .trustStorePassword("testtest42")
                .trustStoreType("PKCS12"));

        server.stubFor(get("/v1/orders")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("[{\"id\":1,\"sku\":\"ABC\"}]")));

        server.start();

        System.out.println();
        System.out.println("  Mock mTLS upstream listening on https://localhost:" + port);
        System.out.println("  Stub:   GET /v1/orders  ->  200 [{\"id\":1,\"sku\":\"ABC\"}]");
        System.out.println("  Trust:  " + pkiDir.resolve("server-truststore.p12"));
        System.out.println("  Press Ctrl+C to stop.");
        System.out.println();

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));

        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            server.stop();
        }
    }
}
