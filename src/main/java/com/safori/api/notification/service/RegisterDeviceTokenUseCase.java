package com.safori.api.notification.service;

import com.safori.api.notification.dto.DeviceTokenRegisterRequest;
import com.safori.common.annotation.UseCase;
import com.safori.domain.notification.entity.DeviceToken;
import com.safori.domain.notification.repository.DeviceTokenRepository;
import com.safori.domain.notification.service.DeviceTokenDomainService;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.support.SQLStateSQLExceptionTranslator;

import java.sql.SQLException;
import java.util.function.Predicate;
import java.util.function.Supplier;

@UseCase
@RequiredArgsConstructor
public class RegisterDeviceTokenUseCase {

    private final UserAdaptor userAdaptor;
    private final DeviceTokenDomainService deviceTokenDomainService;
    private final DeviceTokenRepository deviceTokenRepository;

    public Long execute(String username, DeviceTokenRegisterRequest request) {
        User user = userAdaptor.queryUserByUsername(username);
        String token = request.getToken();
        return register(token, () -> deviceTokenDomainService.registerToken(user, token),
                device -> device.getAccount() == null && device.getUser() != null
                        && user.getId().equals(device.getUser().getId()));
    }

    /** 백오피스 계정(관리자·담당자·보호자)의 토큰 등록. */
    public Long executeForAccount(Long accountId, DeviceTokenRegisterRequest request) {
        String token = request.getToken();
        return register(token, () -> deviceTokenDomainService.registerAccountToken(accountId, token),
                device -> device.getUser() == null && device.getAccount() != null
                        && accountId.equals(device.getAccount().getId()));
    }

    private Long register(String token, Supplier<DeviceToken> save, Predicate<DeviceToken> sameOwner) {
        try {
            return save.get().getId();
        } catch (DataIntegrityViolationException e) {
            if (!isDuplicateKey(e)) {
                throw e;
            }
            // 도메인 서비스의 트랜잭션이 롤백된 뒤 조회한다. 다시 등록하면 바뀐 소유자를 덮어쓸 수 있다.
            return deviceTokenRepository.findByToken(token)
                    .filter(device -> token.equals(device.getToken()))
                    .filter(sameOwner)
                    .map(DeviceToken::getId)
                    .orElseThrow(() -> e);
        }
    }

    private boolean isDuplicateKey(DataIntegrityViolationException error) {
        if (error instanceof DuplicateKeyException) {
            return true;
        }
        // JPA가 중복 키와 외래 키 위반을 같은 예외로 감싸므로 JDBC 원인을 구분한다.
        return error.getMostSpecificCause() instanceof SQLException sql
                && new SQLStateSQLExceptionTranslator().translate("register device token", null, sql)
                        instanceof DuplicateKeyException;
    }
}
