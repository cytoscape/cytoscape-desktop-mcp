package edu.ucsd.idekerlab.cytoscapemcp;

import java.awt.Component;
import java.awt.Container;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.GroupLayout;
import javax.swing.GroupLayout.Alignment;
import javax.swing.JToolBar;
import javax.swing.LayoutStyle.ComponentPlacement;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.Filter;
import org.osgi.framework.ServiceReference;
import org.osgi.util.tracker.ServiceTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandETLService;
import edu.ucsd.idekerlab.cytoscapemcp.gateway.CommandService;
import edu.ucsd.idekerlab.cytoscapemcp.ui.McpStatusPanel;

import org.cytoscape.app.event.AppsFinishedStartingEvent;
import org.cytoscape.app.event.AppsFinishedStartingListener;
import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.application.events.CyShutdownListener;
import org.cytoscape.application.swing.CySwingApplication;
import org.cytoscape.command.AvailableCommands;
import org.cytoscape.command.CommandExecutorTaskFactory;
import org.cytoscape.event.CyEventHelper;
import org.cytoscape.io.read.InputStreamTaskFactory;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyTableFactory;
import org.cytoscape.model.CyTableManager;
import org.cytoscape.property.AbstractConfigDirPropsReader;
import org.cytoscape.property.CyProperty;
import org.cytoscape.service.util.AbstractCyActivator;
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

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;

public class CyActivator extends AbstractCyActivator {

    /**
     * Creates the {@link ServiceTracker} used in the dynamic-install startup path. Extracted so
     * unit tests can inject a fake that fires {@link #initializeApp()} synchronously without
     * requiring a live OSGi runtime.
     */
    @FunctionalInterface
    interface CxServiceTrackerFactory {
        /**
         * @return a tracker ready to be {@code open()}ed, or {@code null} if the caller should skip
         *     opening (test-only shortcut).
         */
        ServiceTracker<InputStreamTaskFactory, InputStreamTaskFactory> create(
                BundleContext bc, Filter filter);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(CyActivator.class);

    /** Upper bound on how long a gateway search waits for the initial command index build. */
    private static final long INDEX_BUILD_TIMEOUT_SECONDS = 30;

    private volatile McpSyncServer mcpServer;
    private volatile McpServletPublisher servletPublisher;
    private volatile BundleContext bundleContext;
    private volatile CommandService commandService;
    private volatile CommandETLService commandETLService;
    private final AtomicBoolean initDone = new AtomicBoolean(false);
    private final AtomicBoolean commandIndexActivated = new AtomicBoolean(false);
    private volatile ServiceTracker<InputStreamTaskFactory, InputStreamTaskFactory>
            cxServiceTracker;
    private final CxServiceTrackerFactory cxServiceTrackerFactory;
    // Package-private so CyActivatorToolbarTest can verify removal without reflection.
    volatile McpStatusPanel mcpStatusPanel;

    /** OSGi-mandated public no-arg constructor — uses the real {@link ServiceTracker}. */
    public CyActivator() {
        this.cxServiceTrackerFactory = new RealCxServiceTrackerFactory(this);
    }

    /**
     * Package-private constructor for unit tests — callers inject a {@link CxServiceTrackerFactory}
     * that simulates service availability without a live OSGi runtime.
     */
    CyActivator(CxServiceTrackerFactory factory) {
        this.cxServiceTrackerFactory = factory;
    }

    /**
     * Production {@link CxServiceTrackerFactory}: creates a real OSGi {@link ServiceTracker} that
     * calls {@link CyActivator#initializeApp()} when {@code cytoscapeCxNetworkReaderFactory}
     * becomes available.
     */
    private static final class RealCxServiceTrackerFactory implements CxServiceTrackerFactory {
        private final CyActivator owner;

        RealCxServiceTrackerFactory(CyActivator owner) {
            this.owner = owner;
        }

        @Override
        public ServiceTracker<InputStreamTaskFactory, InputStreamTaskFactory> create(
                BundleContext bc, Filter filter) {
            return new ServiceTracker<InputStreamTaskFactory, InputStreamTaskFactory>(
                    bc, filter, null) {
                @Override
                public InputStreamTaskFactory addingService(
                        ServiceReference<InputStreamTaskFactory> reference) {
                    InputStreamTaskFactory svc = super.addingService(reference);
                    try {
                        owner.initializeApp();
                    } catch (Exception e) {
                        LOGGER.error(
                                "Failed to start Cytoscape MCP Server (dynamic install path)", e);
                    }
                    return svc;
                }
            };
        }
    }

