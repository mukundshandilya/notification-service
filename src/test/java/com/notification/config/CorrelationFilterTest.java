package com.notification.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.ServletException;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CorrelationFilterTest {

    private final CorrelationFilter filter = new CorrelationFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void acceptsValidRequestIdAndPropagatesIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.addHeader("requestId", "trace-123");
        AtomicReference<String> observedMdcValue = new AtomicReference<>();

        filter.doFilter(request, response, (servletRequest, servletResponse) ->
                observedMdcValue.set(MDC.get("requestId")));

        assertThat(observedMdcValue).hasValue("trace-123");
        assertThat(request.getAttribute("requestId")).isEqualTo("trace-123");
        assertThat(response.getHeader("requestId")).isEqualTo("trace-123");
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void propagatesValidTraceparentAndClearsItAfterRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        request.addHeader("traceparent", traceparent);
        AtomicReference<String> observedTraceparent = new AtomicReference<>();

        filter.doFilter(request, response, (servletRequest, servletResponse) ->
                observedTraceparent.set(MDC.get("traceparent")));

        assertThat(observedTraceparent).hasValue(traceparent);
        assertThat(MDC.get("traceparent")).isNull();
    }

    @Test
    void ignoresInvalidTraceparent() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.addHeader("traceparent", "not-a-valid-traceparent");
        AtomicReference<String> observedTraceparent = new AtomicReference<>();

        filter.doFilter(request, response, (servletRequest, servletResponse) ->
                observedTraceparent.set(MDC.get("traceparent")));

        assertThat(observedTraceparent.get()).isNull();
    }

    @Test
    void generatesRequestIdWhenHeaderIsMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (servletRequest, servletResponse) -> { });

        String generatedId = response.getHeader("requestId");
        assertThat(UUID.fromString(generatedId)).isNotNull();
        assertThat(request.getAttribute("requestId")).isEqualTo(generatedId);
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void replacesInvalidOrOversizedRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.addHeader("requestId", "invalid value with spaces");

        filter.doFilter(request, response, (servletRequest, servletResponse) -> { });

        String generatedId = response.getHeader("requestId");
        assertThat(generatedId).isNotEqualTo("invalid value with spaces");
        assertThat(UUID.fromString(generatedId)).isNotNull();
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void clearsMdcWhenDownstreamFilterThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.addHeader("requestId", "trace-456");

        assertThatThrownBy(() -> filter.doFilter(request, response,
                (servletRequest, servletResponse) -> {
                    assertThat(MDC.get("requestId")).isEqualTo("trace-456");
                    throw new ServletException("downstream failure");
                }))
                .isInstanceOf(ServletException.class)
                .hasMessage("downstream failure");

        assertThat(MDC.get("requestId")).isNull();
    }
}
