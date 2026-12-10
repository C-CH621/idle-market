package cn.edu.idle.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

public class RequestTraceFilter extends OncePerRequestFilter {
    public static String requestId() { return MDC.get("requestId"); }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = request.getHeader("X-Request-Id");
        if (id != null && !id.isBlank()) {
            try { id = UUID.fromString(id).toString(); } catch (IllegalArgumentException invalid) { id = UUID.randomUUID().toString(); }
        } else {
            id = UUID.randomUUID().toString();
        }
        MDC.put("requestId", id); response.setHeader("X-Request-Id", id);
        try { chain.doFilter(request, response); } finally { MDC.remove("requestId"); }
    }
}
