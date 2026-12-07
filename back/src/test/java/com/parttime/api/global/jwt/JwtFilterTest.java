package com.parttime.api.global.jwt;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 직원은 로그인하지 않는다 — 예전에 발급된 직원(WORKER) 액세스 토큰이 아직 유효해도
// 인증으로 취급하면 안 된다(그러면 보호된 경로가 401이 된다).
class JwtFilterTest {

    private JwtProvider jwtProvider;
    private JwtFilter filter;
    private FilterChain chain;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        jwtProvider = mock(JwtProvider.class);
        filter = new JwtFilter(jwtProvider);
        chain = mock(FilterChain.class);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private Authentication runWithToken(String token, String role, long userId) throws Exception {
        when(jwtProvider.isValid(token)).thenReturn(true);
        when(jwtProvider.isAccessToken(token)).thenReturn(true);
        when(jwtProvider.getRole(token)).thenReturn(role);
        when(jwtProvider.getUserId(token)).thenReturn(userId);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        // 인증 여부와 무관하게 요청은 항상 다음 필터로 넘어간다(막는 건 뒤의 인가 단계다).
        verify(chain).doFilter(request, response);
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void 사장_토큰은_인증된다() throws Exception {
        Authentication auth = runWithToken("owner-token", "OWNER", 1L);

        assertThat(auth).isNotNull();
        assertThat(auth.getPrincipal()).isEqualTo(1L);
        assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_OWNER");
    }

    @Test
    void 직원_토큰은_유효해도_인증되지_않는다() throws Exception {
        Authentication auth = runWithToken("worker-token", "WORKER", 2L);

        assertThat(auth).isNull();
    }
}
