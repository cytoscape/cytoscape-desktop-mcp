package edu.ucsd.idekerlab.cytoscapemcp;

import java.util.Properties;

import com.fasterxml.jackson.databind.ObjectMapper;

import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandGatewayGetTool;
import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandGatewayInvokeTool;
import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandGatewaySearchTool;
import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandInvokeValidator;
import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandService;
import edu.ucsd.idekerlab.cytoscapemcp.tools.AnalyzeNetworkTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.ApplyLayoutTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.CreateContinuousMappingTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.CreateDiscreteMappingGeneratedTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.CreateDiscreteMappingTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.CreateNetworkViewTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.CreatePassthroughMappingTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GeneratorService;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetColumnDistinctValuesTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetColumnRangeTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetCompatibleColumnsTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetFileColumnsTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetLayoutAlgorithmsTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetLoadedNetworkViewsTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetMappablePropertiesTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetStylesTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.GetVisualStyleDefaultsTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.InspectTabularFileTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.LoadNetworkViewTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.SetCurrentNetworkViewTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.SetVisualDefaultTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.SwitchCurrentStyleTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.TableImportFileTool;
import edu.ucsd.idekerlab.cytoscapemcp.tools.TabularTypeConverter;
import edu.ucsd.idekerlab.cytoscapemcp.tools.ValidationService;
import edu.ucsd.idekerlab.cytoscapemcp.tools.VisualPropertyService;

import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.command.AvailableCommands;
import org.cytoscape.command.CommandExecutorTaskFactory;
import org.cytoscape.io.read.CyNetworkReaderManager;
import org.cytoscape.io.read.InputStreamTaskFactory;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyTableFactory;
import org.cytoscape.model.CyTableManager;
import org.cytoscape.property.CyProperty;
import org.cytoscape.util.color.PaletteProviderManager;
import org.cytoscape.view.layout.CyLayoutAlgorithmManager;
import org.cytoscape.view.model.CyNetworkViewFactory;
import org.cytoscape.view.model.CyNetworkViewManager;
import org.cytoscape.view.presentation.RenderingEngineManager;
import org.cytoscape.view.vizmap.VisualMappingFunctionFactory;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualStyleFactory;
import org.cytoscape.work.SynchronousTaskManager;
import org.cytoscape.work.TaskManager;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;

/**
 * Static factory that creates and fully registers an {@link McpSyncServer} instance.
 *
 * <p>Centralises MCP server construction so that both {@link CyActivator} (OSGi runtime) and {@link
 * McpManifest} (standalone Gradle task) use identical tool/prompt registrations. Cytoscape service
 * parameters are nullable — they are stored in tool instances but only accessed inside handler
 * lambdas at call time, not during schema/spec construction via {@code toSpec()}.
 */
public final class McpServerFactory {