    /**
     * Reads app properties from cytoscapemcp.props bundled in the JAR, then merges any user
     * overrides from the Cytoscape config directory. Properties are visible and editable via Edit >
     * Preferences > Properties under the "cytoscapemcp" group.
     */
    private static class PropsReader extends AbstractConfigDirPropsReader {
        PropsReader(String name, String fileName) {
            super(name, fileName, CyProperty.SavePolicy.CONFIG_DIR);
        }
    }

    @Override
    public void start(BundleContext bc) throws Exception {
        this.bundleContext = bc;
        LOGGER.info("Registering AppsFinishedStartingListener");

        // Defer MCP server init until all Cytoscape apps have finished osgi load and starting.
        // This ensures CyREST and the HTTP whiteboard are up. Also, by deferring,
        // can log during the deferred init routines as the logger infrastructure is fully ready.
        AppsFinishedStartingListener listener =
                new AppsFinishedStartingListener() {
                    @Override
                    public void handleEvent(AppsFinishedStartingEvent event) {
                        LOGGER.info("AppsFinishedStartingEvent received — initializing MCP server");
                        try {
                            initializeApp();
                        } catch (Exception e) {
                            LOGGER.error("Failed to start Cytoscape MCP Server", e);
                        }
                    }
                };
        registerService(bc, listener, AppsFinishedStartingListener.class, new Properties());

        // Stop scheduling ETL scans as soon as Cytoscape begins shutting down. This has to hang off
        // CyShutdownEvent rather than shutDown(): ShutdownHandler fires that event and only then
        // calls rootBundle.stop(), so by the time this bundle stops, peer bundles have already
        // emitted the BundleEvent.STOPPED notifications that activateCommandIndex()'s listener
        // translates into scans.
        CyShutdownListener shutdownListener =
                event -> {
                    CommandETLService etl = commandETLService;
                    if (etl != null) {
                        etl.setShuttingDown();
                        LOGGER.info("CyShutdownEvent received — ETL scans disabled");
                    }
                };
        registerService(bc, shutdownListener, CyShutdownListener.class, new Properties());

        // Second init path, needed because AppsFinishedStartingEvent has already fired (and will
        // never fire again) when the app is installed from the app store into a running Cytoscape.
        // A ServiceTracker on cytoscapeCxNetworkReaderFactory covers that case.
        //
        // Note this test does NOT tell a dynamic install apart from a cold start. AvailableCommands
        // comes from the command-executor-impl framework bundle, up long before any app, so the
        // reference is non-null either way. On a cold start the tracker fires during startup —
        // synchronously inside open() if cx-support (a bundled core app) is already registered.
        // initDone makes whichever path wins the only one that initializes. That is fine because
        // neither path touches the Cytoscape data model any more; the command index is built lazily
        // on first read (see activateCommandIndex).
        if (bc.getServiceReference(AvailableCommands.class) != null) {
            LOGGER.info("Installing ServiceTracker on the CX reader service as a second init path");
            try {
                Filter filter =
                        bc.createFilter(
                                "(&(objectClass=org.cytoscape.io.read.InputStreamTaskFactory)"
                                        + "(id=cytoscapeCxNetworkReaderFactory))");
                cxServiceTracker = cxServiceTrackerFactory.create(bc, filter);
                if (cxServiceTracker != null) {
                    cxServiceTracker.open();
                }
            } catch (org.osgi.framework.InvalidSyntaxException e) {
                LOGGER.error("Invalid OSGi filter for CX reader service tracker", e);
            }
        }
    }

    @Override
    public void shutDown() {
        // Covers the lifecycle CyShutdownEvent does not: this bundle being stopped on its own when
        // the user disables or uninstalls the app while Cytoscape keeps running.
        CommandETLService etl = commandETLService;
        if (etl != null) {
            etl.setShuttingDown();
        }
        if (cxServiceTracker != null) {
            cxServiceTracker.close();
            cxServiceTracker = null;
        }
        stopServers();
        // Remove the toolbar button on the EDT. removeNotify() on McpStatusPanel automatically
        // shuts down its liveness-probe scheduler when the component leaves the hierarchy.
        McpStatusPanel panel = mcpStatusPanel;
        if (panel != null) {
            SwingUtilities.invokeLater(
                    () -> {
                        Container parent = panel.getParent();
                        if (parent != null) {
                            parent.remove(panel);
                            parent.revalidate();
                            parent.repaint();
                            LOGGER.info("MCP status panel removed from status bar");
                        }
                    });
        }
        super.shutDown();
    }

