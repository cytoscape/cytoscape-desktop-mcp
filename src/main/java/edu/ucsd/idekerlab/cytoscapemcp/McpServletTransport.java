package edu.ucsd.idekerlab.cytoscapemcp;

import java.io.IOException;
import java.util.Map;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;

/** Builds the MCP SDK's streamable HTTP servlet with this app's endpoint path and JSON mapping. */
final class McpServletTransport {

    /** Path of the MCP endpoint on CyREST's HTTP port. */
    static final String ENDPOINT = "/mcp";

    private McpServletTransport() {}

    static HttpServletStreamableServerTransportProvider create() {
        // The mapper is explicit because the SDK's default lookup uses ServiceLoader with the
        // thread context classloader, which sees nothing inside an OSGi bundle.
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapper(objectMapper()))
                .mcpEndpoint(ENDPOINT)
                // Off: it would end sessions that are idle for 30 minutes, and SDK 1.1.5 leaves
                // its thread running after the transport is closed.
                .sessionSweepInterval(null)
                .build();
    }

    private static ObjectMapper objectMapper() {
        return new ObjectMapper()
                .registerModule(
                        new SimpleModule().addSerializer(McpError.class, new McpErrorSerializer()));
    }

    /**
     * Writes an error as {@code {"code":…,"message":…}}. The SDK servlet serializes the {@link
     * McpError} exception itself, which would send a stack trace to the client.
     */
    private static final class McpErrorSerializer extends JsonSerializer<McpError> {
        @Override
        public void serialize(McpError error, JsonGenerator json, SerializerProvider provider)
                throws IOException {
            JSONRPCError detail = error.getJsonRpcError();
            json.writePOJO(
                    Map.of("code", detail.code(), "message", String.valueOf(detail.message())));
        }
    }
}
