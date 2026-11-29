package com.safori.api.common.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 응답에 X-Trace-Id 를 붙인다. 클라이언트가 이 값을 주면 Grafana 에서 그 요청의 트레이스·로그를 바로 찾는다.
 *
 * <p>trace_id 요청 속성은 OTel agent 가 넣는다(OTEL_INSTRUMENTATION_SERVLET_EXPERIMENTAL_ADD_TRACE_ID_REQUEST_ATTRIBUTE).
 * 보안 필터보다 먼저 돌아 401/403 응답에도 붙는다. agent 가 없으면(로컬·테스트) 아무것도 하지 않는다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdResponseFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (request.getAttribute("trace_id") instanceof String traceId) {
            response.setHeader(HEADER, traceId);
        }
        filterChain.doFilter(request, response);
    }
}
