package com.safori.domain.access.policy;

import com.safori.domain.access.entity.DataScope;

import java.util.List;
import java.util.Set;

/** 현황 목록과 집계에 동일하게 적용할 대상자 범위. 한 대상자에 대해 모든 필수 권한이 있어야 한다. */
public record StatusBoardScope(Long organizationId, Long organizationMemberId, boolean organizationWide,
                               boolean includesAssigned, boolean includesLinked, boolean requiresBoth) {

    public static StatusBoardScope organization(Long organizationId) {
        return new StatusBoardScope(organizationId, null, true, false, false, false);
    }

    static StatusBoardScope none() {
        return new StatusBoardScope(null, null, false, false, false, false);
    }

    static StatusBoardScope intersect(Long organizationId, Long memberId, List<Set<DataScope>> scopes) {
        if (scopes.isEmpty() || scopes.stream().anyMatch(Set::isEmpty)) {
            return none();
        }
        // 기관 전체 권한은 다른 권한의 배정·연결 범위를 제한하지 않는다.
        var restricted = scopes.stream().filter(s -> !s.contains(DataScope.ORGANIZATION)).toList();
        if (restricted.isEmpty()) {
            return organization(organizationId);
        }
        boolean assigned = restricted.stream().allMatch(s -> s.contains(DataScope.ASSIGNED_RECIPIENT));
        boolean linked = restricted.stream().allMatch(s -> s.contains(DataScope.LINKED_RECIPIENT));
        // 한 권한은 배정, 다른 권한은 연결로만 받았다면 두 관계가 모두 있는 대상자만 허용한다.
        return new StatusBoardScope(organizationId, memberId, false, assigned, linked, !assigned && !linked);
    }

    public boolean isEmpty() {
        return !organizationWide && !includesAssigned && !includesLinked && !requiresBoth;
    }
}
