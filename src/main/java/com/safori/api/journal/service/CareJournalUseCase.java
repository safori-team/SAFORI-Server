package com.safori.api.journal.service;

import com.safori.api.common.dto.PagedResponse;
import com.safori.api.journal.dto.JournalDetailResponse;
import com.safori.api.journal.dto.JournalFormResponse;
import com.safori.api.journal.dto.JournalListResponse;
import com.safori.api.journal.dto.JournalSummary;
import com.safori.api.journal.dto.WriteJournalRequest;
import com.safori.api.recipient.dto.RecipientDetailResponse;
import com.safori.api.recipient.service.OrganizationRecipients;
import com.safori.api.common.service.OrganizationMembers;
import com.safori.common.annotation.UseCase;
import com.safori.common.exception.ErrorStatus;
import com.safori.common.exception.GeneralException;
import com.safori.domain.access.entity.DataScope;
import com.safori.domain.access.entity.PermissionCode;
import com.safori.domain.access.policy.BackofficeAccessPolicy;
import com.safori.domain.access.policy.BackofficeActor;
import com.safori.domain.access.policy.RecipientAccessScope;
import com.safori.domain.care.entity.CareJournal;
import com.safori.domain.care.entity.CareJournalSelection;
import com.safori.domain.care.entity.CareRecipient;
import com.safori.domain.care.entity.JournalOption;
import com.safori.domain.care.exception.CareHandler;
import com.safori.domain.care.model.JournalListRow;
import com.safori.domain.care.model.JournalSelectionInput;
import com.safori.domain.care.repository.CareJournalRepository;
import com.safori.domain.care.repository.CareJournalSelectionRepository;
import com.safori.domain.care.repository.GuardianRecipientLinkRepository;
import com.safori.domain.care.repository.JournalOptionGroupRepository;
import com.safori.domain.care.repository.JournalOptionRepository;
import com.safori.domain.care.service.CareJournalDomainService;
import com.safori.domain.user.adaptor.UserAdaptor;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.safori.domain.care.service.JournalFormSeeder.ACTION;
import static com.safori.domain.care.service.JournalFormSeeder.FOLLOW_UP;
import static com.safori.domain.care.service.JournalFormSeeder.METHOD;
import static com.safori.domain.care.service.JournalFormSeeder.RESULT;

/**
 * 일지 폼·등록·상세, 그리고 대상자 상세의 최근 조치 기록.
 */
@UseCase
@RequiredArgsConstructor
public class CareJournalUseCase {

    /** 대상자 상세에 보이는 최근 조치 기록 수. */
    static final int RECENT_LIMIT = 20;

    /** 일지 목록 기본 조회 기간(일). */
    static final int DEFAULT_PERIOD_DAYS = 30;

    private final OrganizationRecipients organizationRecipients;
    private final OrganizationMembers organizationMembers;
    private final CareJournalDomainService journalDomainService;
    private final CareJournalRepository journalRepository;
    private final CareJournalSelectionRepository selectionRepository;
    private final GuardianRecipientLinkRepository linkRepository;
    private final JournalOptionGroupRepository groupRepository;
    private final JournalOptionRepository optionRepository;
    private final UserAdaptor userAdaptor;
    private final BackofficeAccessPolicy accessPolicy;

    @Transactional(readOnly = true)
    public JournalFormResponse form() {
        List<JournalOption> options = optionRepository.findActiveWithGroup();
        return new JournalFormResponse(groupRepository.findAllByOrderBySortOrderAsc().stream()
                .map(group -> new JournalFormResponse.Group(group.getCode(), group.getLabel(), group.getSelection(),
                        group.isRequired(), formOptions(options.stream()
                                .filter(o -> o.getGroup().getCode().equals(group.getCode())).toList(), null)))
                .toList());
    }

