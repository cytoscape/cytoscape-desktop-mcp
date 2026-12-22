package edu.ucsd.idekerlab.cytoscapemcp;

import java.util.Dictionary;
import java.util.Hashtable;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Filter;
import jakarta.servlet.Servlet;

/**
 * Publishes the MCP servlet on CyREST's HTTP port through the OSGi HTTP Whiteboard.
 *
 * <p>CyREST publishes its own servlet the same way at {@code /*}. The exact path {@code /mcp} is
 * more specific, so it wins, and every other path, {@code /mcp/health} included, still reaches
 * CyREST.
 */
final class McpServletPublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpServletPublisher.class);

    private static final String SERVLET = "osgi.http.whiteboard.servlet.";
    private static final String FILTER = "osgi.http.whiteboard.filter.";

    private final BundleContext bundleContext;
    private final Filter filter;
    private ServiceRegistration<Filter> filterRegistration;
    private ServiceRegistration<Servlet> servletRegistration;

    McpServletPublisher(BundleContext bundleContext, Filter filter) {
        this.bundleContext = bundleContext;
        this.filter = filter;
    }

    synchronized void publish(Servlet servlet) {
        Dictionary<String, Object> filterProps = new Hashtable<>();
        filterProps.put(FILTER + "name", "cytoscape-mcp-filter");
        filterProps.put(FILTER + "pattern", McpServletTransport.ENDPOINT);
        filterProps.put(FILTER + "asyncSupported", "true");
        filterRegistration = bundleContext.registerService(Filter.class, filter, filterProps);

        Dictionary<String, Object> servletProps = new Hashtable<>();
        servletProps.put(SERVLET + "name", "cytoscape-mcp");
        servletProps.put(SERVLET + "pattern", McpServletTransport.ENDPOINT);
        servletProps.put(SERVLET + "asyncSupported", "true");
        servletRegistration = bundleContext.registerService(Servlet.class, servlet, servletProps);
        LOGGER.info("MCP servlet published at {}", McpServletTransport.ENDPOINT);
    }

    synchronized boolean isPublished() {
        return servletRegistration != null;
    }

    /** Withdraws the servlet, then the filter. Safe to call more than once. */
    synchronized void withdraw() {
        unregister(servletRegistration);
        servletRegistration = null;
        unregister(filterRegistration);
        filterRegistration = null;
    }

    private static void unregister(ServiceRegistration<?> registration) {
        if (registration == null) {
            return;
        }
        try {
            registration.unregister();
        } catch (IllegalStateException e) {
            LOGGER.debug("Service already unregistered", e);
        }
    }
}
