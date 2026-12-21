package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.io.IOException;
import java.util.Collection;
import java.util.Map;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import jakarta.servlet.Servlet;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Lets the test outside the container act on the app inside it.
 *
 * <ul>
 *   <li>{@code POST /test/notify?session=…&method=…} makes the server notify one session.
 *   <li>{@code POST /test/stop} stops the app's bundle.
 * </ul>
 */
class ControlServlet extends HttpServlet {

    private static final String APP = "edu.ucsd.idekerlab.cytoscapemcp";

    private final transient BundleContext context;

    ControlServlet(BundleContext context) {
        this.context = context;
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        try {
            switch (request.getPathInfo()) {
                case "/notify" ->
                        notifySession(
                                request.getParameter("session"), request.getParameter("method"));
                case "/stop" -> app().stop();
                default -> response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            }
        } catch (Exception e) {
            throw new ServletException(e);
        }
    }

    /** Reflection, because the SDK's classes are private to the app's bundle. */
    private void notifySession(String session, String method) throws Exception {
        Collection<ServiceReference<Servlet>> references =
                context.getServiceReferences(
                        Servlet.class, "(osgi.http.whiteboard.servlet.name=cytoscape-mcp)");
        Servlet transport = context.getService(references.iterator().next());
        Object pending =
                transport
                        .getClass()
                        .getMethod("notifyClient", String.class, String.class, Object.class)
                        .invoke(transport, session, method, Map.of());
        pending.getClass().getMethod("block").invoke(pending);
    }

    private Bundle app() {
        for (Bundle bundle : context.getBundles()) {
            if (APP.equals(bundle.getSymbolicName())) {
                return bundle;
            }
        }
        throw new IllegalStateException(APP + " is not installed");
    }
}
