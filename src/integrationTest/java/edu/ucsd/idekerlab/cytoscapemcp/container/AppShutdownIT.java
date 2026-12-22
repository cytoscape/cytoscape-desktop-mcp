package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.time.Duration;

import org.junit.Test;

import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient;
import edu.ucsd.idekerlab.cytoscapemcp.fixture.McpHttpClient.EventStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** What clients see when the app's bundle stops. It needs a container of its own. */
public class AppShutdownIT {

    @Test
    public void stoppingTheApp_endsStreamsAndRemovesTheEndpoint() throws Exception {
        try (KarafContainer karaf = KarafContainer.start()) {
            McpHttpClient client = new McpHttpClient(karaf.uri("/mcp"));
            try (EventStream stream = client.openStream(client.openSession(), null)) {
                karaf.stopApp();
                assertTrue("open streams end", stream.awaitEnd(Duration.ofSeconds(10)));
            }

            int status =
                    client.post(McpHttpClient.BOTH, null, McpHttpClient.initializeJson())
                            .statusCode();
            assertTrue("status " + status, status == 404 || status == 405);
            assertEquals(503, karaf.get("/mcp/health").statusCode());
        }
    }
}