    void initializeApp() {
        if (!initDone.compareAndSet(false, true)) {
            LOGGER.info("initializeApp already completed — no-op");
            return;
        }
        doInitializeApp();
    }

    void doInitializeApp() {
        // Register and expose app properties so users can edit them via
        // Edit > Preferences > Properties > "cytoscapemcp" in Cytoscape.
        PropsReader propsReader = new PropsReader("cytoscapemcp", "cytoscapemcp.props");
        Properties propsServiceProps = new Properties();
        propsServiceProps.setProperty("cyPropertyName", "cytoscapemcp.props");
        registerAllServices(bundleContext, propsReader, propsServiceProps);

        @SuppressWarnings("unchecked")
        CyProperty<Properties> cyProperties =
                getService(bundleContext, CyProperty.class, "(cyPropertyName=cytoscapemcp.props)");

        // Retrieve Cytoscape services needed by MCP tools.
        CyApplicationManager appManager = getService(bundleContext, CyApplicationManager.class);
        CyNetworkManager networkManager = getService(bundleContext, CyNetworkManager.class);
        CyNetworkViewManager viewManager = getService(bundleContext, CyNetworkViewManager.class);
        CySwingApplication cySwingApp = getService(bundleContext, CySwingApplication.class);

        @SuppressWarnings("unchecked")
        TaskManager<?, ?> taskManager = getService(bundleContext, TaskManager.class);

        InputStreamTaskFactory cxReaderFactory =
                getService(
                        bundleContext,
                        InputStreamTaskFactory.class,
                        "(id=cytoscapeCxNetworkReaderFactory)");

        // Visual mapping services (for styling tools).
        VisualMappingManager vmmManager = getService(bundleContext, VisualMappingManager.class);
        RenderingEngineManager renderingEngineManager =
                getService(bundleContext, RenderingEngineManager.class);
        VisualMappingFunctionFactory continuousMappingFactory =
                getService(
                        bundleContext,
                        VisualMappingFunctionFactory.class,
                        "(mapping.type=continuous)");
        VisualMappingFunctionFactory discreteMappingFactory =
                getService(
                        bundleContext,
                        VisualMappingFunctionFactory.class,
                        "(mapping.type=discrete)");
        VisualMappingFunctionFactory passthroughMappingFactory =
                getService(
                        bundleContext,
                        VisualMappingFunctionFactory.class,
                        "(mapping.type=passthrough)");

        // Layout services.
        CyLayoutAlgorithmManager layoutManager =
                getService(bundleContext, CyLayoutAlgorithmManager.class);

        // File loading — use CyNetworkReaderManager for format-auto-detection.
        // CyNetworkReaderManager.getReader(URI, name) returns the right InputStreamTaskFactory
        // for each format (SIF, XGMML, GraphML, CX, etc.), mirroring how LoadNetworkFileTask
        // works internally in Cytoscape desktop.
        org.cytoscape.io.read.CyNetworkReaderManager networkReaderManager =
                getService(bundleContext, org.cytoscape.io.read.CyNetworkReaderManager.class);

        // Network factory (for creating networks from tabular data).
        CyNetworkFactory networkFactory = getService(bundleContext, CyNetworkFactory.class);

        // Table services (for importing tabular data into Cytoscape tables).
        CyTableFactory tableFactory = getService(bundleContext, CyTableFactory.class);
        CyTableManager tableManager = getService(bundleContext, CyTableManager.class);

        // View creation and synchronous task execution.
        CyNetworkViewFactory networkViewFactory =
                getService(bundleContext, CyNetworkViewFactory.class);
        @SuppressWarnings("unchecked")
        SynchronousTaskManager<?> syncTaskManager =
                getService(bundleContext, SynchronousTaskManager.class);

        // Command executor for invoking commands registered by other apps (e.g. analyzer).
        CommandExecutorTaskFactory commandExecutorTaskFactory =
                getService(bundleContext, CommandExecutorTaskFactory.class);

        // Visual style factory (for creating new styles by cloning).
        VisualStyleFactory visualStyleFactory = getService(bundleContext, VisualStyleFactory.class);

        // Palette provider manager (for auto-generating color mappings).
        PaletteProviderManager paletteProviderManager =
                getService(bundleContext, PaletteProviderManager.class);

        // Gateway services — AvailableCommands registry + Lucene command index.
        AvailableCommands availableCommands = getService(bundleContext, AvailableCommands.class);
        try {
            commandService = new CommandService();
        } catch (Exception e) {
            LOGGER.error(
                    "Failed to initialize CommandService (Lucene index); gateway tools"
                            + " will return errors",
                    e);
            commandService = null;
        }
        if (availableCommands != null && commandService != null) {
            commandETLService =
                    new CommandETLService(
                            availableCommands,
                            commandService,
                            networkFactory,
                            appManager,
                            networkManager,
                            networkViewFactory);
        }

        startMcpServer(
                cyProperties,
                appManager,
                networkManager,
                viewManager,
                taskManager,
                cxReaderFactory,
                vmmManager,
                renderingEngineManager,
                continuousMappingFactory,
                discreteMappingFactory,
                passthroughMappingFactory,
                layoutManager,
                networkReaderManager,
                networkFactory,
                networkViewFactory,
                syncTaskManager,
                commandExecutorTaskFactory,
                visualStyleFactory,
                paletteProviderManager,
                availableCommands,
                commandService,
                tableFactory,
                tableManager,
                this::activateCommandIndex);

        // Read the CyREST port for display in the status panel.
        @SuppressWarnings("unchecked")
        CyProperty<Properties> cyRestProps =
                getService(bundleContext, CyProperty.class, "(cyPropertyName=cytoscape3.props)");
        int cyRestPort = 1234;
        if (cyRestProps != null) {
            try {
                cyRestPort =
                        Integer.parseInt(
                                cyRestProps
                                        .getProperties()
                                        .getProperty("rest.port", "1234")
                                        .trim());
            } catch (NumberFormatException e) {
                LOGGER.warn("Could not parse rest.port; defaulting to 1234", e);
            }
        }

        // Add the MCP toolbar button to the status bar on the Swing EDT.
        // The panel is created synchronously here so mcpStatusPanel is set before invokeLater
        // returns — this avoids a race where shutDown() could be called before the EDT task runs.
        final CySwingApplication finalSwingApp = cySwingApp;
        McpStatusPanel panel = new McpStatusPanel(cyRestPort);
        mcpStatusPanel = panel;
        SwingUtilities.invokeLater(
                () -> {
                    JToolBar toolbar = finalSwingApp.getStatusToolBar();
                    if (toolbar != null) {
                        boolean injected = injectIntoStatusBar(toolbar, panel);
                        if (!injected) {
                            // Fallback: prepend to statusToolBar directly
                            toolbar.add(panel, 0);
                            toolbar.revalidate();
                            toolbar.repaint();
                        }
                        LOGGER.info(
                                "MCP toolbar button added to status bar (injected={})", injected);
                    } else {
                        LOGGER.warn(
                                "MCP toolbar button: could not locate status toolbar in Cytoscape"
                                        + " UI");
                    }
                });
    }