    /**
     * Creates and returns a fully-registered {@link McpSyncServer}.
     *
     * @param transportProvider the transport layer; required for server construction
     * @param objectMapper Jackson mapper used for JSON serialization
     * @param serverVersion version string embedded in the MCP server-info response
     * @param cyProperties app properties (nullable — used only by handler logic)
     * @param appManager Cytoscape application manager (nullable)
     * @param networkManager Cytoscape network manager (nullable)
     * @param viewManager Cytoscape network-view manager (nullable)
     * @param taskManager Cytoscape task manager (nullable)
     * @param cxReaderFactory CX network reader factory (nullable)
     * @param vmmManager visual mapping manager (nullable)
     * @param renderingEngineManager rendering engine manager (nullable)
     * @param continuousMappingFactory continuous visual mapping factory (nullable)
     * @param discreteMappingFactory discrete visual mapping factory (nullable)
     * @param passthroughMappingFactory passthrough visual mapping factory (nullable)
     * @param layoutManager Cytoscape layout algorithm manager (nullable)
     * @param networkReaderManager Cytoscape network reader manager for format auto-detection
     *     (nullable)
     * @param networkFactory Cytoscape network factory for creating networks from tabular data
     *     (nullable)
     * @param networkViewFactory Cytoscape network-view factory (nullable)
     * @param syncTaskManager synchronous task manager (nullable)
     * @param commandExecutorTaskFactory command executor for invoking registered app commands
     *     (nullable)
     * @param visualStyleFactory factory for creating new visual styles (nullable)
     * @param availableCommands Cytoscape command registry for gateway tools (nullable)
     * @param commandService Lucene-backed command index for gateway search (nullable)
     * @param ensureCommandIndexed builds the command index on its first read; the only trigger for
     *     the initial build, since the app does no scanning at startup (nullable)
     * @param tableFactory Cytoscape table factory for creating standalone tables (nullable)
     * @param tableManager Cytoscape table manager for registering tables (nullable)
     */
    public static McpSyncServer create(
            McpStreamableServerTransportProvider transportProvider,
            ObjectMapper objectMapper,
            String serverVersion,
            CyProperty<Properties> cyProperties,
            CyApplicationManager appManager,
            CyNetworkManager networkManager,
            CyNetworkViewManager viewManager,
            TaskManager<?, ?> taskManager,
            InputStreamTaskFactory cxReaderFactory,
            VisualMappingManager vmmManager,
            RenderingEngineManager renderingEngineManager,
            VisualMappingFunctionFactory continuousMappingFactory,
            VisualMappingFunctionFactory discreteMappingFactory,
            VisualMappingFunctionFactory passthroughMappingFactory,
            CyLayoutAlgorithmManager layoutManager,
            CyNetworkReaderManager networkReaderManager,
            CyNetworkFactory networkFactory,
            CyNetworkViewFactory networkViewFactory,
            SynchronousTaskManager<?> syncTaskManager,
            CommandExecutorTaskFactory commandExecutorTaskFactory,
            VisualStyleFactory visualStyleFactory,
            PaletteProviderManager paletteProviderManager,
            AvailableCommands availableCommands,
            CommandService commandService,
            CyTableFactory tableFactory,
            CyTableManager tableManager,
            Runnable ensureCommandIndexed) {

        // Explicitly supply jsonMapper and jsonSchemaValidator to bypass McpJsonDefaults,
        // which uses ServiceLoader with the Thread context classloader — that classloader
        // cannot find META-INF/services inside our bundle in OSGi/Karaf/Felix.
        McpSyncServer server =
                McpServer.sync(transportProvider)
                        .serverInfo("cytoscape-mcp", serverVersion)
                        .capabilities(
                                ServerCapabilities.builder().tools(false).prompts(false).build())
                        .jsonMapper(new JacksonMcpJsonMapper(objectMapper))
                        .jsonSchemaValidator(new DefaultJsonSchemaValidator(objectMapper))
                        .build();

        // Shared stateless helper for column-type inference and value coercion.
        TabularTypeConverter typeConverter = new TabularTypeConverter();
        ValidationService validationService = new ValidationService();

        // Register tools.
        server.addTool(
                new LoadNetworkViewTool(
                                cyProperties,
                                appManager,
                                networkManager,
                                viewManager,
                                taskManager,
                                cxReaderFactory,
                                networkReaderManager,
                                networkFactory,
                                networkViewFactory,
                                layoutManager,
                                vmmManager,
                                typeConverter,
                                validationService)
                        .toSpec());
        server.addTool(
                new GetLoadedNetworkViewsTool(appManager, networkManager, viewManager, vmmManager)
                        .toSpec());
        server.addTool(
                new SetCurrentNetworkViewTool(appManager, networkManager, viewManager).toSpec());
        server.addTool(
                new CreateNetworkViewTool(
                                appManager,
                                networkManager,
                                viewManager,
                                networkViewFactory,
                                validationService)
                        .toSpec());
        server.addTool(new InspectTabularFileTool().toSpec());
        server.addTool(new GetFileColumnsTool(typeConverter, validationService).toSpec());
        server.addTool(
                new AnalyzeNetworkTool(
                                appManager,
                                syncTaskManager,
                                commandExecutorTaskFactory,
                                validationService)
                        .toSpec());
        server.addTool(new GetLayoutAlgorithmsTool(layoutManager).toSpec());
        server.addTool(new ApplyLayoutTool(appManager, layoutManager, syncTaskManager).toSpec());
        VisualPropertyService vpService = new VisualPropertyService();
        GeneratorService generatorService = new GeneratorService(paletteProviderManager);
        server.addTool(
                new GetVisualStyleDefaultsTool(
                                appManager, vmmManager, renderingEngineManager, vpService)
                        .toSpec());
        server.addTool(
                new SetVisualDefaultTool(
                                appManager,
                                vmmManager,
                                renderingEngineManager,
                                vpService,
                                validationService)
                        .toSpec());
        server.addTool(
                new GetMappablePropertiesTool(
                                appManager, vmmManager, renderingEngineManager, vpService)
                        .toSpec());
        server.addTool(
                new GetCompatibleColumnsTool(appManager, renderingEngineManager, vpService)
                        .toSpec());
        server.addTool(new GetColumnRangeTool(appManager).toSpec());
        server.addTool(new GetColumnDistinctValuesTool(appManager, validationService).toSpec());
        server.addTool(
                new CreateContinuousMappingTool(
                                appManager,
                                vmmManager,
                                renderingEngineManager,
                                continuousMappingFactory,
                                vpService)
                        .toSpec());
        server.addTool(
                new CreateDiscreteMappingTool(
                                appManager,
                                vmmManager,
                                renderingEngineManager,
                                discreteMappingFactory,
                                vpService)
                        .toSpec());
        server.addTool(
                new CreateDiscreteMappingGeneratedTool(
                                appManager,
                                vmmManager,
                                renderingEngineManager,
                                discreteMappingFactory,
                                vpService,
                                generatorService,
                                validationService)
                        .toSpec());
        server.addTool(
                new CreatePassthroughMappingTool(
                                appManager,
                                vmmManager,
                                renderingEngineManager,
                                passthroughMappingFactory,
                                vpService)
                        .toSpec());
        server.addTool(new GetStylesTool(vmmManager).toSpec());
        server.addTool(
                new SwitchCurrentStyleTool(
                                appManager, vmmManager, visualStyleFactory, validationService)
                        .toSpec());

        server.addTool(
                new TableImportFileTool(
                                appManager,
                                tableManager,
                                tableFactory,
                                typeConverter,
                                validationService)
                        .toSpec());

        // Gateway tools — Desktop command discovery, schema retrieval, and invocation.
        server.addTool(new CommandGatewaySearchTool(commandService, ensureCommandIndexed).toSpec());
        server.addTool(new CommandGatewayGetTool(availableCommands).toSpec());
        server.addTool(
                new CommandGatewayInvokeTool(
                                availableCommands,
                                syncTaskManager,
                                commandExecutorTaskFactory,
                                new CommandInvokeValidator(availableCommands))
                        .toSpec());

        return server;
    }
}
