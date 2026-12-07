package br.com.carteira;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationIdFilterTest {

    @Test
    void respondsWithSafeIdAndClearsLoggingContext() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Correlation-ID", "unsafe\nheader");
        var response = new MockHttpServletResponse();
        new CorrelationIdFilter().doFilter(request, response, new MockFilterChain());
        UUID.fromString(response.getHeader("X-Correlation-ID"));
        assertThat(MDC.get("correlationId")).isNull();
    }
}
