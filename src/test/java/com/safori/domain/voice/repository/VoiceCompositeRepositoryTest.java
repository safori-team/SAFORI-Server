package com.safori.domain.voice.repository;

import com.safori.domain.emotion.entity.EmotionType;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.entity.VoiceComposite;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.LocalDateTime;
import java.util.UUID;

import static com.safori.domain.voice.entity.Voice.AnalysisStatus.COMPLETED;
import static com.safori.domain.voice.entity.Voice.AnalysisStatus.FAILED;
import static com.safori.domain.voice.entity.Voice.AnalysisStatus.PROCESSING;
import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class VoiceCompositeRepositoryTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 27, 0, 0);
    private static final LocalDateTime END = START.plusDays(7);

    @Autowired VoiceCompositeRepository repository;
    @Autowired EntityManager em;

    @Test
    @DisplayName("기간별 통계는 본인이 기간 안에 작성하고 분석을 마친 일기만 집계한다")
    void onlyCompletedDiariesByAuthorAndWritingDate() {
        User author = user("author");
        diary(author, COMPLETED, START.minusSeconds(1));
        Long first = diary(author, COMPLETED, START);
        diary(author, PROCESSING, START.plusDays(1));
        diary(author, FAILED, START.plusDays(2));
        Long last = diary(author, COMPLETED, END.minusSeconds(1));
        diary(author, COMPLETED, END);
        diary(user("other"), COMPLETED, START);

        assertThat(repository.findByUsernameAndDiaryDateRange(author.getUsername(), START, END))
                .extracting(row -> row.getVoice().getId())
                .containsExactlyInAnyOrder(first, last);
    }

    @Test
    @DisplayName("주간 알림 대상은 그 주에 쓴 일기 중 분석이 끝난 일기가 있는 사용자마다 한 번만 조회한다")
    void weeklyRecipientsRequireAtLeastOneCompletedDiaryInRange() {
        User author = user("author");
        diary(author, COMPLETED, START);
        diary(author, COMPLETED, END.minusSeconds(1));
        diary(user("pending"), PROCESSING, START);
        diary(user("failed"), FAILED, START);
        diary(user("before"), COMPLETED, START.minusSeconds(1));
        diary(user("after"), COMPLETED, END);

        assertThat(repository.findDistinctUserIdsByDiaryDateRange(START, END))
                .containsExactly(author.getId());
    }

    @Test
    @DisplayName("대표 감정이 먼저 저장돼도 소분류 분석을 마쳐야 통계와 주간 알림 대상에 포함된다")
    void becomesVisibleWhenAnalysisCompletes() {
        User author = user("author");
        Long id = diary(author, PROCESSING, START);

        assertThat(repository.findByUsernameAndDiaryDateRange(author.getUsername(), START, END)).isEmpty();
        assertThat(repository.findDistinctUserIdsByDiaryDateRange(START, END)).isEmpty();

        em.find(Voice.class, id).markAnalysisCompleted();
        em.flush();
        em.clear();

        assertThat(repository.findByUsernameAndDiaryDateRange(author.getUsername(), START, END))
                .extracting(row -> row.getVoice().getId())
                .containsExactly(id);
        assertThat(repository.findDistinctUserIdsByDiaryDateRange(START, END))
                .containsExactly(author.getId());
    }

    private User user(String name) {
        User user = User.builder()
                .userUuid(UUID.randomUUID().toString())
                .username(name).name(name).role(Role.USER).password("pw")
                .build();
        em.persist(user);
        return user;
    }

    private Long diary(User owner, Voice.AnalysisStatus status, LocalDateTime writtenAt) {
        Voice voice = Voice.builder()
                .user(em.getReference(User.class, owner.getId()))
                .voiceKey(UUID.randomUUID().toString())
                .voiceTitle("t").duration(10).sampleRate(16000).bitRate(128)
                .analysisStatus(status)
                .build();
        em.persist(voice);
        em.persist(VoiceComposite.builder()
                .voice(voice)
                .valenceX1000(0).arousalX1000(0).intensityX1000(0)
                .happyBps(0).sadBps(0).neutralBps(10000)
                .angryBps(0).anxietyBps(0).surpriseBps(0)
                .topEmotion(EmotionType.NEUTRAL)
                .build());
        em.flush();
        // 감사 필드 자동 입력 후 일기 작성일만 바꿔서 분석 시각과 구분한다.
        em.createNativeQuery("UPDATE voice SET created_date = ?1 WHERE voice_id = ?2")
                .setParameter(1, writtenAt)
                .setParameter(2, voice.getId())
                .executeUpdate();
        em.clear();
        return voice.getId();
    }
}
