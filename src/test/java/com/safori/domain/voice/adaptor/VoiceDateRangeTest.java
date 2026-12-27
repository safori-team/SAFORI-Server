package com.safori.domain.voice.adaptor;

import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.Voice;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(VoiceAdaptorImpl.class)
class VoiceDateRangeTest {

    @Autowired VoiceAdaptor adaptor;
    @Autowired EntityManager em;

    @Test
    @DisplayName("자정에 쓴 일기는 전날 목록에 섞이지 않고 작성일에만 나온다")
    void midnightBelongsOnlyToItsOwnDay() {
        User owner = user("owner");
        LocalDate day = LocalDate.of(2026, 12, 31);
        LocalDateTime nextMidnight = day.plusDays(1).atStartOfDay();
        Long first = diary(owner, day.atStartOfDay());
        Long last = diary(owner, nextMidnight.minusNanos(1_000));
        Long next = diary(owner, nextMidnight);
        em.clear();

        assertThat(adaptor.queryByUsernameAndCreatedAt("owner", day))
                .extracting(Voice::getId).containsExactlyInAnyOrder(first, last);
        assertThat(adaptor.queryByUsernameAndCreatedAt("owner", day.plusDays(1)))
                .extracting(Voice::getId).containsExactly(next);
    }

    @Test
    @DisplayName("다른 사용자만 일기를 쓴 날에는 빈 목록을 반환한다")
    void returnsEmptyWhenOnlyAnotherUserWrote() {
        LocalDate day = LocalDate.of(2026, 7, 17);
        User owner = user("owner");
        diary(owner, day.minusDays(1).atTime(23, 59));
        diary(user("other"), day.atTime(12, 0));
        em.clear();

        assertThat(adaptor.queryByUsernameAndCreatedAt("owner", day)).isEmpty();
    }

    private User user(String username) {
        User user = User.builder().username(username).userUuid(UUID.randomUUID().toString())
                .role(Role.USER).password("pw").name(username).build();
        em.persist(user);
        return user;
    }

    private Long diary(User owner, LocalDateTime createdDate) {
        Voice voice = Voice.builder().user(owner).voiceKey("key-" + UUID.randomUUID())
                .analysisStatus(Voice.AnalysisStatus.PROCESSING).build();
        em.persist(voice);
        em.flush();
        adaptor.backdateCreatedDate(voice.getId(), createdDate);
        return voice.getId();
    }
}
