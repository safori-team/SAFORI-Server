package com.safori.api.worker;

import com.safori.api.common.service.OrganizationMembers;
import com.safori.api.recipient.service.OrganizationRecipients;
import com.safori.api.worker.dto.ReplaceManagerRecipientsRequest;
import com.safori.api.worker.service.WorkerAssignmentUseCase;
import com.safori.domain.access.policy.BackofficeActor;
import com.safori.domain.care.entity.CareAssignment;
import com.safori.domain.care.entity.CareRecipient;
import com.safori.domain.care.exception.CareHandler;
import com.safori.domain.care.repository.CareAssignmentRepository;
import com.safori.domain.care.repository.CareRecipientRepository;
import com.safori.domain.care.service.CareRelationDomainService;
import com.safori.domain.organization.entity.OrganizationMember;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class WorkerAssignmentUseCaseTest {

    @ParameterizedTest(name = "잠금 대기 중 다른 담당자로 옮긴 배정을 해제하지 않는다 (원래 담당자로 재배정 = {0})")
    @ValueSource(booleans = {false, true})
    void stopsWhenAssignmentChangesWhileWaitingForRecipientLock(boolean assignedBack) {
        OrganizationMembers members = mock(OrganizationMembers.class);
        CareRelationDomainService relations = mock(CareRelationDomainService.class);
        CareAssignmentRepository assignments = mock(CareAssignmentRepository.class);
        CareRecipientRepository recipients = mock(CareRecipientRepository.class);
        WorkerAssignmentUseCase useCase = new WorkerAssignmentUseCase(
                members, mock(OrganizationRecipients.class), relations, assignments, recipients);
        BackofficeActor actor = mock(BackofficeActor.class);
        OrganizationMember worker = mock(OrganizationMember.class);
        CareRecipient recipient = CareRecipient.builder().id(1L).publicId("r1").build();
        CareAssignment original = CareAssignment.builder().id(10L).recipient(recipient).worker(worker).build();
        CareAssignment next = CareAssignment.builder().id(11L).recipient(recipient).worker(worker).build();

        given(members.worker(actor, "manager")).willReturn(worker);
        given(assignments.findCurrentByWorker(worker)).willReturn(List.of(original));
        given(recipients.findAllByIdForUpdate(Set.of(1L))).willReturn(List.of(recipient));
        given(assignments.findCurrentByWorkerForUpdate(worker)).willReturn(assignedBack ? List.of(next) : List.of());

        // 이전 앱처럼 예상 목록을 보내지 않은 요청도 잠금 전후의 배정 변경은 확인한다.
        var request = new ReplaceManagerRecipientsRequest(List.of(), null, null);
        assertThatThrownBy(() -> useCase.replace(actor, "manager", request))
                .isSameAs(CareHandler.ASSIGNMENTS_CHANGED);
        InOrder order = inOrder(assignments, recipients);
        order.verify(assignments).findCurrentByWorker(worker);
        order.verify(recipients).findAllByIdForUpdate(Set.of(1L));
        order.verify(assignments).findCurrentByWorkerForUpdate(worker);
        verifyNoInteractions(relations);
    }
}
