package com.parttime.api.domain.auth.service;

import com.parttime.api.domain.auth.dto.AuthResponse;
import com.parttime.api.domain.auth.dto.LoginRequest;
import com.parttime.api.domain.auth.dto.SignupRequest;
import com.parttime.api.domain.auth.dto.UserResponse;
import com.parttime.api.domain.auth.repository.UserRepository;
import com.parttime.api.domain.workplace.dto.WorkplaceResponse;
import com.parttime.api.domain.workplace.service.WorkplaceService;
import com.parttime.api.entity.User;
import com.parttime.api.global.exception.BusinessException;
import com.parttime.api.global.exception.ErrorCode;
import com.parttime.api.global.jwt.JwtProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final WorkplaceService workplaceService;

    // 가입 시 요구되는 인증코드 (아무나 계정을 만들지 못하도록 막는 용도). 로그인/가입은 사장
    // 계정만 가능하다 — 직원(WORKER)은 사장이 직원 추가로 만드는 데이터일 뿐 로그인하지 않는다.
    @Value("${auth.owner-auth-code}")
    private String ownerAuthCode;

    @Transactional
    public AuthResponse signup(SignupRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new BusinessException(ErrorCode.DUPLICATE_EMAIL);
        }

        if (!ownerAuthCode.equals(req.getOwnerAuthCode())) {
            throw new BusinessException(ErrorCode.INVALID_OWNER_AUTH_CODE);
        }

        User user = User.builder()
            .email(req.getEmail())
            .password(passwordEncoder.encode(req.getPassword()))
            .name(req.getName())
            .role(User.Role.OWNER)
            .build();

        userRepository.save(user);

        // 방금 가입한 계정은 근무지가 있을 수 없다.
        return issueTokens(user, List.of());
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest req) {
        // 직원 계정은 로그인할 수 없다 — 없는 계정과 똑같이 INVALID_CREDENTIALS로 답해서
        // (실패 횟수 제한에도 그대로 집계된다) 그 아이디가 직원으로 존재한다는 사실도 알리지 않는다.
        User user = userRepository.findByEmail(req.getEmail())
            .filter(u -> u.getRole() == User.Role.OWNER)
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));

        if (!passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        return issueTokens(user, workplaceService.getMyWorkplaces(user.getId()));
    }

    // 리프레시 토큰으로 액세스 토큰 재발급 (리프레시 토큰도 함께 회전)
    @Transactional(readOnly = true)
    public AuthResponse refresh(String refreshToken) {
        if (!jwtProvider.isValid(refreshToken) || !jwtProvider.isRefreshToken(refreshToken)) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        Long userId = jwtProvider.getUserId(refreshToken);
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        // 예전에 발급된 직원의 리프레시 토큰으로는 새 토큰을 받을 수 없다.
        if (user.getRole() != User.Role.OWNER) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        return issueTokens(user);
    }

    // 액세스 토큰으로 현재 로그인된 유저 정보 조회 (세션 복원용)
    @Transactional(readOnly = true)
    public UserResponse getMe(Long userId) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        return new UserResponse(user);
    }

    private AuthResponse issueTokens(User user) {
        return issueTokens(user, null);
    }

    private AuthResponse issueTokens(User user, List<WorkplaceResponse> workplaces) {
        String accessToken = jwtProvider.generateToken(user.getId(), user.getRole().name());
        String refreshToken = jwtProvider.generateRefreshToken(user.getId(), user.getRole().name());
        return new AuthResponse(accessToken, refreshToken, user, workplaces);
    }
}
