package com.safori.api.notification.service;

import com.safori.api.notification.dto.DeviceTokenRegisterRequest;
import com.safori.domain.account.entity.BackofficeAccount;
import com.safori.domain.account.repository.BackofficeAccountRepository;
import com.safori.domain.notification.repository.DeviceTokenRepository;
import com.safori.domain.notification.service.DeviceTokenDomainServiceImpl;
import com.safori.domain.user.adaptor.UserAdaptorImpl;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import com.safori.domain.user.repository.UserRepository;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({RegisterDeviceTokenUseCase.class, DeviceTokenDomainServiceImpl.class, UserAdaptorImpl.class,
        RegisterDeviceTokenConcurrencyTest.ConcurrentInserts.class})
class RegisterDeviceTokenConcurrencyTest {

    @Autowired RegisterDeviceTokenUseCase register;
    @Autowired UserRepository users;
    @Autowired BackofficeAccountRepository accounts;
    @Autowired DeviceTokenRepository tokens;
    @Autowired ConcurrentInserts inserts;

    @Test
    @DisplayName("같은 사용자의 첫 기기 등록 두 건이 겹쳐도 한 행만 저장하고 같은 ID를 반환한다")
    void concurrentUserRegistration() throws Exception {
        User user = users.save(User.builder().username("first-user").userUuid(UUID.randomUUID().toString())
                .password("ENCODED").name("사용자").role(Role.USER).build());
        DeviceTokenRegisterRequest request = DeviceTokenRegisterRequest.builder().token("user-device").build();

        Long id = registerTwice(() -> register.execute(user.getUsername(), request));

        assertThat(tokens.findAllByUser_Id(user.getId())).singleElement().satisfies(device -> {
            assertThat(device.getId()).isEqualTo(id);
            assertThat(device.getToken()).isEqualTo(request.getToken());
            assertThat(device.getAccount()).isNull();
        });
    }

    @Test
    @DisplayName("같은 케어 계정의 첫 기기 등록 두 건이 겹쳐도 한 행만 저장하고 같은 ID를 반환한다")
    void concurrentAccountRegistration() throws Exception {
        BackofficeAccount account = accounts.save(
                BackofficeAccount.create("first-worker", "ENCODED", "담당자", "01012345678"));
        DeviceTokenRegisterRequest request = DeviceTokenRegisterRequest.builder().token("care-device").build();

        Long id = registerTwice(() -> register.executeForAccount(account.getId(), request));

        assertThat(tokens.findAllByAccount_Id(account.getId())).singleElement().satisfies(device -> {
            assertThat(device.getId()).isEqualTo(id);
            assertThat(device.getToken()).isEqualTo(request.getToken());
            assertThat(device.getUser()).isNull();
        });
    }

    private Long registerTwice(Callable<Long> registration) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        int previous = inserts.synchronizedPairs.get();
        try {
            var first = pool.submit(registration);
            var second = pool.submit(registration);
            Long id = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(id);
            assertThat(inserts.synchronizedPairs.get()).isEqualTo(previous + 1);
            return id;
        } finally {
            pool.shutdownNow();
        }
    }

    // 두 트랜잭션 모두 미등록으로 조회한 뒤에야 INSERT를 보낸다.
    static class ConcurrentInserts implements HibernatePropertiesCustomizer {
        private final AtomicInteger synchronizedPairs = new AtomicInteger();
        private final CyclicBarrier ready = new CyclicBarrier(2, synchronizedPairs::incrementAndGet);

        @Override
        public void customize(Map<String, Object> properties) {
            properties.put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                if (sql.startsWith("insert into device_token ")) {
                    try {
                        ready.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    } catch (BrokenBarrierException | TimeoutException e) {
                        throw new AssertionError(e);
                    }
                }
                return sql;
            });
        }
    }
}
