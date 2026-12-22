package edu.ucsd.idekerlab.cytoscapemcp.fixture;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A small MCP client that speaks raw HTTP, so tests see the exact status, headers and events. */
public final class McpHttpClient {

    public static final String JSON = "application/json";
    public static final String EVENT_STREAM = "text/event-stream";
    public static final String BOTH = JSON + ", " + EVENT_STREAM;

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final URI endpoint;

    public McpHttpClient(URI endpoint) {
        this.endpoint = endpoint;
    }

    /** Opens a session and completes the handshake. Returns the session id. */
    public String openSession() throws Exception {
        HttpResponse<String> init = post(BOTH, null, initializeJson());
        String sessionId = init.headers().firstValue("mcp-session-id").orElseThrow();
        post(
                BOTH,
                sessionId,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{}}");
        return sessionId;
    }

    public static String initializeJson() {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";
    }

    public static String requestJson(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\""
                + method
                + "\",\"params\":"
                + params
                + "}";
    }

    public HttpResponse<String> post(String accept, String sessionId, String body)
            throws Exception {
        return send(
                request(accept, sessionId)
                        .header("Content-Type", JSON)
                        .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    public HttpResponse<String> delete(String sessionId) throws Exception {
        return send(request(null, sessionId).DELETE());
    }

    public HttpResponse<String> options() throws Exception {
        return send(request(null, null).method("OPTIONS", HttpRequest.BodyPublishers.noBody()));
    }

    /** Sends a GET that is expected to be refused, and reads its whole body. */
    public HttpResponse<String> get(String accept, String sessionId) throws Exception {
        return send(request(accept, sessionId).GET());
    }

    /** Sends a GET that is expected to open an event stream. */
    public EventStream openStream(String sessionId, String lastEventId) throws Exception {
        HttpRequest.Builder request = request(EVENT_STREAM, sessionId).GET();
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        return new EventStream(
                http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream()));
    }

    private HttpRequest.Builder request(String accept, String sessionId) {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(TIMEOUT);
        if (accept != null) {
            request.header("Accept", accept);
        }
        if (sessionId != null) {
            request.header("mcp-session-id", sessionId);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** One server-sent event. {@code id} is null when the event has none. */
    public record Event(String id, String type, String data) {}

    /** An open event stream, read on its own thread. */
    public static final class EventStream implements AutoCloseable {

        private final HttpResponse<InputStream> response;
        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final Thread reader;

        EventStream(HttpResponse<InputStream> response) {
            this.response = response;
            this.reader = new Thread(this::read, "event-stream-reader");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        public HttpResponse<InputStream> response() {
            return response;
        }

        /** Returns the next event, or null when none arrives in time. */
        public Event next(Duration wait) throws InterruptedException {
            return events.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
        }

        /** Whether the server has kept the connection open. */
        public boolean isOpen() {
            return reader.isAlive();
        }

        /** Waits for the server to end the stream. Returns whether it did. */
        public boolean awaitEnd(Duration wait) throws InterruptedException {
            reader.join(wait.toMillis());
            return !reader.isAlive();
        }

        @Override
        public void close() throws IOException {
            response.body().close();
        }

        private void read() {
            try (BufferedReader lines =
                    new BufferedReader(
                            new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String id = null;
                String type = null;
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = lines.readLine()) != null) {
                    if (line.startsWith("id: ")) {
                        id = line.substring(4);
                    } else if (line.startsWith("event: ")) {
                        type = line.substring(7);
                    } else if (line.startsWith("data: ")) {
                        data.append(line.substring(6));
                    } else if (line.isEmpty() && data.length() > 0) {
                        events.add(new Event(id, type, data.toString()));
                        id = null;
                        type = null;
                        data.setLength(0);
                    }
                }
            } catch (IOException e) {
                // The stream was closed by this client or dropped by the server.
            }
        }
    }
}
