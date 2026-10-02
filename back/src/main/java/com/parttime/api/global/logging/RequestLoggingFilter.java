package com.parttime.api.global.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// API 호출마다 method/경로/상태코드/소요시간/userId를 로그로 남긴다 — 그동안 브라우저
// Network 탭을 캡처해서 확인하던 걸 서버 로그만 보고도 알 수 있게 하기 위함.
// SecurityConfig에서 JwtFilter 뒤에 걸어서, 인증 정보가 세팅된 뒤에 userId를 읽는다.
@Slf4j
public class RequestLoggingFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain chain) throws ServletException, IOException {
        long start = System.currentTimeMillis();
        try {
            chain.doFilter(request, response);
        } finally {
            long durationMs = System.currentTimeMillis() - start;
            String query = request.getQueryString();
            String uri = query == null ? request.getRequestURI() : request.getRequestURI() + "?" + query;
            log.info("[API] {} {} -> {} ({}ms) user={}",
                request.getMethod(), uri, response.getStatus(), durationMs, resolveUserId());
        }
    }

    private Object resolveUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Long userId)) {
            return "anonymous";
        }
        return userId;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 정적 리소스(Flutter web 번들)는 API 호출이 아니므로 제외한다.
        return !request.getRequestURI().startsWith("/api/");
    }
}