    @Transactional
    public JournalDetailResponse write(BackofficeActor actor, String careRecipientId, WriteJournalRequest request) {
        CareRecipient recipient = organizationRecipients.getForCurrentWorker(actor, careRecipientId);
        CareJournal journal = journalDomainService.write(recipient, organizationMembers.actorOf(actor),
                request.confirmedAt(),
                request.selections().stream().map(s -> new JournalSelectionInput(s.optionCode(), s.text())).toList(),
                request.memo(), request.guardianVisible());
        return detail(recipient, journal, journal.getSelections());
    }

    /** 업무일지 조회 권한이 없는 구성원(보호자)은 보호자 공개 일지만 열 수 있다. 비공개면 없는 일지로 본다. */
    @Transactional(readOnly = true)
    public JournalDetailResponse get(BackofficeActor actor, String careRecipientId, String journalId) {
        CareRecipient recipient = organizationRecipients.get(actor, careRecipientId);
        CareJournal journal = journalOf(recipient, journalId);
        if (!journal.isGuardianVisible() && !canReadWorkLog(actor, recipient)) {
            throw CareHandler.JOURNAL_NOT_FOUND;
        }
        return detail(recipient, journal, selectionRepository.findByJournals(List.of(journal)));
    }

    /** 보호자 전용 경로에서는 직원 조회 권한이 있어도 비공개 일지를 열 수 없다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JournalDetailResponse getForGuardian(BackofficeActor actor, String careRecipientId, String journalId) {
        CareRecipient recipient = requireLinkedRecipient(actor, guardianScope(actor), careRecipientId);
        CareJournal journal = journalOf(recipient, journalId);
        if (!journal.isGuardianVisible()) {
            throw CareHandler.JOURNAL_NOT_FOUND;
        }
        return detail(recipient, journal, selectionRepository.findByJournals(List.of(journal)));
    }

    /** 일지 상세의 보호자 공개 토글. */
    @Transactional
    public JournalDetailResponse changeGuardianVisible(BackofficeActor actor, String careRecipientId, String journalId,
                                                       boolean guardianVisible) {
        CareRecipient recipient = organizationRecipients.get(actor, careRecipientId);
        CareJournal journal = journalOf(recipient, journalId);
        journal.changeGuardianVisible(guardianVisible);
        return detail(recipient, journal, selectionRepository.findByJournals(List.of(journal)));
    }

    /** 업무일지 조회 권한이 그 대상자 범위에 있는지(관리자 기관 전체, 담당자 현재 배정). */
    public boolean canReadWorkLog(BackofficeActor actor, CareRecipient recipient) {
        return accessPolicy.canAccessRecipient(actor.organizationMemberId(), PermissionCode.WORK_LOG_READ,
                recipient.getId());
    }

    /**
     * 일지 목록 범위. 업무일지 조회(WORK_LOG_READ) 범위와 보호자 공개 조회(GUARDIAN_STATUS_READ) 범위를 합친다.
     * 연결 범위(보호자)로 보는 일지는 쿼리가 보호자 공개 일지로 한정한다.
     */
    private RecipientAccessScope journalScope(BackofficeActor actor) {
        RecipientAccessScope workLog = accessPolicy.recipientScope(actor.organizationMemberId(), PermissionCode.WORK_LOG_READ);
        RecipientAccessScope guardian = accessPolicy.recipientScope(actor.organizationMemberId(),
                PermissionCode.GUARDIAN_STATUS_READ);
        Set<DataScope> scopes = EnumSet.noneOf(DataScope.class);
        scopes.addAll(workLog.scopes());
        scopes.addAll(guardian.scopes());
        RecipientAccessScope base = workLog.organizationId() != null ? workLog : guardian;
        return new RecipientAccessScope(base.organizationId(), base.organizationMemberId(), scopes);
    }

    private CareJournal journalOf(CareRecipient recipient, String journalId) {
        return journalRepository.findByRecipientAndPublicId(recipient, journalId)
                .orElseThrow(() -> CareHandler.JOURNAL_NOT_FOUND);
    }

