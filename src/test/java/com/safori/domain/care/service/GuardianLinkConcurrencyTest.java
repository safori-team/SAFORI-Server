package com.safori.domain.care.service;

import com.safori.common.config.JpaAuditingConfig;
import com.safori.common.config.PasswordConfig;
import com.safori.common.exception.GeneralException;
import com.safori.domain.access.adaptor.AccessGrantAdaptorImpl;
import com.safori.domain.access.entity.RoleTemplateCode;
import com.safori.domain.access.policy.EffectivePermissionResolver;
import com.safori.domain.access.service.AccessGroupDomainServiceImpl;
import com.safori.domain.access.service.AccessProvisioningDomainServiceImpl;
import com.safori.domain.account.service.BackofficeAccountDomainService;
import com.safori.domain.account.service.BackofficeAccountDomainServiceImpl;
import com.safori.domain.care.entity.CareRecipient;
import com.safori.domain.care.entity.GuardianRelation;
import com.safori.domain.care.exception.CareHandler;
import com.safori.domain.care.repository.CareRecipientRepository;
import com.safori.domain.care.repository.GuardianRecipientLinkRepository;
import com.safori.domain.organization.entity.Organization;
import com.safori.domain.organization.entity.OrganizationMember;
import com.safori.domain.organization.repository.OrganizationMemberRepository;
import com.safori.domain.organization.service.OrganizationDomainService;
import com.safori.domain.organization.service.OrganizationDomainServiceImpl;
import com.safori.domain.organization.service.OrganizationMemberDomainService;
import com.safori.domain.organization.service.OrganizationMemberDomainServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.safori.domain.access.entity.RoleTemplateCode.GUARDIAN;
import static com.safori.domain.access.entity.RoleTemplateCode.ORG_ADMIN;
import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        JpaAuditingConfig.class,
        OrganizationDomainServiceImpl.class,
        OrganizationMemberDomainServiceImpl.class,
        BackofficeAccountDomainServiceImpl.class,
        AccessProvisioningDomainServiceImpl.class,
        AccessGroupDomainServiceImpl.class,
        CareRelationDomainServiceImpl.class,
        EffectivePermissionResolver.class,
        AccessGrantAdaptorImpl.class,
        PasswordConfig.class
})
class GuardianLinkConcurrencyTest {

    @Autowired OrganizationDomainService organizationService;
    @Autowired OrganizationMemberDomainService memberService;
    @Autowired BackofficeAccountDomainService accountService;
    @Autowired CareRelationDomainService careRelationService;
    @Autowired CareRecipientRepository recipientRepository;
    @Autowired OrganizationMemberRepository memberRepository;
    @Autowired GuardianRecipientLinkRepository linkRepository;
    @Autowired PlatformTransactionManager transactionManager;

    private final String runId = UUID.randomUUID().toString().substring(0, 8);

    @Test
    @DisplayName("같은 보호자를 서로 다른 어르신에게 동시에 처음 연결하면 한 건만 성공한다")
    void onlyOneFirstLinkSucceeds() throws Exception {
        Organization organization = organizationService.create("동시성 검증 " + runId);
        OrganizationMember admin = activeMember(organization, ORG_ADMIN, "admin");
        OrganizationMember guardian = activeMember(organization, GUARDIAN, "guardian");
        CareRecipient first = careRelationService.registerRecipient(organization, null);
        CareRecipient second = careRelationService.registerRecipient(organization, null);

        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(() -> link(first, guardian, admin, ready));
            Future<Boolean> b = pool.submit(() -> link(second, guardian, admin, ready));
            boolean firstLinked = a.get(15, TimeUnit.SECONDS);
            boolean secondLinked = b.get(15, TimeUnit.SECONDS);

            Integer activeLinks = new TransactionTemplate(transactionManager).execute(status ->
                    linkRepository.findCurrentByGuardianForUpdate(guardian).size());
            assertThat(activeLinks).isEqualTo(1);
            assertThat(firstLinked).isNotEqualTo(secondLinked);
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean link(CareRecipient recipient, OrganizationMember guardian,
                         OrganizationMember admin, CountDownLatch ready) {
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                // 실제 요청처럼 두 트랜잭션이 각각 보호자와 어르신을 먼저 조회한다.
                OrganizationMember member = memberRepository.findById(guardian.getId()).orElseThrow();
                CareRecipient target = recipientRepository.findById(recipient.getId()).orElseThrow();
                ready.countDown();
                awaitBoth(ready);
                careRelationService.linkGuardian(target, member, admin).describeRelation(GuardianRelation.CHILD, null);
            });
            return true;
        } catch (GeneralException e) {
            assertThat(e).isSameAs(CareHandler.GUARDIAN_ALREADY_LINKED);
            return false;
        }
    }

    private OrganizationMember activeMember(Organization organization, RoleTemplateCode role, String name) {
        OrganizationMember member = memberService.invite(organization,
                accountService.register(name + "-" + runId, "password1234!", name, null), role, null);
        return memberService.approve(member, null);
    }

    private static void awaitBoth(CountDownLatch ready) {
        try {
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
