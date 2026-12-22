package edu.ucsd.idekerlab.cytoscapemcp;

import java.util.Dictionary;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.Filter;
import jakarta.servlet.Servlet;

public class McpServletPublisherTest {

    @Mock private BundleContext bundleContext;
    @Mock private Servlet servlet;
    @Mock private Filter filter;
    @Mock private ServiceRegistration<Servlet> servletRegistration;
    @Mock private ServiceRegistration<Filter> filterRegistration;
    @Captor private ArgumentCaptor<Dictionary<String, Object>> servletProps;
    @Captor private ArgumentCaptor<Dictionary<String, Object>> filterProps;

    private McpServletPublisher publisher;

    @Before
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        when(bundleContext.registerService(
                        eq(Servlet.class), any(Servlet.class), servletProps.capture()))
                .thenReturn(servletRegistration);
        when(bundleContext.registerService(eq(Filter.class), same(filter), filterProps.capture()))
                .thenReturn(filterRegistration);
        publisher = new McpServletPublisher(bundleContext, filter);
    }

    @Test
    public void publish_registersAnAsyncServletAtExactlyMcp() {
        publisher.publish(servlet);

        verify(bundleContext).registerService(eq(Servlet.class), eq(servlet), any());
        Dictionary<String, Object> props = servletProps.getValue();
        assertEquals("/mcp", props.get("osgi.http.whiteboard.servlet.pattern"));
        assertEquals("true", props.get("osgi.http.whiteboard.servlet.asyncSupported"));
    }

    @Test
    public void publish_registersAnAsyncFilterOnTheSamePath() {
        publisher.publish(servlet);

        Dictionary<String, Object> props = filterProps.getValue();
        assertEquals("/mcp", props.get("osgi.http.whiteboard.filter.pattern"));
        assertEquals("true", props.get("osgi.http.whiteboard.filter.asyncSupported"));
    }

    @Test
    public void withdraw_removesTheServletBeforeItsFilter() {
        publisher.publish(servlet);
        assertTrue(publisher.isPublished());

        publisher.withdraw();

        assertFalse(publisher.isPublished());
        InOrder order = inOrder(servletRegistration, filterRegistration);
        order.verify(servletRegistration).unregister();
        order.verify(filterRegistration).unregister();
    }

    @Test
    public void withdraw_twice_unregistersOnce() {
        publisher.publish(servlet);
        publisher.withdraw();
        publisher.withdraw();

        verify(servletRegistration, times(1)).unregister();
    }

    @Test
    public void withdraw_afterTheFrameworkUnregistered_stillRemovesTheFilter() {
        doThrow(new IllegalStateException("already unregistered"))
                .when(servletRegistration)
                .unregister();
        publisher.publish(servlet);

        publisher.withdraw();

        verify(filterRegistration).unregister();
    }
}
