package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.internal.RuntimeDelegateImpl;
import org.glassfish.jersey.servlet.ServletContainer;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.util.tracker.ServiceTracker;

import org.cytoscape.app.event.AppsFinishedStartingEvent;
import org.cytoscape.app.event.AppsFinishedStartingListener;
import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.application.swing.CySwingApplication;
import org.cytoscape.command.AvailableCommands;
import org.cytoscape.command.CommandExecutorTaskFactory;
import org.cytoscape.event.CyEventHelper;
import org.cytoscape.io.read.CyNetworkReaderManager;
import org.cytoscape.io.read.InputStreamTaskFactory;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyTableFactory;
import org.cytoscape.model.CyTableManager;
import org.cytoscape.property.CyProperty;
import org.cytoscape.property.SimpleCyProperty;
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

import jakarta.servlet.Servlet;
import jakarta.ws.rs.ext.RuntimeDelegate;

/**
 * Stands in for the Cytoscape desktop, so the app's own activator can start in a bare container.
 *
 * <p>It registers an inert version of each desktop service the app looks up, announces that all
 * apps have started, and publishes REST resources through a Jersey servlet at {@code /*}, which is
 * how CyREST 4 publishes them.
 */
public class StandInActivator implements BundleActivator {

    private static final List<Class<?>> DESKTOP_SERVICES =
            List.of(
                    AvailableCommands.class,
                    CommandExecutorTaskFactory.class,
                    CyApplicationManager.class,
                    CyEventHelper.class,
                    CyLayoutAlgorithmManager.class,
                    CyNetworkFactory.class,
                    CyNetworkManager.class,
                    CyNetworkReaderManager.class,
                    CyNetworkViewFactory.class,
                    CyNetworkViewManager.class,
                    CySwingApplication.class,
                    CyTableFactory.class,
                    CyTableManager.class,
                    PaletteProviderManager.class,
                    RenderingEngineManager.class,
                    SynchronousTaskManager.class,
                    TaskManager.class,
                    VisualMappingManager.class,
                    VisualStyleFactory.class);

    private ServiceRegistration<Servlet> rest;

    @Override
    public void start(BundleContext context) {
        for (Class<?> service : DESKTOP_SERVICES) {
            register(context, service, Map.of());
        }
        for (String type : List.of("continuous", "discrete", "passthrough")) {
            register(context, VisualMappingFunctionFactory.class, Map.of("mapping.type", type));
        }
        register(
                context,
                InputStreamTaskFactory.class,
                Map.of("id", "cytoscapeCxNetworkReaderFactory"));
        context.registerService(
                CyProperty.class,
                new SimpleCyProperty<>(
                        "cytoscape3",
                        new Properties(),
                        Properties.class,
                        CyProperty.SavePolicy.DO_NOT_SAVE),
                properties(Map.of("cyPropertyName", "cytoscape3.props")));

        RuntimeDelegate.setInstance(new RuntimeDelegateImpl());
        publishRest(context, new ResourceConfig());
        trackMcpEndpoint(context);
        context.registerService(
                Servlet.class,
                new ControlServlet(context),
                properties(Map.of("osgi.http.whiteboard.servlet.pattern", "/test/*")));

        announceAppsStarted(context);
    }

    @Override
    public void stop(BundleContext context) {
        // The framework unregisters this bundle's services.
    }

    /** Fires the event the app waits for as soon as the app registers its listener. */
    private void announceAppsStarted(BundleContext context) {
        new ServiceTracker<AppsFinishedStartingListener, AppsFinishedStartingListener>(
                context, AppsFinishedStartingListener.class, null) {
            @Override
            public AppsFinishedStartingListener addingService(
                    ServiceReference<AppsFinishedStartingListener> reference) {
                AppsFinishedStartingListener listener = super.addingService(reference);
                listener.handleEvent(new AppsFinishedStartingEvent(StandInActivator.this));
                return listener;
            }
        }.open();
    }

    /** Serves the app's REST resource, as CyREST does for every resource an app registers. */
    private void trackMcpEndpoint(BundleContext context) {
        new ServiceTracker<Object, Object>(
                context, "edu.ucsd.idekerlab.cytoscapemcp.McpEndpoint", null) {
            @Override
            public Object addingService(ServiceReference<Object> reference) {
                Object resource = super.addingService(reference);
                publishRest(context, new ResourceConfig().register(resource));
                return resource;
            }
        }.open();
    }

    private synchronized void publishRest(BundleContext context, ResourceConfig resources) {
        if (rest != null) {
            rest.unregister();
        }
        rest =
                context.registerService(
                        Servlet.class,
                        new ServletContainer(resources),
                        properties(
                                Map.of(
                                        "osgi.http.whiteboard.servlet.pattern", "/*",
                                        "osgi.http.whiteboard.servlet.name", "cytoscape-rest",
                                        "osgi.http.whiteboard.servlet.asyncSupported", "true")));
    }

    private static void register(
            BundleContext context, Class<?> service, Map<String, Object> props) {
        context.registerService(service.getName(), inert(service), properties(props));
    }

    /** An implementation whose methods do nothing and return an empty value. */
    private static Object inert(Class<?> service) {
        return Proxy.newProxyInstance(
                service.getClassLoader(),
                new Class<?>[] {service},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "inert " + service.getSimpleName();
                            default -> empty(method.getReturnType());
                        });
    }

    private static Object empty(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == Set.class) {
            return Set.of();
        }
        if (type == List.class || type == Collection.class) {
            return List.of();
        }
        return null;
    }

    private static Dictionary<String, Object> properties(Map<String, Object> props) {
        return new Hashtable<>(props);
    }
}
