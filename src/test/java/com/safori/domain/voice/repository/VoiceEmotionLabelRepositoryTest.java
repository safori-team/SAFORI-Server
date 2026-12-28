package com.safori.domain.voice.repository;

import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.entity.Voice.AnalysisStatus;
import com.safori.domain.voice.entity.VoiceEmotionLabel;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 감정 구슬에 표시할 레이블을 조회하고 분석 결과로 교체하는 동작을 검증한다.
 *
 * <p>소분류 응답 반영은 같은 트랜잭션에서 라벨을 교체한 뒤 요청 원장과 일기를 마감한다.
 * 벌크 삭제에 {@code clearAutomatically = true}가 붙어 있으면 그 시점에 컨텍스트가 비워져
 * 호출측이 들고 있던 LAZY 프록시가 detach되고, 이후 프록시를 만지는 순간
 * {@code LazyInitializationException}으로 응답이 영원히 반영되지 않는다(ACK도 못 해 재수신
 * 루프가 된다). 어댑터를 mock으로 세운 단위 테스트로는 잡히지 않아 여기서 고정한다.
 */
@DataJpaTest
class VoiceEmotionLabelRepositoryTest {

    @Autowired VoiceEmotionLabelRepository repository;
    @Autowired EntityManager em;

    @Test
    @DisplayName("감정 구슬의 일기 수와 평균 강도에는 분석이 끝난 일기만 반영한다")
    void monthlyStatsExcludeUnfinishedLabels() {
        User owner = persistUser("owner");
        persistDiary(owner, "2026-01-01", AnalysisStatus.COMPLETED, "joy", 500);
        persistDiary(owner, "2026-01-02", AnalysisStatus.COMPLETED, "joy", 900);
        persistDiary(owner, "2026-01-03", AnalysisStatus.PROCESSING, "joy", 100);
        persistDiary(owner, "2026-01-04", AnalysisStatus.FAILED, "joy", 200);
        persistDiary(owner, "2026-01-05", AnalysisStatus.PROCESSING, "pride", 800);
        persistDiary(owner, "2026-02-01", AnalysisStatus.COMPLETED, "joy", 100);
        persistDiary(persistUser("other"), "2026-01-01", AnalysisStatus.COMPLETED, "joy", 100);

        assertThat(repository.findMonthlyLabelStats("owner", 2026, 1))
                .singleElement()
                .satisfies(row -> assertThat(row).containsExactly("joy", "happy", 2L, 700.0));
    }

    @Test
    @DisplayName("선택한 구슬에는 본인의 해당 월과 레이블에 맞는 분석 완료 일기만 최신순으로 표시한다")
    void labelDiariesRespectOwnerMonthLabelAndStatus() {
        User owner = persistUser("owner");
        Voice first = persistDiary(owner, "2026-01-01", AnalysisStatus.COMPLETED, "joy", 500);
        Voice last = persistDiary(owner, "2026-01-31", AnalysisStatus.COMPLETED, "joy", 900);
        persistDiary(owner, "2026-01-03", AnalysisStatus.PROCESSING, "joy", 100);
        persistDiary(owner, "2026-01-04", AnalysisStatus.FAILED, "joy", 200);
        persistDiary(owner, "2026-01-05", AnalysisStatus.COMPLETED, "pride", 800);
        persistDiary(owner, "2026-02-01", AnalysisStatus.COMPLETED, "joy", 100);
        persistDiary(persistUser("other"), "2026-01-01", AnalysisStatus.COMPLETED, "joy", 100);

        assertThat(repository.findVoicesByLabel("owner", "joy", 2026, 1))
                .extracting(Voice::getId)
                .containsExactly(last.getId(), first.getId());
    }

    @Test
    @DisplayName("미리 저장한 레이블은 분석이 끝나면 구슬과 관련 일기에 함께 나타난다")
    void provisionalLabelAppearsAfterCompletion() {
        Voice diary = persistDiary(persistUser("owner"), "2026-01-01", AnalysisStatus.PROCESSING, "joy", 500);

        assertThat(repository.findByVoice_Id(diary.getId())).hasSize(1);
        assertThat(repository.findMonthlyLabelStats("owner", 2026, 1)).isEmpty();
        assertThat(repository.findVoicesByLabel("owner", "joy", 2026, 1)).isEmpty();

        diary.markAnalysisCompleted();

        assertThat(repository.findMonthlyLabelStats("owner", 2026, 1))
                .singleElement()
                .satisfies(row -> assertThat(row).containsExactly("joy", "happy", 1L, 500.0));
        assertThat(repository.findVoicesByLabel("owner", "joy", 2026, 1))
                .extracting(Voice::getId)
                .containsExactly(diary.getId());
    }

    @Test
    @DisplayName("벌크 삭제 후에도 호출측 LAZY 프록시가 살아 있다")
    void bulkDeleteKeepsCallerPersistenceContext() {
        Long voiceId = persistVoiceWithLabel();
        em.flush();
        em.clear();

        // 응답 반영 경로가 request.getVoice()로 받는 것과 같은 미초기화 프록시.
        Voice proxy = em.getReference(Voice.class, voiceId);

        repository.deleteAllByVoiceIdInBulk(voiceId);

        assertThatCode(proxy::markAnalysisCompleted).doesNotThrowAnyException();
        assertThat(em.contains(proxy)).isTrue();
    }

    @Test
    @DisplayName("같은 트랜잭션에서 삭제 → 재삽입해도 uq_vel_voice_label을 위반하지 않는다")
    void deleteThenReinsertSameLabel() {
        Long voiceId = persistVoiceWithLabel();
        em.flush();
        em.clear();

        Voice voice = em.getReference(Voice.class, voiceId);

        repository.deleteAllByVoiceIdInBulk(voiceId);
        repository.saveAll(List.of(label(voice, "joy", 900)));

        assertThatCode(em::flush).doesNotThrowAnyException();
        assertThat(repository.findByVoice_Id(voiceId))
                .singleElement()
                .satisfies(saved -> assertThat(saved.getIntensityX1000()).isEqualTo(900));
    }

    private User persistUser(String username) {
        User user = User.builder().username(username).build();
        em.persist(user);
        return user;
    }

    private Voice persistDiary(User owner, String date, AnalysisStatus status, String name, int intensity) {
        Voice voice = Voice.builder()
                .user(owner)
                .analysisStatus(status)
                .build();
        em.persist(voice);
        em.persist(label(voice, name, intensity));
        // 전체 테스트에서 JPA 감사 기능이 작성일을 현재 시각으로 덮어써도 조회 월을 고정한다.
        em.flush();
        em.createNativeQuery("UPDATE voice SET created_date = ?1 WHERE voice_id = ?2")
                .setParameter(1, LocalDate.parse(date).atStartOfDay())
                .setParameter(2, voice.getId())
                .executeUpdate();
        em.refresh(voice);
        return voice;
    }

    private Long persistVoiceWithLabel() {
        Voice voice = Voice.builder()
                .voiceKey("voices/test.m4a")
                .voiceTitle("테스트 일기")
                .duration(10)
                .sampleRate(44100)
                .bitRate(128000)
                .analysisStatus(Voice.AnalysisStatus.PROCESSING)
                .build();
        em.persist(voice);
        em.persist(label(voice, "joy", 500));
        return voice.getId();
    }

    private VoiceEmotionLabel label(Voice voice, String label, int intensity) {
        return VoiceEmotionLabel.builder()
                .voice(voice)
                .category("happy")
                .label(label)
                .intensityX1000(intensity)
                .build();
    }
}