    /**
     * 대상자 상세의 최근 조치 기록(확인 일시 최신순). 선택 항목은 한 번에 읽는다.
     *
     * @param publicOnly 보호자 공개 일지만 (업무일지 조회 권한이 없는 구성원)
     */
    @Transactional(readOnly = true)
    public List<JournalSummary> recent(CareRecipient recipient, boolean publicOnly) {
        PageRequest page = PageRequest.of(0, RECENT_LIMIT);
        List<CareJournal> journals = publicOnly
                ? journalRepository.findByRecipientAndGuardianVisibleTrueOrderByConfirmedAtDescIdDesc(recipient, page)
                : journalRepository.findByRecipientOrderByConfirmedAtDescIdDesc(recipient, page);
        if (journals.isEmpty()) {
            return List.of();
        }
        Map<Long, List<CareJournalSelection>> selections = selectionRepository.findByJournals(journals).stream()
                .collect(Collectors.groupingBy(s -> s.getJournal().getId()));
        return journals.stream().map(journal -> {
            List<CareJournalSelection> chosen = selections.getOrDefault(journal.getId(), List.of());
            return new JournalSummary(journal.getPublicId(), journal.getConfirmedAt(), journal.getStatusCodeSnapshot(),
                    journal.getWriter().getAccount().getName(), first(chosen, METHOD), first(chosen, RESULT),
                    labels(chosen, ACTION), labels(chosen, FOLLOW_UP));
        }).toList();
    }

    /**
     * 일지 목록. 범위는 요청한 구성원의 권한 범위(관리자 기관 전체, 담당자 본인 배정)다.
     * 기간을 비우면 최근 30일(오늘 포함)이다.
     */
    @Transactional(readOnly = true)
    public JournalListResponse list(BackofficeActor actor, String keyword, String managerId, LocalDate from,
                                    LocalDate to, int page, int size) {
        return list(journalScope(actor), null, keyword, managerId, from, to, page, size);
    }

    /** 빈 목록과 연결 변경을 구분하도록 연결 확인과 일지 조회에 같은 스냅샷을 쓴다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JournalListResponse listForGuardian(BackofficeActor actor, String expectedCareRecipientId, LocalDate from,
                                               LocalDate to, int page, int size) {
        RecipientAccessScope linked = guardianScope(actor);
        Long recipientId = expectedCareRecipientId == null ? null
                : requireLinkedRecipient(actor, linked, expectedCareRecipientId).getId();
        return list(linked, recipientId, null, null, from, to, page, size);
    }

    /** 보호자 화면은 직원 권한과 합치지 않고 현재 연결 범위만 사용한다. */
    private RecipientAccessScope guardianScope(BackofficeActor actor) {
        RecipientAccessScope guardian = accessPolicy.recipientScope(actor.organizationMemberId(),
                PermissionCode.GUARDIAN_STATUS_READ);
        return guardian.includesLinked()
                ? new RecipientAccessScope(guardian.organizationId(), guardian.organizationMemberId(),
                        Set.of(DataScope.LINKED_RECIPIENT))
                : RecipientAccessScope.none();
    }

    private CareRecipient requireLinkedRecipient(BackofficeActor actor, RecipientAccessScope linked, String expectedId) {
        if (linked.isEmpty()) {
            throw new GeneralException(ErrorStatus._FORBIDDEN);
        }
        return linkRepository.findFirstByGuardianAndEndedAtIsNull(organizationMembers.actorOf(actor))
                .filter(link -> linked.organizationId().equals(link.getOrganization().getId()))
                .map(link -> link.getRecipient())
                .filter(CareRecipient::isActive)
                .filter(r -> linked.organizationId().equals(r.getOrganization().getId()))
                .filter(r -> expectedId.equals(r.getPublicId()))
                .orElseThrow(() -> new GeneralException(ErrorStatus._FORBIDDEN));
    }

