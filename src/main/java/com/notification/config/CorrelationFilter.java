package com.notification.config;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationFilter implements Filter {

    public static final String REQUEST_ID = "requestId";
    static final String TRACEPARENT = "traceparent";
    private static final int MAX_REQUEST_ID_LENGTH = 64;
    private static final Pattern VALID_REQUEST_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern VALID_TRACEPARENT =
            Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})");
    private static final Logger log = LoggerFactory.getLogger(CorrelationFilter.class);

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
            FilterChain chain) throws IOException, ServletException {

        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;

        String suppliedRequestId = httpRequest.getHeader(REQUEST_ID);
        String requestId = isValidRequestId(suppliedRequestId)
                ? suppliedRequestId
                : UUID.randomUUID().toString();

        if (suppliedRequestId != null && !isValidRequestId(suppliedRequestId)) {
            log.warn("Invalid requestId header received; generated a new correlation ID");
        }

        String suppliedTraceparent = httpRequest.getHeader(TRACEPARENT);
        if (isValidTraceparent(suppliedTraceparent)) {
            MDC.put(TRACEPARENT, suppliedTraceparent);
        }

        MDC.put(REQUEST_ID, requestId);
        httpResponse.setHeader(REQUEST_ID, requestId);
        httpRequest.setAttribute(REQUEST_ID, requestId);

        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException exception) {
            log.error("Request processing failed", exception);
            throw exception;
        } finally {
            MDC.remove(REQUEST_ID);
            MDC.remove(TRACEPARENT);
        }
    }

    static boolean isValidRequestId(String requestId) {
        return requestId != null
                && requestId.length() <= MAX_REQUEST_ID_LENGTH
                && VALID_REQUEST_ID.matcher(requestId).matches();
    }

    static boolean isValidTraceparent(String traceparent) {
        if (traceparent == null) {
            return false;
        }
        Matcher matcher = VALID_TRACEPARENT.matcher(traceparent);
        return matcher.matches()
                && !matcher.group(1).chars().allMatch(character -> character == '0')
                && !matcher.group(2).chars().allMatch(character -> character == '0');
    }
}
