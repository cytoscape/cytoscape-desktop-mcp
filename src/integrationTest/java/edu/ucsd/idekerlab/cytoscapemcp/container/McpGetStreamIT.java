package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient;
import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient.Event;
import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient.EventStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The event stream at {@code GET /mcp}, served by the built app jar inside Karaf. */
public class McpGetStreamIT {

    private static final Duration SOON = Duration.ofSeconds(10);
    private static final Duration A_WHILE = Duration.ofSeconds(2);

    private static KarafContainer karaf;

    private McpHttpClient client;
    private String session;

    @BeforeClass
    public static void startContainer() throws Exception {
        karaf = KarafContainer.start();
    }

    @AfterClass
    public static void stopContainer() {
        if (karaf != null) {
            karaf.close();
        }
    }

    @Before
    public void openSession() throws Exception {
        client = new McpHttpClient(karaf.uri("/mcp"));
        session = client.openSession();
    }

    @Test
    public void validSession_opensAStreamThatStaysOpen() throws Exception {
        try (EventStream stream = client.openStream(session, null)) {
            assertEquals(200, stream.response().statusCode());
            assertTrue(
                    stream.response()
                            .headers()
                            .firstValue("content-type")
                            .orElse("")
                            .startsWith("text/event-stream"));
            assertNull("nothing was sent yet", stream.next(A_WHILE));
            assertTrue(stream.isOpen());
        }
    }

    @Test
    public void notification_arrivesAsAMessageEvent() throws Exception {
        try (EventStream stream = client.openStream(session, null)) {
            karaf.notifySession(session, "notifications/first");
            karaf.notifySession(session, "notifications/second");

            assertMessage("notifications/first", stream.next(SOON));
            assertMessage("notifications/second", stream.next(SOON));
        }
    }

    @Test
    public void toolCall_answersWhileTheStreamStaysOpen() throws Exception {
        try (EventStream stream = client.openStream(session, null)) {
            HttpResponse<String> call =
                    client.post(
                            McpHttpClient.BOTH,
                            session,
                            McpHttpClient.requestJson(
                                    "tools/call",
                                    "{\"name\":\"get_loaded_network_views\",\"arguments\":{}}"));

            assertEquals(200, call.statusCode());
            assertTrue(call.body(), call.body().contains("\"isError\":false"));
            assertTrue(stream.isOpen());
            karaf.notifySession(session, "notifications/after-call");
            assertMessage("notifications/after-call", stream.next(SOON));
        }
    }

    @Test
    public void droppedStream_canBeReopened() throws Exception {
        client.openStream(session, null).close();

        try (EventStream reopened = client.openStream(session, null)) {
            karaf.notifySession(session, "notifications/after-reopen");
            assertMessage("notifications/after-reopen", reopened.next(SOON));
        }
    }

    @Test
    public void reconnectWithLastEventId_receivesTheNextNotification() throws Exception {
        String lastEventId;
        try (EventStream stream = client.openStream(session, null)) {
            karaf.notifySession(session, "notifications/before-drop");
            lastEventId = stream.next(SOON).id();
        }
        assertNotNull(lastEventId);

        try (EventStream reconnected = client.openStream(session, lastEventId)) {
            karaf.notifySession(session, "notifications/after-reconnect");
            assertMessage("notifications/after-reconnect", reconnected.next(SOON));
        }
    }

    @Test
    public void notification_reachesOnlyItsOwnSession() throws Exception {
        String other = client.openSession();
        try (EventStream mine = client.openStream(session, null);
                EventStream theirs = client.openStream(other, null)) {
            karaf.notifySession(session, "notifications/mine");

            assertMessage("notifications/mine", mine.next(SOON));
            assertNull(theirs.next(A_WHILE));
        }
    }

    @Test
    public void acceptWithoutEventStream_isRefused() throws Exception {
        assertEquals(400, client.get(McpHttpClient.JSON, session).statusCode());
    }

    @Test
    public void missingSession_isRefused() throws Exception {
        assertEquals(400, client.get(McpHttpClient.EVENT_STREAM, null).statusCode());
    }

    @Test
    public void unknownSession_isNotFound() throws Exception {
        assertEquals(404, client.get(McpHttpClient.EVENT_STREAM, "unknown").statusCode());
    }

    @Test
    public void deletedSession_endsItsStreamAndIsNotFound() throws Exception {
        try (EventStream stream = client.openStream(session, null)) {
            assertEquals(200, client.delete(session).statusCode());

            assertTrue("the stream ends with its session", stream.awaitEnd(SOON));
            assertEquals(404, client.get(McpHttpClient.EVENT_STREAM, session).statusCode());
        }
    }

    @Test
    public void crossOriginHeader_isPresentOnce() throws Exception {
        try (EventStream stream = client.openStream(session, null)) {
            assertEquals(
                    List.of("*"),
                    stream.response().headers().allValues("Access-Control-Allow-Origin"));
        }
    }

    @Test
    public void healthAndManifest_stillReachTheRestServlet() throws Exception {
        HttpResponse<String> health = karaf.get("/mcp/health");
        assertEquals(200, health.statusCode());
        assertTrue(health.body().contains("mcp-streamable-http"));

        HttpResponse<String> manifest = karaf.get("/mcp/manifest");
        assertEquals(200, manifest.statusCode());
        assertTrue(manifest.body().contains("### `"));
    }

    private static void assertMessage(String method, Event event) {
        assertNotNull("expected " + method, event);
        assertEquals("message", event.type());
        assertTrue(event.data(), event.data().contains("\"" + method + "\""));
    }
}
