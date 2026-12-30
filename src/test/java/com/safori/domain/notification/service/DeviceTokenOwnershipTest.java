package com.safori.domain.notification.service;

import com.safori.domain.account.entity.BackofficeAccount;
import com.safori.domain.notification.entity.DeviceToken;
import com.safori.domain.notification.repository.DeviceTokenRepository;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(DeviceTokenDomainServiceImpl.class)
class DeviceTokenOwnershipTest {

    private static final String TOKEN = "switch-device";
    @Autowired EntityManager em;
    @Autowired DeviceTokenRepository tokens;
    @Autowired DeviceTokenDomainService service;

    @Test
    @DisplayName("이전 사용자 대신 다른 사용자가 등록한 경우에도 새 기기 등록을 유지한다")
    void delayedUserLogoutKeepsNextUser() {
        User first = user("first");
        User next = user("next");
        service.registerToken(first, TOKEN);
        changeOwnerInDatabase(next, null);

        service.deleteToken(first, TOKEN);

        assertThat(readCurrent().getUser().getId()).isEqualTo(next.getId());
    }

    @Test
    @DisplayName("사용자 앱에서 로그아웃하더라도 이미 케어 계정에 등록된 기기는 남긴다")
    void delayedUserLogoutKeepsNewAccount() {
        User first = user("first");
        BackofficeAccount next = account("next");
        DeviceToken registration = service.registerToken(first, TOKEN);
        changeOwnerInDatabase(null, next);

        service.deleteToken(first, TOKEN);

        DeviceToken current = readCurrent();
        assertThat(current.getId()).isEqualTo(registration.getId());
        assertThat(current.getUser()).isNull();
        assertThat(current.getAccount().getId()).isEqualTo(next.getId());
    }

    @Test
    @DisplayName("케어 앱에서 이전 담당자가 로그아웃해도 새 담당자의 기기 등록은 유지한다")
    void delayedCareLogoutKeepsNextAccount() {
        BackofficeAccount first = account("first");
        BackofficeAccount next = account("next");
        service.registerAccountToken(first.getId(), TOKEN);
        changeOwnerInDatabase(null, next);

        service.deleteAccountToken(first.getId(), TOKEN);

        assertThat(readCurrent().getAccount().getId()).isEqualTo(next.getId());
    }

    @Test
    @DisplayName("케어 계정의 해제 요청이 나중에 도착해도 사용자 앱의 등록은 유지한다")
    void delayedCareLogoutKeepsUser() {
        BackofficeAccount first = account("first");
        User next = user("next");
        service.registerAccountToken(first.getId(), TOKEN);
        changeOwnerInDatabase(next, null);

        service.deleteAccountToken(first.getId(), TOKEN);

        DeviceToken current = readCurrent();
        assertThat(current.getUser().getId()).isEqualTo(next.getId());
        assertThat(current.getAccount()).isNull();
    }

    @Test
    @DisplayName("다른 사용자의 요청과 중복 해제는 무시하고, 같은 사용자의 다른 기기도 유지한다")
    void onlyRemovesMatchingOwnerAndDevice() {
        User first = user("first");
        User other = user("other");
        service.registerToken(first, TOKEN);
        service.registerToken(first, "other-device");

        service.deleteToken(other, TOKEN);
        assertThat(readCurrent().getUser().getId()).isEqualTo(first.getId());
        service.deleteToken(first, TOKEN);
        service.deleteToken(first, TOKEN);

        em.flush();
        em.clear();
        assertThat(tokens.findByToken(TOKEN)).isEmpty();
        assertThat(tokens.findByToken("other-device")).isPresent();
    }

    @Test
    @DisplayName("케어 계정은 자신의 기기만 해제할 수 있고 같은 요청을 반복해도 안전하다")
    void onlyRemovesMatchingCareAccountAndDevice() {
        BackofficeAccount first = account("first");
        BackofficeAccount other = account("other");
        service.registerAccountToken(first.getId(), TOKEN);
        service.registerAccountToken(first.getId(), "other-device");

        service.deleteAccountToken(other.getId(), TOKEN);
        assertThat(readCurrent().getAccount().getId()).isEqualTo(first.getId());
        service.deleteAccountToken(first.getId(), TOKEN);
        service.deleteAccountToken(first.getId(), TOKEN);

        em.flush();
        em.clear();
        assertThat(tokens.findByToken(TOKEN)).isEmpty();
        assertThat(tokens.findByToken("other-device")).isPresent();
    }

    // 이전 요청의 영속성 컨텍스트에는 예전 소유자가 남아 있지만 DB의 소유자는 바뀐 상태를 재현한다.
    private void changeOwnerInDatabase(User user, BackofficeAccount account) {
        em.flush();
        assertThat(em.createQuery("update DeviceToken d set d.user = :user, d.account = :account where d.token = :token")
                .setParameter("user", user).setParameter("account", account).setParameter("token", TOKEN)
                .executeUpdate()).isOne();
    }

    private DeviceToken readCurrent() {
        em.flush();
        em.clear();
        return tokens.findByToken(TOKEN).orElseThrow();
    }

    private User user(String username) {
        User user = User.builder().username(username).userUuid(UUID.randomUUID().toString())
                .password("ENCODED").name("테스트").role(Role.USER).build();
        em.persist(user);
        return user;
    }

    private BackofficeAccount account(String loginId) {
        BackofficeAccount account = BackofficeAccount.create(loginId, "ENCODED", "테스트", "01012345678");
        em.persist(account);
        return account;
    }
}
