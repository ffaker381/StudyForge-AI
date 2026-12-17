package dev.studyforge.ops;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class RequestTraceFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        try (var scope = TraceScope.request()) {
            res.setHeader("X-Trace-Id", TraceScope.id());
            chain.doFilter(req, res);
            if (res.getStatus() >= 400 || !"GET".equals(req.getMethod()))
                log.info("http status={}", res.getStatus());
        }
    }
}
