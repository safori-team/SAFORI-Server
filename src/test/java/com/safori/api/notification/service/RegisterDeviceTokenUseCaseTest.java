package com.safori.api.notification.service;

import com.safori.api.notification.dto.DeviceTokenRegisterRequest;
import com.safori.domain.account.entity.BackofficeAccount;
import com.safori.domain.notification.entity.DeviceToken;
import com.safori.domain.notification.repository.DeviceTokenRepository;
import com.safori.domain.notification.service.DeviceTokenDomainService;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class RegisterDeviceTokenUseCaseTest {

    @Mock UserAdaptor userAdaptor;
    @Mock DeviceTokenDomainService deviceTokenDomainService;
    @Mock DeviceTokenRepository deviceTokenRepository;
    @InjectMocks RegisterDeviceTokenUseCase registerDeviceTokenUseCase;

    @Test
    @DisplayName("토큰 등록 - 인증 사용자를 조회해 도메인 서비스에 위임하고 deviceTokenId를 반환한다")
    void execute_delegatesToDomainService() {
        User user = User.builder().id(1L).username("user01").build();
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(deviceTokenDomainService.registerToken(user, "fcm-token"))
                .willReturn(DeviceToken.builder().id(10L).user(user).token("fcm-token").build());

        Long id = registerDeviceTokenUseCase.execute("user01",
                DeviceTokenRegisterRequest.builder().token("fcm-token").build());

        assertThat(id).isEqualTo(10L);
        verifyNoInteractions(deviceTokenRepository);
    }

    @Test
    @DisplayName("MySQL 중복 키 오류는 같은 토큰과 케어 계정으로 저장된 ID만 반환한다")
    void recoverMySqlDuplicateForSameAccount() {
        var request = DeviceTokenRegisterRequest.builder().token("device").build();
        var account = BackofficeAccount.builder().id(1L).build();
        var existing = DeviceToken.builder().id(10L).account(account).token("device").build();
        given(deviceTokenDomainService.registerAccountToken(1L, "device")).willThrow(mysqlError(1062));
        given(deviceTokenRepository.findByToken("device")).willReturn(Optional.of(existing));

        assertThat(registerDeviceTokenUseCase.executeForAccount(1L, request)).isEqualTo(10L);
        verify(deviceTokenDomainService).registerAccountToken(1L, "device");
    }

    @Test
    @DisplayName("같은 SQL 상태인 외래 키 오류는 중복 등록으로 처리하지 않는다")
    void propagateForeignKeyFailure() {
        var request = DeviceTokenRegisterRequest.builder().token("device").build();
        var failure = mysqlError(1452);
        given(deviceTokenDomainService.registerAccountToken(1L, "device")).willThrow(failure);

        assertThatThrownBy(() -> registerDeviceTokenUseCase.executeForAccount(1L, request)).isSameAs(failure);
        verifyNoInteractions(deviceTokenRepository);
    }

    @ParameterizedTest
    @MethodSource("otherOwners")
    @DisplayName("다른 사용자나 같은 번호의 케어 계정에 등록된 기기는 건드리지 않는다")
    void doNotReassignOrReturnAnotherOwnersDevice(DeviceToken stored) {
        var user = User.builder().id(1L).username("user01").build();
        var request = DeviceTokenRegisterRequest.builder().token("device").build();
        var failure = new DuplicateKeyException("duplicate");
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(deviceTokenDomainService.registerToken(user, "device")).willThrow(failure);
        given(deviceTokenRepository.findByToken("device")).willReturn(Optional.of(stored));

        assertThatThrownBy(() -> registerDeviceTokenUseCase.execute("user01", request)).isSameAs(failure);
        verify(deviceTokenDomainService).registerToken(user, "device");
    }

    static Stream<DeviceToken> otherOwners() {
        return Stream.of(
                DeviceToken.builder().id(10L).token("device").user(User.builder().id(2L).build()).build(),
                DeviceToken.builder().id(10L).token("device").account(BackofficeAccount.builder().id(1L).build()).build());
    }

    @ParameterizedTest
    @MethodSource("mismatchedDevices")
    @DisplayName("케어 계정이나 토큰이 다르거나 이미 해제됐으면 기존 ID를 반환하지 않는다")
    void rejectMismatchedOrMissingRegistration(Optional<DeviceToken> stored) {
        var request = DeviceTokenRegisterRequest.builder().token("device").build();
        var failure = mysqlError(1062);
        given(deviceTokenDomainService.registerAccountToken(1L, "device")).willThrow(failure);
        given(deviceTokenRepository.findByToken("device")).willReturn(stored);

        assertThatThrownBy(() -> registerDeviceTokenUseCase.executeForAccount(1L, request)).isSameAs(failure);
        verify(deviceTokenDomainService).registerAccountToken(1L, "device");
    }

    static Stream<Optional<DeviceToken>> mismatchedDevices() {
        var account = BackofficeAccount.builder().id(1L).build();
        var other = BackofficeAccount.builder().id(2L).build();
        return Stream.of(
                Optional.of(DeviceToken.builder().id(10L).token("device").account(other).build()),
                Optional.of(DeviceToken.builder().id(10L).token("device").user(User.builder().id(1L).build()).build()),
                Optional.of(DeviceToken.builder().id(10L).token("Device").account(account).build()),
                Optional.empty());
    }

    private DataIntegrityViolationException mysqlError(int code) {
        return new DataIntegrityViolationException("constraint",
                new SQLIntegrityConstraintViolationException("constraint", "23000", code));
    }
}
