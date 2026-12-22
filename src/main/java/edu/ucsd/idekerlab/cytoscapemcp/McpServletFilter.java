package edu.ucsd.idekerlab.cytoscapemcp;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import org.cytoscape.event.CyEventHelper;

import io.modelcontextprotocol.spec.HttpHeaders;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * Adapts the MCP SDK servlet to what clients of this app rely on.
 *
 * <ul>
 *   <li><b>Pending events.</b> The desktop delivers some model events in batches on a timer. CyREST
 *       delivers them before each REST request, so that a call sees the result of the one before
 *       it. Requests to the servlet bypass that Jersey filter.
 *   <li><b>Cross-origin headers.</b> CyREST adds these in a Jersey filter, which requests to the
 *       servlet bypass.
 *   <li><b>Reconnecting.</b> A client that reconnects sends {@code Last-Event-ID} to ask for missed
 *       events. The SDK keeps no history, and answers with a stream that receives nothing. Hiding
 *       the header makes the SDK open an ordinary listening stream.
 *   <li><b>Prompt headers.</b> The SDK sends the headers of a stream with its first event. A client
 *       that opens a quiet stream would wait for an answer, so they are sent when it opens.
 *   <li><b>Event ids.</b> The SDK writes the session id as the event id of a message that has none.
 *       An event id has to be unique, so that line is dropped.
 * </ul>
 */
final class McpServletFilter implements Filter {

    private final CyEventHelper eventHelper;

    McpServletFilter(CyEventHelper eventHelper) {
        this.eventHelper = eventHelper;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;

        eventHelper.flushPayloadEvents();

        // Same values as CyREST's CORSFilter.
        httpResponse.setHeader("Access-Control-Allow-Origin", "*");
        httpResponse.setHeader(
                "Access-Control-Allow-Headers", "origin, content-type, accept, authorization");
        httpResponse.setHeader("Access-Control-Allow-Credentials", "true");
        httpResponse.setHeader(
                "Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS, HEAD");

        chain.doFilter(
                new StreamRequest(httpRequest, httpResponse),
                new UniqueEventIdResponse(
                        httpResponse, httpRequest.getHeader(HttpHeaders.MCP_SESSION_ID)));
    }

    /** Hides {@code Last-Event-ID}, and sends the response headers when a stream opens. */
    private static final class StreamRequest extends HttpServletRequestWrapper {

        private final HttpServletResponse response;

        StreamRequest(HttpServletRequest request, HttpServletResponse response) {
            super(request);
            this.response = response;
        }

        /**
         * The SDK calls this once the headers are set and before any event is written, so the flush
         * has the response to itself.
         */
        @Override
        public AsyncContext startAsync() {
            AsyncContext context = super.startAsync();
            try {
                response.flushBuffer();
            } catch (IOException e) {
                context.complete();
                throw new IllegalStateException("Client disconnected", e);
            }
            return context;
        }

        @Override
        public String getHeader(String name) {
            return isHidden(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isHidden(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames());
            names.removeIf(StreamRequest::isHidden);
            return Collections.enumeration(names);
        }

        private static boolean isHidden(String name) {
            return HttpHeaders.LAST_EVENT_ID.equalsIgnoreCase(name);
        }
    }

    /** A response that drops event id lines holding the session id. */
    private static final class UniqueEventIdResponse extends HttpServletResponseWrapper {

        private final String sessionIdLine;
        private PrintWriter writer;

        UniqueEventIdResponse(HttpServletResponse response, String sessionId) {
            super(response);
            this.sessionIdLine = "id: " + sessionId + "\n";
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (writer == null) {
                writer =
                        new PrintWriter(super.getWriter()) {
                            @Override
                            public void write(String text) {
                                if (!text.equals(sessionIdLine)) {
                                    super.write(text);
                                }
                            }
                        };
            }
            return writer;
        }
    }
}
