package com.parttime.api.global.exception;

import com.parttime.api.domain.payroll.controller.PayrollController;
import com.parttime.api.domain.payroll.service.PayrollService;
import com.parttime.api.domain.workplace.controller.WorkplaceController;
import com.parttime.api.domain.workplace.service.WorkplaceService;
import com.parttime.api.global.config.SecurityConfig;
import com.parttime.api.global.jwt.JwtProvider;
import com.parttime.api.global.security.ClientIpResolver;
import com.parttime.api.global.security.LoginAttemptService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({WorkplaceController.class, PayrollController.class})
@Import(SecurityConfig.class)
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtProvider jwtProvider;
    @MockitoBean
    private LoginAttemptService loginAttemptService;
    @MockitoBean
    private ClientIpResolver clientIpResolver;
    @MockitoBean
    private WorkplaceService workplaceService;
    @MockitoBean
    private PayrollService payrollService;

    @BeforeEach
    void 사장_토큰() {
        given(jwtProvider.isValid("owner")).willReturn(true);
        given(jwtProvider.isAccessToken("owner")).willReturn(true);
        given(jwtProvider.getUserId("owner")).willReturn(1L);
    }

    @Test
    void 검증에_실패하면_400() throws Exception {
        assertFail(addMember("{\"name\":\"   \"}"), 400, "입력값이 올바르지 않습니다.");
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 본문이_깨진_JSON이면_400() throws Exception {
        assertFail(addMember("{\"email\":"), 400, "요청 본문을 읽을 수 없습니다.");
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 본문이_없으면_400() throws Exception {
        assertFail(addMember(""), 400, "요청 본문을 읽을 수 없습니다.");
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 없는_정적_리소스는_404() throws Exception {
        assertFail(mockMvc.perform(get("/favicon.ico")), 404, "요청한 리소스를 찾을 수 없습니다.");
    }

    @Test
    void 지원하지_않는_메서드는_405() throws Exception {
        assertFail(
            mockMvc.perform(put("/api/workplaces/my").header("Authorization", "Bearer owner")),
            405, "지원하지 않는 요청 방식입니다.")
            .andExpect(header().string(HttpHeaders.ALLOW, "GET"));
    }

    @Test
    void 지원하지_않는_Content_Type은_415() throws Exception {
        ResultActions result = mockMvc.perform(post("/api/workplaces/1/members")
            .header("Authorization", "Bearer owner")
            .contentType(MediaType.TEXT_PLAIN)
            .content("hello"));

        assertFail(result, 415, "지원하지 않는 Content-Type입니다.")
            .andExpect(header().exists(HttpHeaders.ACCEPT));
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 필수_쿼리_파라미터가_없으면_400() throws Exception {
        assertFail(
            mockMvc.perform(get("/api/workplaces/1/payroll?month=1")
                .header("Authorization", "Bearer owner")),
            400, "요청 파라미터가 올바르지 않습니다.");
        verifyNoInteractions(payrollService);
    }

    @Test
    void 쿼리_파라미터_타입이_틀리면_400() throws Exception {
        assertFail(
            mockMvc.perform(get("/api/workplaces/1/payroll?year=abc&month=1")
                .header("Authorization", "Bearer owner")),
            400, "요청 파라미터가 올바르지 않습니다.");
        verifyNoInteractions(payrollService);
    }

    @Test
    void 경로_변수_타입이_틀리면_400() throws Exception {
        assertFail(
            mockMvc.perform(get("/api/workplaces/abc/workers").header("Authorization", "Bearer owner")),
            400, "요청 파라미터가 올바르지 않습니다.");
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 처리되지_않은_예외는_그대로_500() throws Exception {
        given(workplaceService.getMyWorkplaces(1L)).willThrow(new IllegalStateException("boom"));

        assertFail(
            mockMvc.perform(get("/api/workplaces/my").header("Authorization", "Bearer owner")),
            500, "서버 오류가 발생했습니다.");
    }

    private ResultActions addMember(String body) throws Exception {
        return mockMvc.perform(post("/api/workplaces/1/members")
            .header("Authorization", "Bearer owner")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
    }

    private ResultActions assertFail(ResultActions result, int expectedStatus, String message) throws Exception {
        return result.andExpect(status().is(expectedStatus))
            .andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.message").value(message));
    }
}
