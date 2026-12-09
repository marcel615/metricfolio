package io.metricfolio.lab.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 인증 없는 로컬 전용 앱을 보호한다.
 * <ul>
 * <li>Host가 루프백 이름이 아니면 거부한다: DNS 리바인딩과, 결과물 컨테이너가 내부 네트워크로 앱(app:8080)을 직접 호출하는 경로를 막는다.</li>
 * <li>상태를 바꾸는 요청은 Origin이 있으면 같은 출처여야 한다: 다른 사이트나 결과물 화면(다른 포트)이 평가·검증을 위조하지 못하게 한다.</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LocalOnlyFilter extends OncePerRequestFilter {

    static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!LOOPBACK.contains(request.getServerName().toLowerCase())) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "localhost로만 접속할 수 있습니다.");
            return;
        }
        String origin = request.getHeader("Origin");
        if (!SAFE_METHODS.contains(request.getMethod()) && origin != null && !sameOrigin(origin, request)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "다른 출처의 요청은 허용하지 않습니다.");
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean sameOrigin(String origin, HttpServletRequest request) {
        String host = request.getHeader("Host");
        if (host == null || "null".equals(origin)) {
            return false;
        }
        try {
            URI o = URI.create(origin);
            String authority = o.getPort() == -1 ? o.getHost() : o.getHost() + ":" + o.getPort();
            return authority.equalsIgnoreCase(host) && LOOPBACK.contains(o.getHost().toLowerCase());
        } catch (RuntimeException e) {
            return false;
        }
    }
}
