package ai.firefly.observability;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    private static String run(RequestIdFilter filter, String inbound, MockHttpServletResponse response) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        if (inbound != null) {
            request.addHeader(RequestIdFilter.HEADER, inbound);
        }
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seen.set(MDC.get(RequestIdFilter.MDC_KEY)));
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
        return seen.get();
    }

    @Test
    void reusesWellFormedInboundId() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(run(filter, "abc-123", response)).isEqualTo("abc-123");
        assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("abc-123");
    }

    @Test
    void replacesMissingOrUnsafeId() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        String generated = run(filter, "bad id\nInjected: yes", response);
        assertThat(generated).hasSize(36).isEqualTo(response.getHeader(RequestIdFilter.HEADER));

        MockHttpServletResponse second = new MockHttpServletResponse();
        assertThat(run(filter, null, second)).hasSize(36);
    }
}
