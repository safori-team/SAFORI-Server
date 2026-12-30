package com.safori.api.worker.service;

import com.safori.api.common.service.OrganizationMembers;
import com.safori.api.recipient.service.OrganizationRecipients;
import com.safori.api.worker.dto.AssignmentResponse;
import com.safori.api.worker.dto.ManagerRecipientsResponse;
import com.safori.api.worker.dto.ReplaceManagerRecipientsRequest;
import com.safori.common.annotation.UseCase;
import com.safori.domain.access.policy.BackofficeActor;
import com.safori.domain.care.entity.CareAssignment;
import com.safori.domain.care.entity.CareRecipient;
import com.safori.domain.care.exception.CareHandler;
import com.safori.domain.care.repository.CareAssignmentRepository;
import com.safori.domain.care.repository.CareRecipientRepository;
import com.safori.domain.care.service.CareRelationDomainService;
import com.safori.domain.organization.entity.OrganizationMember;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 담당자 배정·변경·해제·일괄 변경. 모두 요청한 구성원 기관(토큰 기준)의 대상자·담당자만 다룬다.
 * 배정은 기존 배정을 종료하고 새로 만들어 이력을 남긴다(대상자당 현재 담당자 1명).
 */
@UseCase
@RequiredArgsConstructor
public class WorkerAssignmentUseCase {

    private final OrganizationMembers organizationMembers;
    private final OrganizationRecipients organizationRecipients;
    private final CareRelationDomainService careRelationDomainService;
    private final CareAssignmentRepository assignmentRepository;
    private final CareRecipientRepository recipientRepository;

    /** 배정·변경. 미배정이면 새로 배정하고, 다른 담당자가 있으면 바꾼다. 같은 담당자면 그대로 둔다. */
    @Transactional
    public AssignmentResponse assign(BackofficeActor actor, String careRecipientId, String managerId) {
        CareRecipient recipient = organizationRecipients.get(actor, careRecipientId);
        OrganizationMember worker = organizationMembers.worker(actor, managerId);
        careRelationDomainService.assignWorker(recipient, worker, organizationMembers.actorOf(actor), null);
        return new AssignmentResponse(recipient.getPublicId(), managerId);
    }

    /** 배정 해제(미배정으로). 배정이 없으면 아무것도 하지 않는다. */
    @Transactional
    public AssignmentResponse unassign(BackofficeActor actor, String careRecipientId) {
        CareRecipient recipient = organizationRecipients.get(actor, careRecipientId);
        careRelationDomainService.endAssignment(recipient, organizationMembers.actorOf(actor));
        return new AssignmentResponse(recipient.getPublicId(), null);
    }

    /**
     * 담당자의 배정 대상자를 요청 목록과 똑같이 맞춘다. 목록에서 빠진 현재 대상자는 배정 해제,
     * 새로 들어온 대상자는 이 담당자로 배정(다른 담당자였으면 옮김)한다.
     */
    @Transactional
    public ManagerRecipientsResponse replace(BackofficeActor actor, String managerId,
                                             ReplaceManagerRecipientsRequest request) {
        OrganizationMember worker = organizationMembers.worker(actor, managerId);
        OrganizationMember actorMember = organizationMembers.actorOf(actor);
        Set<String> wanted = new LinkedHashSet<>(request.careRecipientIds());
        // 대상자 확인을 먼저 끝내 잘못된 식별자가 섞이면 아무것도 바꾸지 않는다.
        List<CareRecipient> targets = wanted.stream().map(id -> organizationRecipients.get(actor, id)).toList();

        List<CareAssignment> current = lockAssignments(worker, targets);
        checkExpectedAssignments(request, current, targets);

        current.stream()
                .map(CareAssignment::getRecipient)
                .filter(recipient -> !wanted.contains(recipient.getPublicId()))
                .forEach(recipient -> careRelationDomainService.endAssignment(recipient, actorMember));
        targets.forEach(recipient -> careRelationDomainService.assignWorker(recipient, worker, actorMember, null));
        return new ManagerRecipientsResponse(managerId, List.copyOf(wanted));
    }

    private void checkExpectedAssignments(ReplaceManagerRecipientsRequest request, List<CareAssignment> current,
                                           List<CareRecipient> targets) {
        Set<String> expected = request.expectedCareRecipientIds();
        Map<String, String> previousManagers = request.expectedManagerByRecipient();
        if (expected == null && previousManagers == null) {
            return;
        }
        Set<String> assigned = current.stream().map(a -> a.getRecipient().getPublicId()).collect(Collectors.toSet());
        if (!assigned.equals(expected) || previousManagers == null) {
            throw CareHandler.ASSIGNMENTS_CHANGED;
        }

        List<CareRecipient> additions = targets.stream().filter(r -> !assigned.contains(r.getPublicId())).toList();
        if (previousManagers.size() != additions.size()) {
            throw CareHandler.ASSIGNMENTS_CHANGED;
        }
        for (CareRecipient recipient : additions) {
            String id = recipient.getPublicId();
            List<CareAssignment> owners = assignmentRepository.findCurrentByRecipientForUpdate(recipient);
            String owner = owners.isEmpty() ? null : owners.get(0).getWorker().getAccount().getAccountUuid();
            if (!previousManagers.containsKey(id) || owners.size() > 1 || !Objects.equals(previousManagers.get(id), owner)) {
                throw CareHandler.ASSIGNMENTS_CHANGED;
            }
        }
    }

    private List<CareAssignment> lockAssignments(OrganizationMember worker, List<CareRecipient> targets) {
        List<CareAssignment> before = assignmentRepository.findCurrentByWorker(worker);
        Set<Long> ids = Stream.concat(before.stream().map(CareAssignment::getRecipient), targets.stream())
                .map(CareRecipient::getId).collect(Collectors.toSet());
        if (!ids.isEmpty() && recipientRepository.findAllByIdForUpdate(ids).size() != ids.size()) {
            throw CareHandler.ASSIGNMENTS_CHANGED;
        }

        // 잠금을 기다리는 동안 다른 담당자에게 옮겼다가 돌아온 경우도 배정 이력 ID가 달라진다.
        List<CareAssignment> current = assignmentRepository.findCurrentByWorkerForUpdate(worker);
        if (!assignmentIds(before).equals(assignmentIds(current))) {
            throw CareHandler.ASSIGNMENTS_CHANGED;
        }
        return current;
    }

    private static Set<Long> assignmentIds(List<CareAssignment> assignments) {
        return assignments.stream().map(CareAssignment::getId).collect(Collectors.toSet());
    }
}
