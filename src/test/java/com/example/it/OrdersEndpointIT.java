package com.example.it;

import com.example.JaxRsApplication;
import com.example.api.AdminResource;
import com.example.api.OrdersResource;
import com.example.mtls.IdentitySummary;
import com.example.mtls.MtlsHttpClient;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.RunAsClient;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.jboss.arquillian.test.api.ArquillianResource;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.EmptyAsset;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.jboss.shrinkwrap.resolver.api.maven.Maven;
import org.jboss.shrinkwrap.resolver.api.maven.ScopeType;

import java.io.File;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Single end-to-end integration test:
 *
 * <ol>
 *   <li>Starts a WireMock HTTPS server on :18443 requiring client cert auth.
 *       Server cert + truststore come from the test PKI bootstrapped by
 *       {@code scripts/bootstrap-pki.sh}.</li>
 *   <li>Deploys the WAR (just the four production classes + a synthetic
 *       microprofile-config.properties that points at the PKI on disk) into a
 *       remote TomEE managed by Arquillian.</li>
 *   <li>Makes a plain HTTP GET against the deployed endpoint and asserts the
 *       upstream's JSON body comes through.</li>
 * </ol>
 *
 * <p>What this proves: the {@link MtlsHttpClient} bean wires up correctly under
 * CDI, Ayza builds a working {@code SSLContext} from the on-disk P12 files,
 * the JDK 11 HttpClient presents the client cert, WireMock accepts it, and
 * the response flows back through JAX-RS.
 *
 * <p>The hot-reload feature is exercised separately by the manual rotation
 * manifest in {@code docs/MANUAL_ROTATION_TEST.md}.
 */
@ExtendWith(ArquillianExtension.class)
class OrdersEndpointIT {

    private static WireMockServer wireMock;

    @ArquillianResource
    private URL baseUrl;

    @BeforeAll
    static void startUpstream() {
        Path pkiDir = Paths.get(System.getProperty("user.dir"), "target", "pki");

        assertPkiBootstrapped(pkiDir);

        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig()
                .httpDisabled(true)
                .httpsPort(18443)
                .keystorePath(pkiDir.resolve("server-identity.p12").toString())
                .keystorePassword("testtest42")
                .keyManagerPassword("testtest42")
                .keystoreType("PKCS12")
                .needClientAuth(true)
                .trustStorePath(pkiDir.resolve("server-truststore.p12").toString())
                .trustStorePassword("testtest42")
                .trustStoreType("PKCS12"));
        wireMock.start();

        wireMock.stubFor(get("/v1/orders")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("[{\"id\":1,\"sku\":\"ABC\"}]")));
    }

    @AfterAll
    static void stopUpstream() {
        if (wireMock != null) wireMock.stop();
    }

    private static void assertPkiBootstrapped(Path pkiDir) {
        String[] required = {"ca.crt", "server-identity.p12", "server-truststore.p12",
                "client-identity.p12", "client-truststore.p12"};
        for (String name : required) {
            if (!Files.exists(pkiDir.resolve(name))) {
                throw new IllegalStateException(String.format(
                        "Test PKI not ready: missing %s in %s.%n" +
                                "Run:%n" +
                                "  ./scripts/bootstrap-pki.sh%n" +
                                "  ./scripts/rotate-client-cert.sh 60%n" +
                                "before 'mvn verify'.",
                        name, pkiDir));
            }
        }
    }

    @Deployment
    public static WebArchive deployment() {
        Path pkiDir = Paths.get(System.getProperty("user.dir"), "target", "pki");

        // The WAR carries its own microprofile-config.properties pointing the
        // bean at the on-disk PKI. We compute absolute paths here so TomEE
        // (running in a separate JVM under target/) doesn't get confused.
        String identityPath = pkiDir.resolve("client-identity.p12")
                .toAbsolutePath().toString().replace("\\", "/");
        String truststorePath = pkiDir.resolve("client-truststore.p12")
                .toAbsolutePath().toString().replace("\\", "/");

        String configProps = String.join("\n",
                "mtls.identity.path=" + identityPath,
                "mtls.identity.password=testtest42",
                "mtls.truststore.path=" + truststorePath,
                "mtls.truststore.password=testtest42",
                "upstream.url=https://localhost:18443",
                "mtls.reload.interval.minutes=60",
                "mtls.admin.enabled=true",
                "mtls.debug=false"
        );

        File[] runtimeLibs = Maven.resolver()
                .loadPomFromFile("pom.xml")
                .importDependencies(ScopeType.COMPILE, ScopeType.RUNTIME)
                .resolve()
                .withTransitivity()
                .asFile();

        return ShrinkWrap.create(WebArchive.class, "demo.war")
                .addClass(JaxRsApplication.class)
                .addClass(MtlsHttpClient.class)
                .addClass(IdentitySummary.class)
                .addClass(OrdersResource.class)
                .addClass(AdminResource.class)
                .addAsLibraries(runtimeLibs)
                .addAsResource(new StringAsset(configProps),
                        "META-INF/microprofile-config.properties")
                .addAsWebInfResource(EmptyAsset.INSTANCE, "beans.xml");
    }

    @Test
    @RunAsClient
    void orders_endpoint_proxies_upstream_payload_over_mtls() throws Exception {

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        URI ordersUri = baseUrl.toURI().resolve("api/orders");

        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(ordersUri).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode())
                .as("Webapp should proxy upstream's 200; body: " + response.body())
                .isEqualTo(200);
        assertThat(response.body())
                .as("Webapp should return upstream JSON")
                .contains("\"sku\":\"ABC\"");
    }
}
