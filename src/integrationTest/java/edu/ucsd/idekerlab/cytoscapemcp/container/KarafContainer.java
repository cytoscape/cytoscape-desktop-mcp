package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.ops4j.pax.exam.Option;
import org.ops4j.pax.exam.TestContainer;
import org.ops4j.pax.exam.spi.PaxExamRuntime;

import static org.ops4j.pax.exam.CoreOptions.url;
import static org.ops4j.pax.exam.CoreOptions.vmOption;
import static org.ops4j.pax.exam.karaf.options.KarafDistributionOption.editConfigurationFilePut;
import static org.ops4j.pax.exam.karaf.options.KarafDistributionOption.features;
import static org.ops4j.pax.exam.karaf.options.KarafDistributionOption.karafDistributionConfiguration;
import static org.ops4j.pax.exam.karaf.options.KarafDistributionOption.keepRuntimeFolder;

/** A Karaf holding the built app jar, driven from outside over HTTP. */
final class KarafContainer implements AutoCloseable {

    private static final Duration START_LIMIT = Duration.ofSeconds(90);

    private static final int APP_START_LEVEL = 90;

    private final HttpClient http = HttpClient.newHttpClient();
    private final int port;
    private final TestContainer container;

    private KarafContainer(int port, TestContainer container) {
        this.port = port;
        this.container = container;
    }

    /** Starts the container and waits until the app reports it is healthy. */
    static KarafContainer start() throws Exception {
        int port = freePort();
        TestContainer container =
                PaxExamRuntime.createContainer(PaxExamRuntime.createServerSystem(options(port)));
        KarafContainer karaf = new KarafContainer(port, container);
        try {
            container.start();
            karaf.awaitHealthy();
        } catch (Exception | Error e) {
            try {
                karaf.close();
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        return karaf;
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    HttpResponse<String> get(String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Makes the server inside the container send one notification to a session. */
    void notifySession(String session, String method) throws Exception {
        control("/test/notify?session=" + session + "&method=" + method);
    }

    void stopApp() throws Exception {
        control("/test/stop");
    }

    @Override
    public void close() {
        container.stop();
    }

    private void control(String path) throws Exception {
        HttpResponse<String> response =
                http.send(
                        HttpRequest.newBuilder(uri(path))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(path + " answered " + response.body());
        }
    }

    private void awaitHealthy() throws Exception {
        Instant limit = Instant.now().plus(START_LIMIT);
        String last = "no answer";
        while (Instant.now().isBefore(limit)) {
            try {
                HttpResponse<String> health = get("/mcp/health");
                if (health.statusCode() == 200) {
                    return;
                }
                last = "status " + health.statusCode();
            } catch (ConnectException e) {
                last = "connection refused";
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("The app did not become healthy: " + last);
    }

    private static Option[] options(int port) {
        File work = new File(System.getProperty("container.work"));
        List<Option> options = new ArrayList<>();
        options.add(
                karafDistributionConfiguration()
                        .frameworkUrl(fileUrl(System.getProperty("container.karaf")))
                        .name("Apache Karaf")
                        .karafVersion(System.getProperty("container.karaf.version"))
                        .unpackDirectory(work)
                        .useDeployFolder(false));
        options.add(keepRuntimeFolder());
        options.add(
                editConfigurationFilePut(
                        "etc/org.ops4j.pax.web.cfg",
                        "org.osgi.service.http.port",
                        String.valueOf(port)));
        options.add(vmOption("-Djava.awt.headless=true"));
        // Keeps the app away from the settings in the real home folder.
        options.add(vmOption("-Duser.home=" + new File(work, "home").getAbsolutePath()));
        options.add(
                features(
                        "mvn:org.apache.karaf.features/standard/"
                                + System.getProperty("container.karaf.version")
                                + "/xml/features",
                        "http-whiteboard"));
        for (String library : paths("container.libraries")) {
            options.add(url(fileUrl(library)));
        }
        // As in Cytoscape, apps start once the REST libraries are running.
        for (String app : paths("container.apps")) {
            options.add(url(fileUrl(app)).startLevel(APP_START_LEVEL));
        }
        return options.toArray(new Option[0]);
    }

    private static String[] paths(String property) {
        return System.getProperty(property).split(File.pathSeparator);
    }

    private static String fileUrl(String path) {
        return new File(path).toURI().toString();
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
