package com.safori.security.service;

import com.safori.common.service.RefreshTokenService;
import com.safori.domain.access.service.AccessGroupDomainService;
import com.safori.domain.account.entity.BackofficeAccount;
import com.safori.domain.account.repository.BackofficeAccountRepository;
import com.safori.domain.organization.repository.OrganizationMemberRepository;
import com.safori.domain.user.exception.UserHandler;
import com.safori.security.dto.JwtToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 비밀번호 검사(BCrypt)는 트랜잭션 밖에서, 토큰 발급만 트랜잭션 안에서 한다. */
@ExtendWith(MockitoExtension.class)
class BackofficeLoginServiceTest {

    @Mock BackofficeAccountRepository accountRepository;
    @Mock OrganizationMemberRepository memberRepository;
    @Mock AccessGroupDomainService accessGroupDomainService;
    @Mock BackofficeTokenService tokenService;
    @Mock RefreshTokenService refreshTokenService;
    @Mock PasswordEncoder passwordEncoder;
    @Mock TransactionTemplate transactionTemplate;
    @InjectMocks BackofficeLoginService service;

    @Test
    @DisplayName("비밀번호를 먼저 검사하고, 맞을 때만 트랜잭션을 열어 토큰을 발급한다")
    void passwordCheckedBeforeTransaction() {
        BackofficeAccount account = mock(BackofficeAccount.class);
        given(account.getPasswordHash()).willReturn("hash");
        given(accountRepository.findByLoginId("admin")).willReturn(Optional.of(account));
        given(passwordEncoder.matches("pw", "hash")).willReturn(true);
        JwtToken token = JwtToken.builder().accessToken("a").build();
        given(transactionTemplate.execute(any())).willReturn(token);

        assertThat(service.login("admin", "pw")).contains(token);

        var order = inOrder(passwordEncoder, transactionTemplate);
        order.verify(passwordEncoder).matches("pw", "hash");
        order.verify(transactionTemplate).execute(any());
    }

    @Test
    @DisplayName("비밀번호가 틀리면 트랜잭션을 열지 않는다")
    void wrongPasswordNeverOpensTransaction() {
        BackofficeAccount account = mock(BackofficeAccount.class);
        given(account.getPasswordHash()).willReturn("hash");
        given(accountRepository.findByLoginId("admin")).willReturn(Optional.of(account));
        given(passwordEncoder.matches("bad", "hash")).willReturn(false);

        assertThatThrownBy(() -> service.login("admin", "bad")).isSameAs(UserHandler.PASSWORD_NOT_MATCH);
        verify(transactionTemplate, never()).execute(any());
    }

    @Test
    @DisplayName("백오피스 계정이 아니면 empty — 어르신 로그인으로 넘긴다")
    void notBackofficeAccount() {
        given(accountRepository.findByLoginId("elder")).willReturn(Optional.empty());

        assertThat(service.login("elder", "pw")).isEmpty();
        verify(passwordEncoder, never()).matches(any(), any());
    }
}
