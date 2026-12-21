package edu.ucsd.idekerlab.cytoscapemcp;

import java.io.IOException;
import java.io.InputStream;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Serves the informational endpoints {@code /mcp/health} and {@code /mcp/manifest} through CyREST.
 *
 * <p>Registered as an OSGi service in {@link CyActivator}. CyREST discovers the {@code @Path}
 * annotation and adds this resource to its Jersey application. MCP traffic itself goes to the
 * servlet that {@link McpServletPublisher} publishes at {@code /mcp}.
 */
@Path("/mcp")
public class McpEndpoint {

    private static final Logger logger = LoggerFactory.getLogger(McpEndpoint.class);

    private final BooleanSupplier running;

    /**
     * @param running whether the MCP servlet is accepting requests
     */
    public McpEndpoint(BooleanSupplier running) {
        this.running = running;
    }

    /**
     * Stateless health check — no session required.
     *
     * <p>Returns {@code 200 {"status":"ok","transport":"mcp-streamable-http"}} while the server is
     * running, or {@code 503} while it is shutting down.
     */
    @GET
    @Path("health")
    @Produces(MediaType.APPLICATION_JSON)
    public Response handleHealth() {
        if (!running.getAsBoolean()) {
            return Response.status(503).entity("Server is shutting down").build();
        }
        return Response.ok("{\"status\":\"ok\",\"transport\":\"mcp-streamable-http\"}").build();
    }

    /**
     * Returns the pre-generated API manifest as Markdown.
     *
     * <p>The file {@code MCPManifest.md} is generated during the Gradle build by {@link
     * McpManifest#main} and bundled as a classpath resource at {@code /MCPManifest.md}. This
     * endpoint serves it as-is with content-type {@code text/markdown}.
     */
    @GET
    @Path("manifest")
    @Produces("text/markdown")
    public Response handleManifest() {
        try (InputStream is = McpEndpoint.class.getResourceAsStream("/MCPManifest.md")) {
            if (is == null) {
                logger.warn("MCPManifest.md not found on classpath");
                return Response.status(Response.Status.NOT_FOUND)
                        .entity("MCPManifest.md not found on classpath")
                        .build();
            }
            byte[] bytes = is.readAllBytes();
            return Response.ok(bytes).type("text/markdown").build();
        } catch (IOException e) {
            logger.error("Failed to read MCPManifest.md", e);
            return Response.serverError()
                    .entity("Failed to read manifest: " + e.getMessage())
                    .build();
        }
    }
}
