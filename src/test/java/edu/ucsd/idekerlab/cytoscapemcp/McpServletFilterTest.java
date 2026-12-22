package edu.ucsd.idekerlab.cytoscapemcp;

import org.junit.Test;
import org.mockito.InOrder;

import org.cytoscape.event.CyEventHelper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public class McpServletFilterTest {

    @Test
    public void doFilter_deliversPendingEventsBeforeTheRequestReachesTheServlet() throws Exception {
        CyEventHelper eventHelper = mock(CyEventHelper.class);
        FilterChain chain = mock(FilterChain.class);

        new McpServletFilter(eventHelper)
                .doFilter(mock(HttpServletRequest.class), mock(HttpServletResponse.class), chain);

        InOrder order = inOrder(eventHelper, chain);
        order.verify(eventHelper).flushPayloadEvents();
        order.verify(chain).doFilter(any(), any());
    }
}