    private JournalListResponse list(RecipientAccessScope scope, Long recipientId, String keyword, String managerId,
                                     LocalDate from, LocalDate to, int page, int size) {
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.minusDays(DEFAULT_PERIOD_DAYS - 1);
        if (start.isAfter(end)) {
            throw CareHandler.JOURNAL_INVALID_PERIOD;
        }
        PageRequest pageable = PageRequest.of(page - 1, size);
        if (scope.isEmpty()) {
            return new JournalListResponse(start, end, PagedResponse.from(Page.empty(pageable)));
        }

        Page<JournalListRow> rows = journalRepository.findJournals(scope.organizationId(),
                scope.organizationMemberId(), scope.organizationWide(), scope.includesAssigned(),
                scope.includesLinked(), recipientId, StringUtils.hasText(keyword) ? keyword.trim() : null,
                StringUtils.hasText(managerId) ? managerId : null,
                start.atStartOfDay(), end.plusDays(1).atStartOfDay(), pageable);
        Map<Long, List<CareJournalSelection>> selections = rows.isEmpty() ? Map.of()
                : selectionRepository.findByJournalIds(rows.map(JournalListRow::id).toList()).stream()
                        .collect(Collectors.groupingBy(s -> s.getJournal().getId()));
        return new JournalListResponse(start, end, PagedResponse.from(rows.map(row -> {
            List<CareJournalSelection> chosen = selections.getOrDefault(row.id(), List.of());
            return new JournalListResponse.Item(row.journalPublicId(), row.recipientPublicId(), row.recipientName(),
                    row.confirmedAt(), row.statusCode(), row.reasonMessage(), row.processingStatus(),
                    first(chosen, METHOD), first(chosen, RESULT), row.writerName());
        })));
    }

    private JournalDetailResponse detail(CareRecipient recipient, CareJournal journal,
                                         List<CareJournalSelection> selections) {
        String recipientName = recipient.getUserId() == null ? null
                : userAdaptor.queryUserById(recipient.getUserId()).getName();
        Map<String, List<CareJournalSelection>> byGroup = selections.stream()
                .collect(Collectors.groupingBy(s -> s.getOption().getGroup().getCode()));
        List<JournalDetailResponse.Section> sections = groupRepository.findAllByOrderBySortOrderAsc().stream()
                .filter(group -> byGroup.containsKey(group.getCode()))
                .map(group -> new JournalDetailResponse.Section(group.getCode(), group.getLabel(),
                        items(byGroup.get(group.getCode()), null)))
                .toList();
        return new JournalDetailResponse(journal.getPublicId(), recipient.getPublicId(), recipientName,
                journal.getWriter().getAccount().getName(), journal.getStatusCodeSnapshot(),
                journal.getProcessingStatusSnapshot(), RecipientDetailResponse.Reason.of(journal.getRecord()),
                journal.getConfirmedAt(), journal.getCreatedDate(),
                journal.isGuardianVisible(), journal.getMemo(), sections);
    }

    /** 고른 항목을 부모-자식 트리로. 부모 코드가 {@code parentCode}인 항목들이 한 단계다. */
    private static List<JournalDetailResponse.Item> items(List<CareJournalSelection> selections, String parentCode) {
        return selections.stream()
                .filter(s -> Objects.equals(parentCodeOf(s.getOption()), parentCode))
                .map(s -> new JournalDetailResponse.Item(s.getOption().getCode(), s.getLabelSnapshot(), s.getText(),
                        items(selections, s.getOption().getCode())))
                .toList();
    }

    private static List<JournalFormResponse.Option> formOptions(List<JournalOption> options, String parentCode) {
        return options.stream()
                .filter(o -> Objects.equals(parentCodeOf(o), parentCode))
                .map(o -> new JournalFormResponse.Option(o.getCode(), o.getLabel(), o.isExclusive(), o.isTextInput(),
                        formOptions(options, o.getCode())))
                .toList();
    }

    private static String parentCodeOf(JournalOption option) {
        return option.getParent() == null ? null : option.getParent().getCode();
    }

    private static String first(List<CareJournalSelection> selections, String groupCode) {
        List<String> labels = labels(selections, groupCode);
        return labels.isEmpty() ? null : labels.get(0);
    }

    private static List<String> labels(List<CareJournalSelection> selections, String groupCode) {
        return selections.stream()
                .filter(s -> s.getOption().getGroup().getCode().equals(groupCode) && s.getOption().getParent() == null)
                .map(CareJournalSelection::getLabelSnapshot)
                .toList();
    }
}
