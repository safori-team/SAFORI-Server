package com.safori.domain.access.policy;

import com.safori.domain.access.entity.DataScope;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static com.safori.domain.access.entity.DataScope.ASSIGNED_RECIPIENT;
import static com.safori.domain.access.entity.DataScope.LINKED_RECIPIENT;
import static com.safori.domain.access.entity.DataScope.ORGANIZATION;
import static com.safori.domain.access.entity.PermissionCode.CARE_REASON_READ;
import static com.safori.domain.access.entity.PermissionCode.GUARDIAN_STATUS_READ;
import static com.safori.domain.access.entity.PermissionCode.WORK_LOG_HISTORY_READ;
import static com.safori.domain.access.entity.PermissionCode.WORK_LOG_READ;
import static org.assertj.core.api.Assertions.assertThat;

class JournalListScopeTest {

    @Test
    void missingStaffPermissionCannotBeReplacedByGuardianPermission() {
        var grants = new EffectivePermissions(Map.of(
                WORK_LOG_READ, Set.of(ORGANIZATION),
                WORK_LOG_HISTORY_READ, Set.of(ORGANIZATION),
                GUARDIAN_STATUS_READ, Set.of(LINKED_RECIPIENT)));
        assertThat(JournalListScope.staff(1L, 2L, grants).isEmpty()).isTrue();
    }

    @Test
    void organizationAccessDoesNotOverrideRestrictedHistory() {
        var scope = staff(Set.of(ORGANIZATION), Set.of(ORGANIZATION), Set.of(ASSIGNED_RECIPIENT));
        assertThat(scope.organizationWide()).isFalse();
        assertThat(scope.includesAssigned()).isTrue();
        assertThat(scope.includesLinked()).isFalse();
        assertThat(scope.requiresBoth()).isFalse();
    }

    @Test
    void separateGrantsRequireBothRelationsWithSameRecipient() {
        var scope = staff(Set.of(ASSIGNED_RECIPIENT), Set.of(LINKED_RECIPIENT), Set.of(ORGANIZATION));
        assertThat(scope.requiresBoth()).isTrue();
        assertThat(scope.isEmpty()).isFalse();
        assertThat(scope.includesAssigned()).isFalse();
        assertThat(scope.includesLinked()).isFalse();
    }

    @Test
    void multipleScopesForOnePermissionAllowEitherRelation() {
        var scope = staff(Set.of(ASSIGNED_RECIPIENT, LINKED_RECIPIENT), Set.of(ORGANIZATION), Set.of(ORGANIZATION));
        assertThat(scope.includesAssigned()).isTrue();
        assertThat(scope.includesLinked()).isTrue();
        assertThat(scope.requiresBoth()).isFalse();
        assertThat(scope.organizationWide()).isFalse();
    }

    private JournalListScope staff(Set<DataScope> workLog, Set<DataScope> reason, Set<DataScope> history) {
        return JournalListScope.staff(1L, 2L, new EffectivePermissions(Map.of(
                WORK_LOG_READ, workLog, CARE_REASON_READ, reason, WORK_LOG_HISTORY_READ, history)));
    }
}
