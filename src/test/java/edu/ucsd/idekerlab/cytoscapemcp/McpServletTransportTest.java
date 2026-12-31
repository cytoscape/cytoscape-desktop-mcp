package edu.ucsd.idekerlab.cytoscapemcp;

import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient;
import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient.Event;
import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient.EventStream;

import org.cytoscape.event.CyEventHelper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ErrorCodes;
import io.modelcontextprotocol.spec.McpSchema.JsonSchema;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.servlet.DispatcherType;

/** Drives the MCP servlet and its filter over real HTTP, on an embedded Jetty. */
public class McpServletTransportTest {

    private static final String TOOL_CALL =
            McpHttpClient.requestJson(
                    "tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hello\"}}");
    private static final Duration SOON = Duration.ofSeconds(10);

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServletStreamableServerTransportProvider transport;
    private McpSyncServer mcpServer;
    private Server jetty;
    private McpHttpClient client;

    @Before
    public void setUp() throws Exception {
        transport = McpServletTransport.create();
        mcpServer =
                McpServer.sync(transport)
                        .serverInfo("test-server", "1.0")
                        .capabilities(ServerCapabilities.builder().tools(false).build())
                        .jsonMapper(new JacksonMcpJsonMapper(mapper))
                        .jsonSchemaValidator(new DefaultJsonSchemaValidator(mapper))
                        .tools(echoTool())
                        .build();

        ServletContextHandler context = new ServletContextHandler();
        ServletHolder servlet = new ServletHolder(transport);
        servlet.setAsyncSupported(true);
        context.addServlet(servlet, McpServletTransport.ENDPOINT);
        FilterHolder filter = new FilterHolder(new McpServletFilter(mock(CyEventHelper.class)));
        filter.setAsyncSupported(true);
        context.addFilter(filter, McpServletTransport.ENDPOINT, EnumSet.of(DispatcherType.REQUEST));

        jetty = new Server();
        ServerConnector connector = new ServerConnector(jetty);
        connector.setHost("localhost");
        jetty.addConnector(connector);
        jetty.setHandler(context);
        jetty.start();
        client =
                new McpHttpClient(
                        URI.create("http://localhost:" + connector.getLocalPort() + "/mcp"));
    }

    @After
    public void tearDown() throws Exception {
        mcpServer.close();
        jetty.stop();
    }

    // --- initialize ---

    @Test
    public void initialize_returnsServerInfoAndSessionId() throws Exception {
        HttpResponse<String> r =
                client.post(McpHttpClient.BOTH, null, McpHttpClient.initializeJson());

        assertEquals(200, r.statusCode());
        assertTrue(contentType(r).startsWith("application/json"));
        assertTrue(r.headers().firstValue("mcp-session-id").isPresent());
        JsonNode result = mapper.readTree(r.body()).get("result");
        assertEquals("test-server", result.get("serverInfo").get("name").asText());
        assertNotNull(result.get("protocolVersion"));
    }

    // --- POST ---

    @Test
    public void toolCall_streamsItsResult() throws Exception {
        HttpResponse<String> r = client.post(McpHttpClient.BOTH, client.openSession(), TOOL_CALL);

        assertEquals(200, r.statusCode());
        assertTrue(contentType(r).startsWith("text/event-stream"));
        assertTrue(r.body(), r.body().contains("event: message"));
        assertTrue(r.body(), r.body().contains("echo: hello"));
    }

    @Test
    public void toolCall_eventCarriesNoIdWhenTheMessageHasNone() throws Exception {
        String body = client.post(McpHttpClient.BOTH, client.openSession(), TOOL_CALL).body();

        assertFalse(body, body.startsWith("id:") || body.contains("\nid:"));
    }

