package com.safori.api.auth.service;

import com.safori.api.auth.dto.SignInRequest;
import com.safori.common.annotation.UseCase;
import com.safori.common.exception.GeneralException;
import com.safori.security.dto.JwtToken;
import com.safori.security.service.BackofficeLoginService;
import com.safori.security.service.UserTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Optional;

@Slf4j
@UseCase
@RequiredArgsConstructor
public class SignInUseCase {

    private final BackofficeLoginService backofficeLoginService;
    private final UserTokenService userTokenService;

    /** 관리자·담당자·보호자·어르신 통합 로그인. 백오피스 계정을 먼저 찾고, 없으면 어르신 계정으로 로그인한다. */
    public JwtToken execute(SignInRequest signInRequest) {
        String username = signInRequest.getUsername();
        String password = signInRequest.getPassword();
        long startedAt = System.currentTimeMillis();
        String accountType = "BACKOFFICE";
        try {
            Optional<JwtToken> backoffice = backofficeLoginService.login(username, password);
            if (backoffice.isPresent()) {
                logSignIn(accountType, startedAt);
                return backoffice.get();
            }
            accountType = "USER";
            JwtToken token = userTokenService.login(username, password);
            logSignIn(accountType, startedAt);
            return token;
        } catch (GeneralException e) {
            // 아이디는 개인정보라 남기지 않는다. 실패 종류(reason)와 계정 종류만 본다
            log.atInfo().addKeyValue("accountType", accountType).addKeyValue("reason", e.getCode())
                    .addKeyValue("durationMs", System.currentTimeMillis() - startedAt).log("Sign-in failed");
            throw e;
        }
    }

    /** durationMs 는 비밀번호 검사(BCrypt)가 대부분이다. 동시 로그인이 몰리면 CPU 경쟁으로 늘어난다. */
    private void logSignIn(String accountType, long startedAt) {
        log.atInfo().addKeyValue("accountType", accountType)
                .addKeyValue("durationMs", System.currentTimeMillis() - startedAt).log("Sign-in succeeded");
    }
}
