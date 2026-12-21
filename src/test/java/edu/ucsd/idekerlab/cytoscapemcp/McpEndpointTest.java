package edu.ucsd.idekerlab.cytoscapemcp;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class McpEndpointTest {

    @Test
    public void health_whileRunning_reportsOk() {
        var response = new McpEndpoint(() -> true).handleHealth();

        assertEquals(200, response.getStatus());
        assertEquals(
                "{\"status\":\"ok\",\"transport\":\"mcp-streamable-http\"}", response.getEntity());
    }

    @Test
    public void health_afterShutdown_isUnavailable() {
        assertEquals(503, new McpEndpoint(() -> false).handleHealth().getStatus());
    }
}
