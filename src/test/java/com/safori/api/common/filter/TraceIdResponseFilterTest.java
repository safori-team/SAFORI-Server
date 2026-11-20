package com.safori.api.common.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class TraceIdResponseFilterTest {

    private final TraceIdResponseFilter filter = new TraceIdResponseFilter();

    @Test
    void agent가_넣은_trace_id를_응답_헤더로_내보낸다() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("trace_id", "cc4973d89c9dbfd3b2883882a1a588e8");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getHeader(TraceIdResponseFilter.HEADER)).isEqualTo("cc4973d89c9dbfd3b2883882a1a588e8");
    }

    @Test
    void agent가_없으면_헤더를_붙이지_않는다() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest(), response, new MockFilterChain());

        assertThat(response.getHeader(TraceIdResponseFilter.HEADER)).isNull();
    }
}
