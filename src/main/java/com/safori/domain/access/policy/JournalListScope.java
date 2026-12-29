package com.safori.domain.access.policy;

import com.safori.domain.access.entity.DataScope;
import com.safori.domain.access.entity.PermissionCode;

import java.util.Set;

/** 목록과 총건수에 함께 적용할 조건. 직원의 세 조회 권한이 같은 대상자에게 적용돼야 한다. */
public record JournalListScope(Long organizationId, Long organizationMemberId, boolean organizationWide,
                               boolean includesAssigned, boolean includesLinked, boolean requiresBoth) {

    private static final Set<PermissionCode> STAFF_READ = Set.of(
            PermissionCode.WORK_LOG_READ, PermissionCode.CARE_REASON_READ, PermissionCode.WORK_LOG_HISTORY_READ);

    static JournalListScope none() {
        return new JournalListScope(null, null, false, false, false, false);
    }

    static JournalListScope staff(Long organizationId, Long memberId, EffectivePermissions permissions) {
        if (!permissions.permissions().containsAll(STAFF_READ)) {
            return none();
        }
        var restricted = STAFF_READ.stream().map(permissions::scopesOf)
                .filter(scopes -> !scopes.contains(DataScope.ORGANIZATION)).toList();
        if (restricted.isEmpty()) {
            return new JournalListScope(organizationId, memberId, true, false, false, false);
        }
        boolean assigned = restricted.stream().allMatch(scopes -> scopes.contains(DataScope.ASSIGNED_RECIPIENT));
        boolean linked = restricted.stream().allMatch(scopes -> scopes.contains(DataScope.LINKED_RECIPIENT));
        // 배정으로만 받은 권한과 연결로만 받은 권한이 섞이면 두 관계가 모두 필요하다.
        boolean both = !assigned && !linked && restricted.stream().allMatch(scopes ->
                scopes.contains(DataScope.ASSIGNED_RECIPIENT) || scopes.contains(DataScope.LINKED_RECIPIENT));
        return new JournalListScope(organizationId, memberId, false, assigned, linked, both);
    }

    public static JournalListScope guardian(RecipientAccessScope scope) {
        return scope.includesLinked()
                ? new JournalListScope(scope.organizationId(), scope.organizationMemberId(), false, false, true, false)
                : none();
    }

    public boolean isEmpty() {
        return !organizationWide && !includesAssigned && !includesLinked && !requiresBoth;
    }
}