    /**
     * Builds the gateway command index on its first read, then starts keeping it fresh. Invoked by
     * {@code CommandGatewaySearchTool} — the only reader of the index — and by nothing else.
     *
     * <p>This is deliberately the sole trigger. Scanning calls {@code
     * AvailableCommands.getArguments()}, which registers a {@code
     * cy:command_documentation_generation} scaffold network in CyNetworkManager (either ours, or
     * one AvailableCommandsImpl creates per command). Doing that during Cytoscape startup makes
     * {@code CytoscapeDesktop.handleEvent(AppsFinishedStartingEvent)} see a non-empty network set
     * and skip {@code showStarterPanel()} — and because {@code isStarterPanelVisible()} reports
     * true for a panel that was never added to its container, the View menu toggle can then never
     * bring it back. Building on first read means nothing happens until an MCP client actually
     * searches, which is necessarily after startup. See cytoscape-desktop-mcp#15.
     *
     * <p>The BundleListener is registered here rather than at init for the same reason: its job is
     * to refresh an index that exists, so it comes into being when the index does. Registration is
     * once-only; rebuilding after a failed first scan is handled by {@code ensureFirstIndex}.
     */
    void activateCommandIndex() {
        CommandETLService etl = commandETLService;
        if (etl == null) {
            LOGGER.warn("Command index unavailable — CommandETLService was not initialized");
            return;
        }
        if (commandIndexActivated.compareAndSet(false, true)) {
            LOGGER.info("First command index read — registering BundleListener for push ETL");
            bundleContext.addBundleListener(
                    event -> {
                        int type = event.getType();
                        if (type == BundleEvent.STARTED || type == BundleEvent.STOPPED) {
                            etl.scheduleScan();
                        }
                    });
        }
        try {
            // Serve whatever is indexed rather than failing the MCP call if this times out.
            if (!etl.ensureFirstIndex(INDEX_BUILD_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn(
                        "Command index not ready after {}s — serving partial index",
                        INDEX_BUILD_TIMEOUT_SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void startMcpServer(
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
            org.cytoscape.io.read.CyNetworkReaderManager networkReaderManager,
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

        HttpServletStreamableServerTransportProvider transport = McpServletTransport.create();

        // Build the MCP server. Version is read from the OSGi bundle manifest
        // at runtime so it stays in sync with the Gradle build version automatically.
        String bundleVersion = bundleContext.getBundle().getVersion().toString();
        LOGGER.info("Building MCP sync server (bundle version {})...", bundleVersion);
        mcpServer =
                McpServerFactory.create(
                        transport,
                        new ObjectMapper(),
                        bundleVersion,
                        cyProperties,
                        appManager,
                        networkManager,
                        viewManager,
                        taskManager,
                        cxReaderFactory,
                        vmmManager,
                        renderingEngineManager,
                        continuousMappingFactory,
                        discreteMappingFactory,
                        passthroughMappingFactory,
                        layoutManager,
                        networkReaderManager,
                        networkFactory,
                        networkViewFactory,
                        syncTaskManager,
                        commandExecutorTaskFactory,
                        visualStyleFactory,
                        paletteProviderManager,
                        availableCommands,
                        commandService,
                        tableFactory,
                        tableManager,
                        ensureCommandIndexed);
        LOGGER.info("MCP sync server built");

        CyEventHelper eventHelper = getService(bundleContext, CyEventHelper.class);
        McpServletPublisher publisher =
                new McpServletPublisher(bundleContext, new McpServletFilter(eventHelper));
        publisher.publish(transport);
        servletPublisher = publisher;

        // CyREST finds the @Path annotation on this service and serves /mcp/health and
        // /mcp/manifest from its own Jersey servlet.
        McpEndpoint mcpEndpoint = new McpEndpoint(publisher::isPublished);
        registerService(bundleContext, mcpEndpoint, McpEndpoint.class, new Properties());
        LOGGER.info("MCP server available at /mcp (version {})", bundleVersion);
    }

    /**
     * Injects {@code mcpPanel} into Cytoscape's status bar by rebuilding the parent JPanel's
     * GroupLayout. Based on {@code CytoscapeDesktop.setupStatusPanel()}, the original layout is:
     *
     * <pre>[jobStatusPanel] [taskStatusPanel] [statusToolBar] [memStatusPanel]</pre>
     *
     * We place McpStatusPanel first so the result is:
     *
     * <pre>
     * [MCP] [jobStatusPanel] [taskStatusPanel(expands)] [statusToolBar(expands)] [memStatusPanel]
     * </pre>
     *
     * taskStatusPanel keeps {@code Short.MAX_VALUE} so the task title label can expand freely.
     *
     * @return true if injection succeeded; false if the structure was unexpected (caller should
     *     fall back to appending to statusToolBar).
     */
    private boolean injectIntoStatusBar(JToolBar statusToolBar, McpStatusPanel mcpPanel) {
        Container parent = statusToolBar.getParent();
        if (parent == null) {
            LOGGER.warn("statusToolBar has no parent container");
            return false;
        }
        if (!(parent.getLayout() instanceof GroupLayout)) {
            LOGGER.warn(
                    "Parent layout is not GroupLayout ({}); cannot inject",
                    parent.getLayout().getClass().getSimpleName());
            return false;
        }

        Component[] comps = parent.getComponents();
        LOGGER.info("Status bar parent has {} components:", comps.length);
        int toolbarIdx = -1;
        for (int i = 0; i < comps.length; i++) {
            LOGGER.info(
                    "  ["
                            + i
                            + "]: "
                            + comps[i].getClass().getSimpleName()
                            + " pref="
                            + comps[i].getPreferredSize());
            if (comps[i] == statusToolBar) toolbarIdx = i;
        }

        if (toolbarIdx < 1) {
            LOGGER.warn("statusToolBar found at unexpected index {}; cannot inject", toolbarIdx);
            return false;
        }

        // Add our button to the parent container before setting up the new layout.
        parent.add(mcpPanel);

        // Rebuild the GroupLayout with MCP first, preserving all original size constraints.
        // Original constraints from CytoscapeDesktop.setupStatusPanel():
        //   jobStatusPanel  : PREFERRED_SIZE, DEFAULT_SIZE, PREFERRED_SIZE
        //   taskStatusPanel : DEFAULT_SIZE,   DEFAULT_SIZE, Short.MAX_VALUE  ← must keep MAX to
        // avoid clipping title
        //   statusToolBar   : DEFAULT_SIZE,   DEFAULT_SIZE, Short.MAX_VALUE
        //   memStatusPanel  : PREFERRED_SIZE, DEFAULT_SIZE, PREFERRED_SIZE
        GroupLayout layout = new GroupLayout(parent);
        layout.setAutoCreateContainerGaps(false);
        layout.setAutoCreateGaps(false);
        parent.setLayout(layout);

        boolean isWin = UIManager.getLookAndFeel().getClass().getName().contains("Windows");
        int vGap = isWin ? 5 : 0;

        // comps[0..toolbarIdx-2] = fixed components before taskPanel (e.g. jobStatusPanel)
        // comps[toolbarIdx-1]    = taskStatusPanel
        // comps[toolbarIdx]      = statusToolBar  (= the JToolBar we were given)
        // comps[toolbarIdx+1..]  = fixed components after toolBar (e.g. memStatusPanel)
        Component taskPanel = comps[toolbarIdx - 1];

        GroupLayout.SequentialGroup hGroup = layout.createSequentialGroup().addContainerGap();
        GroupLayout.ParallelGroup vGroup = layout.createParallelGroup(Alignment.CENTER, true);

        // MCP first — fixed (preferred) width.
        hGroup.addComponent(
                mcpPanel,
                GroupLayout.PREFERRED_SIZE,
                GroupLayout.DEFAULT_SIZE,
                GroupLayout.PREFERRED_SIZE);
        hGroup.addPreferredGap(ComponentPlacement.RELATED);
        vGroup.addComponent(
                mcpPanel, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);

        // Fixed components before taskPanel (e.g. jobStatusPanel).
        for (int i = 0; i < toolbarIdx - 1; i++) {
            hGroup.addComponent(
                    comps[i],
                    GroupLayout.PREFERRED_SIZE,
                    GroupLayout.DEFAULT_SIZE,
                    GroupLayout.PREFERRED_SIZE);
            hGroup.addPreferredGap(ComponentPlacement.RELATED);
            vGroup.addComponent(
                    comps[i], GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);
        }

        // taskStatusPanel: Short.MAX_VALUE so the internal task title label can expand freely.
        hGroup.addComponent(
                taskPanel, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);
        hGroup.addPreferredGap(ComponentPlacement.UNRELATED);
        vGroup.addComponent(
                taskPanel, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);

        // statusToolBar: Short.MAX_VALUE (originally expanding, currently empty).
        hGroup.addComponent(
                statusToolBar, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);
        vGroup.addComponent(
                statusToolBar,
                GroupLayout.PREFERRED_SIZE,
                GroupLayout.DEFAULT_SIZE,
                GroupLayout.PREFERRED_SIZE);

        // Fixed components after statusToolBar (e.g. memStatusPanel).
        for (int i = toolbarIdx + 1; i < comps.length; i++) {
            hGroup.addPreferredGap(ComponentPlacement.UNRELATED);
            hGroup.addComponent(
                    comps[i],
                    GroupLayout.PREFERRED_SIZE,
                    GroupLayout.DEFAULT_SIZE,
                    GroupLayout.PREFERRED_SIZE);
            vGroup.addComponent(
                    comps[i], GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE);
        }

        hGroup.addContainerGap();
        layout.setHorizontalGroup(hGroup);
        layout.setVerticalGroup(
                layout.createSequentialGroup().addGap(vGap).addGroup(vGroup).addGap(vGap));

        parent.revalidate();
        parent.repaint();
        LOGGER.info(
                "MCP panel injected into status bar GroupLayout at position 0 (toolbarIdx={})",
                toolbarIdx);
        return true;
    }

    private void stopServers() {
        if (commandETLService != null) {
            commandETLService.shutdown();
            try {
                commandETLService.awaitIdle(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (commandService != null) {
            commandService.close();
        }
        // Close the SDK server first: it ends every open session and stream through the
        // transport. Withdrawing the servlet then takes /mcp off the HTTP port.
        if (mcpServer != null) {
            try {
                mcpServer.close();
                LOGGER.info("MCP server stopped");
            } catch (Exception e) {
                LOGGER.warn("Error stopping MCP server", e);
            }
        }
        if (servletPublisher != null) {
            servletPublisher.withdraw();
            LOGGER.info("MCP servlet withdrawn");
        }
    }
}
