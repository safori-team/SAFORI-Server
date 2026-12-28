package com.safori.api.worker.service;

import com.safori.api.common.service.OrganizationMembers;
import com.safori.api.worker.dto.UpdateWorkerRequest;
import com.safori.api.worker.dto.WorkerProfileResponse;
import com.safori.common.annotation.UseCase;
import com.safori.domain.access.policy.BackofficeActor;
import com.safori.domain.account.entity.BackofficeAccount;
import com.safori.domain.account.service.BackofficeAccountDomainService;
import com.safori.domain.organization.entity.OrganizationMember;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 기관(토큰 기준)의 담당자 정보를 수정한다. 다른 기관 구성원이거나 담당자가 아니면 없는 구성원으로 본다(4307).
 */
@UseCase
@RequiredArgsConstructor
public class UpdateWorkerUseCase {

    private final OrganizationMembers organizationMembers;
    private final BackofficeAccountDomainService accountDomainService;

    @Transactional
    public WorkerProfileResponse execute(BackofficeActor actor, String managerId, UpdateWorkerRequest request,
                                         String expectedActive) {
        OrganizationMember worker = organizationMembers.worker(actor, managerId);
        organizationMembers.lockForProfileUpdate(worker, expectedActive);

        BackofficeAccount account = accountDomainService.changeProfile(worker.getAccount(), request.name(), request.phone());
        worker.changeJobTitle(request.jobTitle());
        // 상태가 바뀔 때만 전환한다(정지는 발급된 토큰도 끊으므로 이미 정지된 계정에 다시 걸지 않는다).
        if (request.active() && !account.isActive()) {
            account = accountDomainService.activate(account);
        } else if (!request.active() && account.isActive()) {
            account = accountDomainService.suspend(account);
        }
        return new WorkerProfileResponse(account.getAccountUuid(), account.getLoginId(), account.getName(),
                account.getPhone(), worker.getJobTitle(), account.isActive());
    }
}