    @Test
    public void notification_isAccepted() throws Exception {
        HttpResponse<String> r =
                client.post(
                        McpHttpClient.BOTH,
                        client.openSession(),
                        "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

        assertEquals(202, r.statusCode());
    }

    @Test
    public void post_withoutAccept_isRefused() throws Exception {
        assertError(
                400,
                ErrorCodes.METHOD_NOT_FOUND,
                client.post(null, null, McpHttpClient.initializeJson()));
    }

    @Test
    public void post_acceptWithoutEventStream_isRefused() throws Exception {
        assertError(
                400,
                ErrorCodes.METHOD_NOT_FOUND,
                client.post(McpHttpClient.JSON, null, McpHttpClient.initializeJson()));
    }

    @Test
    public void post_acceptWithoutJson_isRefused() throws Exception {
        assertError(
                400,
                ErrorCodes.METHOD_NOT_FOUND,
                client.post(McpHttpClient.EVENT_STREAM, null, McpHttpClient.initializeJson()));
    }

    @Test
    public void post_malformedJson_isRefused() throws Exception {
        assertError(
                400, ErrorCodes.INVALID_REQUEST, client.post(McpHttpClient.BOTH, null, "not-json"));
    }

    @Test
    public void post_withoutSession_isRefused() throws Exception {
        assertError(
                400, ErrorCodes.METHOD_NOT_FOUND, client.post(McpHttpClient.BOTH, null, TOOL_CALL));
    }

    @Test
    public void post_unknownSession_isNotFound() throws Exception {
        assertError(
                404,
                ErrorCodes.INTERNAL_ERROR,
                client.post(McpHttpClient.BOTH, "unknown", TOOL_CALL));
    }

    // --- DELETE ---

    @Test
    public void delete_endsTheSession() throws Exception {
        String session = client.openSession();

        assertEquals(200, client.delete(session).statusCode());
        assertEquals(404, client.delete(session).statusCode());
        assertEquals(404, client.post(McpHttpClient.BOTH, session, TOOL_CALL).statusCode());
    }

    @Test
    public void delete_withoutSession_isRefused() throws Exception {
        assertError(400, ErrorCodes.METHOD_NOT_FOUND, client.delete(null));
    }

    // --- GET ---

    @Test
    public void reconnectWithLastEventId_receivesNewNotifications() throws Exception {
        String session = client.openSession();
        try (EventStream stream = client.openStream(session, "an-earlier-event")) {
            transport.notifyClient(session, "notifications/test", Map.of("n", 1)).block();

            Event event = stream.next(SOON);
            assertNotNull("a reconnected stream must receive notifications", event);
            assertTrue(event.data(), event.data().contains("notifications/test"));
        }
    }

    @Test
    public void quietStream_answersBeforeItsFirstEvent() throws Exception {
        try (EventStream stream = client.openStream(client.openSession(), null)) {
            assertEquals(200, stream.response().statusCode());
        }
    }

    // --- cross-origin headers ---

    @Test
    public void crossOriginHeaders_matchCyRest_onEveryKindOfReply() throws Exception {
        String session = client.openSession();
        assertCrossOrigin(client.post(McpHttpClient.BOTH, session, TOOL_CALL));
        assertCrossOrigin(client.post(McpHttpClient.BOTH, "unknown", TOOL_CALL));
        assertCrossOrigin(client.delete("unknown"));
        assertCrossOrigin(client.options());
    }

    // --- shutdown ---

    @Test
    public void afterClose_requestsAreUnavailable() throws Exception {
        mcpServer.close();

        assertEquals(
                503,
                client.post(McpHttpClient.BOTH, null, McpHttpClient.initializeJson()).statusCode());
    }

    // --- helpers ---

    private static SyncToolSpecification echoTool() {
        return SyncToolSpecification.builder()
                .tool(
                        Tool.builder()
                                .name("echo")
                                .description("Echoes its text")
                                .inputSchema(
                                        new JsonSchema(
                                                "object",
                                                Map.of("text", Map.of("type", "string")),
                                                List.of("text"),
                                                null,
                                                null,
                                                null))
                                .build())
                .callHandler(
                        (exchange, request) ->
                                CallToolResult.builder()
                                        .addTextContent("echo: " + request.arguments().get("text"))
                                        .build())
                .build();
    }

    private static String contentType(HttpResponse<?> r) {
        return r.headers().firstValue("content-type").orElse("");
    }

    /** The body is exactly a code and a message, so nothing of the Java exception leaks. */
    private void assertError(int status, int code, HttpResponse<String> r) throws Exception {
        assertEquals(status, r.statusCode());
        JsonNode body = mapper.readTree(r.body());
        assertEquals(r.body(), 2, body.size());
        assertEquals(code, body.get("code").asInt());
        assertFalse(body.get("message").asText().isEmpty());
    }

    /** A thread that outlives the transport would stay behind when the app is stopped. */
    @Test
    public void leavesNoThreadBehind() {
        McpServletTransport.create().closeGracefully().block();
        assertEquals(
                0,
                Thread.getAllStackTraces().keySet().stream()
                        .filter(thread -> thread.getName().contains("session-sweeper"))
                        .count());
    }

    private static void assertCrossOrigin(HttpResponse<?> r) {
        assertEquals(List.of("*"), r.headers().allValues("Access-Control-Allow-Origin"));
        assertEquals(List.of("true"), r.headers().allValues("Access-Control-Allow-Credentials"));
        assertEquals(
                List.of("origin, content-type, accept, authorization"),
                r.headers().allValues("Access-Control-Allow-Headers"));
        assertEquals(
                List.of("GET, POST, PUT, DELETE, OPTIONS, HEAD"),
                r.headers().allValues("Access-Control-Allow-Methods"));
    }
}
