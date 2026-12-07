package com.parttime.api.domain.auth.service;

import com.parttime.api.domain.auth.dto.AuthResponse;
import com.parttime.api.domain.auth.dto.LoginRequest;
import com.parttime.api.domain.auth.dto.SignupRequest;
import com.parttime.api.domain.auth.repository.UserRepository;
import com.parttime.api.domain.workplace.dto.WorkplaceResponse;
import com.parttime.api.domain.workplace.service.WorkplaceService;
import com.parttime.api.entity.User;
import com.parttime.api.global.exception.BusinessException;
import com.parttime.api.global.exception.ErrorCode;
import com.parttime.api.global.jwt.JwtProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 순수 단위 테스트 — 로그인/가입/리프레시 규칙을 확인한다: 가입과 로그인은 사장 계정만 가능하고
// (직원은 사장이 추가하는 데이터일 뿐 로그인하지 않는다), 로그인 응답에는 내 근무지 목록이
// 실려 나가며(프론트가 /workplaces/my를 다시 부르지 않게 하려는 것), 리프레시 응답에는 실리지 않는다.
class AuthServiceTest {

    private static final String OWNER_CODE = "owner-code";

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private JwtProvider jwtProvider;
    private WorkplaceService workplaceService;
    private AuthService authService;
    private User owner;
    private User worker;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);
        jwtProvider = mock(JwtProvider.class);
        workplaceService = mock(WorkplaceService.class);
        authService = new AuthService(userRepository, passwordEncoder, jwtProvider, workplaceService);
        ReflectionTestUtils.setField(authService, "ownerAuthCode", OWNER_CODE);

        owner = User.builder()
            .email("owner@test.com").password("hash").name("사장").role(User.Role.OWNER).build();
        ReflectionTestUtils.setField(owner, "id", 1L);
        worker = User.builder()
            .email("worker@test.com").password("hash").name("직원").role(User.Role.WORKER).build();
        ReflectionTestUtils.setField(worker, "id", 2L);

        when(jwtProvider.generateToken(1L, "OWNER")).thenReturn("access");
        when(jwtProvider.generateRefreshToken(1L, "OWNER")).thenReturn("refresh");
    }

    private LoginRequest loginRequest(String email, String password) {
        LoginRequest req = mock(LoginRequest.class);
        when(req.getEmail()).thenReturn(email);
        when(req.getPassword()).thenReturn(password);
        return req;
    }

    private SignupRequest signupRequest(String ownerAuthCode) {
        SignupRequest req = mock(SignupRequest.class);
        when(req.getEmail()).thenReturn("new@test.com");
        when(req.getPassword()).thenReturn("pw1234");
        when(req.getName()).thenReturn("새사장");
        when(req.getOwnerAuthCode()).thenReturn(ownerAuthCode);
        return req;
    }

    @Test
    void 로그인_응답에_내_근무지_목록이_실린다() {
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Optional.of(owner));
        when(passwordEncoder.matches("pw", "hash")).thenReturn(true);
        WorkplaceResponse workplace = mock(WorkplaceResponse.class);
        when(workplaceService.getMyWorkplaces(1L)).thenReturn(List.of(workplace));

        AuthResponse res = authService.login(loginRequest("owner@test.com", "pw"));

        assertThat(res.getAccessToken()).isEqualTo("access");
        assertThat(res.getWorkplaces()).containsExactly(workplace);
    }

    @Test
    void 직원_계정은_비밀번호가_맞아도_로그인할_수_없다() {
        when(userRepository.findByEmail("worker@test.com")).thenReturn(Optional.of(worker));
        when(passwordEncoder.matches("pw", "hash")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(loginRequest("worker@test.com", "pw")))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_CREDENTIALS));
        // 없는 계정과 똑같이 응답한다 — 비밀번호 검증까지 가지도 않는다.
        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    void 회원가입은_항상_사장_계정으로_만들어지고_근무지_목록은_빈_배열이다() {
        when(userRepository.existsByEmail("new@test.com")).thenReturn(false);
        when(passwordEncoder.encode("pw1234")).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 1L);
            return saved;
        });

        AuthResponse res = authService.signup(signupRequest(OWNER_CODE));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getRole()).isEqualTo(User.Role.OWNER);
        assertThat(res.getWorkplaces()).isEmpty();
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 사장_인증코드가_틀리거나_없으면_가입이_거부된다() {
        when(userRepository.existsByEmail("new@test.com")).thenReturn(false);

        for (String wrong : new String[] {"wrong", null}) {
            assertThatThrownBy(() -> authService.signup(signupRequest(wrong)))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_OWNER_AUTH_CODE));
        }
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void 리프레시_응답에는_근무지_목록이_없다() {
        when(jwtProvider.isValid("old-refresh")).thenReturn(true);
        when(jwtProvider.isRefreshToken("old-refresh")).thenReturn(true);
        when(jwtProvider.getUserId("old-refresh")).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(owner));

        AuthResponse res = authService.refresh("old-refresh");

        assertThat(res.getWorkplaces()).isNull();
        verifyNoInteractions(workplaceService);
    }

    @Test
    void 직원의_리프레시_토큰으로는_새_토큰을_받을_수_없다() {
        when(jwtProvider.isValid("worker-refresh")).thenReturn(true);
        when(jwtProvider.isRefreshToken("worker-refresh")).thenReturn(true);
        when(jwtProvider.getUserId("worker-refresh")).thenReturn(2L);
        when(userRepository.findById(2L)).thenReturn(Optional.of(worker));

        assertThatThrownBy(() -> authService.refresh("worker-refresh"))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_REFRESH_TOKEN));
    }
}
