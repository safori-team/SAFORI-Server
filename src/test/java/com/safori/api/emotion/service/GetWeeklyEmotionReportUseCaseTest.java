package com.safori.api.emotion.service;

import com.safori.api.emotion.dto.WeekDayEmotion;
import com.safori.domain.emotion.entity.EmotionType;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.VoiceComposite;
import com.safori.domain.voice.entity.WeeklyEmotionReport;
import com.safori.domain.voice.repository.WeeklyEmotionReportRepository;
import com.safori.infra.openai.OpenAiWeeklyReportClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class GetWeeklyEmotionReportUseCaseTest {

    @Mock UserAdaptor userAdaptor;
    @Mock WeeklyEmotionReportRepository weeklyEmotionReportRepository;
    @Mock OpenAiWeeklyReportClient openAiWeeklyReportClient;
    @Mock User user;
    @InjectMocks GetWeeklyEmotionReportUseCase useCase;

    private static final String NO_DATA_MESSAGE = "해당 주에는 감정분석 데이터가 없었습니다.";

    private static final List<WeekDayEmotion> DAYS = List.of(day(15, EmotionType.SAD), day(16, EmotionType.HAPPY));
    private static final List<WeekDayEmotion> AFTER_DELETION = List.of(day(15, null), day(16, EmotionType.HAPPY));

    private static WeekDayEmotion day(int date, EmotionType emotion) {
        return WeekDayEmotion.builder().date(LocalDate.of(2024, 1, date)).emotionType(emotion).build();
    }

    private final VoiceComposite older = VoiceComposite.builder()
            .id(10L).createdDate(LocalDateTime.of(2024, 1, 15, 9, 0)).build();
    private final VoiceComposite latest = VoiceComposite.builder()
            .id(11L).createdDate(LocalDateTime.of(2024, 1, 16, 9, 0)).build();
    private WeeklyEmotionReport stored;

    private void stubCache() {
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(user.getId()).willReturn(1L);
        given(weeklyEmotionReportRepository.findByUser_IdAndReportMonthAndReportWeek(1L, "2024-01", 3))
                .willAnswer(inv -> Optional.ofNullable(stored));
        given(weeklyEmotionReportRepository.save(any())).willAnswer(inv -> stored = inv.getArgument(0));
    }

    @Test
    @DisplayName("데이터 없고 캐시도 없음 - AI 호출 없이 NO_DATA 메시지 저장·반환")
    void execute_noDataNoCache_savesNoDataMessage() {
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(user.getId()).willReturn(1L);
        given(weeklyEmotionReportRepository.findByUser_IdAndReportMonthAndReportWeek(1L, "2024-01", 3))
                .willReturn(Optional.empty());
        given(weeklyEmotionReportRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        String msg = useCase.execute("user01", "2024-01", 3, List.of(), List.of());

        assertThat(msg).isEqualTo(NO_DATA_MESSAGE);
        verify(openAiWeeklyReportClient, never()).generateWeeklyReport(any(), any(), any());
        verify(weeklyEmotionReportRepository).save(any());
    }

    @Test
    @DisplayName("리포트 입력이 같으면 다시 생성하거나 저장하지 않는다")
    void execute_sameInput_returnsCached() {
        stubCache();
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any())).willReturn("첫 리포트");
        useCase.execute("user01", "2024-01", 3, DAYS, List.of(older, latest));

        List<WeekDayEmotion> sameDays = List.of(day(15, EmotionType.SAD), day(16, EmotionType.HAPPY));
        String msg = useCase.execute("user01", "2024-01", 3, sameDays, List.of(latest, older));

        assertThat(msg).isEqualTo("첫 리포트");
        verify(openAiWeeklyReportClient).generateWeeklyReport(any(), any(), any());
        verify(weeklyEmotionReportRepository).save(any());
    }

    @Test
    @DisplayName("최신 일기가 그대로여도 이전 일기를 삭제하면 리포트를 갱신한다")
    void execute_olderDiaryDeleted_refreshesOnce() {
        stubCache();
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willReturn("삭제 전 리포트", "삭제 후 리포트");
        useCase.execute("user01", "2024-01", 3, DAYS, List.of(older, latest));

        String msg = useCase.execute("user01", "2024-01", 3, AFTER_DELETION, List.of(latest));
        String repeated = useCase.execute("user01", "2024-01", 3, AFTER_DELETION, List.of(latest));

        assertThat(msg).isEqualTo("삭제 후 리포트");
        assertThat(repeated).isEqualTo(msg);
        verify(openAiWeeklyReportClient, times(2)).generateWeeklyReport(any(), any(), any());
        verify(weeklyEmotionReportRepository, times(2)).save(stored);
    }

    @Test
    @DisplayName("건수가 같아도 감정이나 호칭이 달라지면 리포트를 갱신한다")
    void execute_sameTotalDifferentInput_refreshes() {
        stubCache();
        given(user.getNickname()).willReturn("여름");
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willReturn("첫 리포트", "감정 수정", "호칭 수정");
        useCase.execute("user01", "2024-01", 3, DAYS, List.of(older, latest));

        List<WeekDayEmotion> changedDays = List.of(day(15, EmotionType.HAPPY), day(16, EmotionType.SAD));
        assertThat(useCase.execute("user01", "2024-01", 3, changedDays, List.of(older, latest)))
                .isEqualTo("감정 수정");
        given(user.getNickname()).willReturn("겨울");
        assertThat(useCase.execute("user01", "2024-01", 3, changedDays, List.of(older, latest)))
                .isEqualTo("호칭 수정");
    }

    @Test
    @DisplayName("입력 정보가 없는 기존 캐시는 최신 일기가 같아도 다시 생성한다")
    void execute_legacyCache_refreshes() {
        stubCache();
        stored = WeeklyEmotionReport.builder().latestVoiceCompositeId(11L).reportMessage("이전 리포트").build();
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any())).willReturn("새 리포트");

        assertThat(useCase.execute("user01", "2024-01", 3, DAYS, List.of(older, latest))).isEqualTo("새 리포트");
        verify(weeklyEmotionReportRepository).save(stored);
    }

    @Test
    @DisplayName("분석 결과에 대표 감정이 없으면 AI를 호출하지 않는다")
    void execute_noEmotions_returnsNoData() {
        stubCache();

        assertThat(useCase.execute("user01", "2024-01", 3, List.of(day(15, null), day(16, null)), List.of(latest))).isEqualTo(NO_DATA_MESSAGE);
        verify(openAiWeeklyReportClient, never()).generateWeeklyReport(any(), any(), any());
    }

    @Test
    @DisplayName("데이터 있고 캐시 없음 - AI 호출 후 신규 저장, AI 메시지 반환")
    void execute_hasDataNoCache_generatesAndSaves() {
        VoiceComposite vc = mock(VoiceComposite.class);
        given(vc.getId()).willReturn(100L);
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(user.getId()).willReturn(1L);
        given(user.getName()).willReturn("홍길동");
        given(weeklyEmotionReportRepository.findByUser_IdAndReportMonthAndReportWeek(1L, "2024-01", 3))
                .willReturn(Optional.empty());
        given(openAiWeeklyReportClient.generateWeeklyReport(eq("홍길동"), any(), any())).willReturn("AI 리포트");
        given(weeklyEmotionReportRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        String msg = useCase.execute("user01", "2024-01", 3, DAYS, List.of(vc));

        assertThat(msg).isEqualTo("AI 리포트");
        verify(openAiWeeklyReportClient).generateWeeklyReport(eq("홍길동"), any(), any());
        verify(weeklyEmotionReportRepository).save(any());
    }

    @Test
    @DisplayName("입력이 같아도 최신 분석 ID가 바뀌면 기존 행을 갱신한다")
    void execute_cacheStale_regeneratesAndUpdates() {
        stubCache();
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willReturn("이전 리포트", "새 리포트");
        useCase.execute("user01", "2024-01", 3, DAYS, List.of(older));
        WeeklyEmotionReport original = stored;

        String msg = useCase.execute("user01", "2024-01", 3, DAYS, List.of(latest));

        assertThat(msg).isEqualTo("새 리포트");
        assertThat(stored).isSameAs(original);
        assertThat(stored.getLatestVoiceCompositeId()).isEqualTo(11L);
    }

    @Test
    @DisplayName("데이터 있고 AI 실패·캐시 없음 - 500 대신 fallback 메시지, 저장 안 함")
    void execute_aiFailsNoCache_returnsFallbackWithoutSaving() {
        VoiceComposite vc = mock(VoiceComposite.class);
        given(vc.getId()).willReturn(100L);
        given(userAdaptor.queryUserByUsername("user01")).willReturn(user);
        given(user.getId()).willReturn(1L);
        given(user.getName()).willReturn("홍길동");
        given(weeklyEmotionReportRepository.findByUser_IdAndReportMonthAndReportWeek(1L, "2024-01", 3))
                .willReturn(Optional.empty());
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willThrow(new IllegalStateException("OPENAI_API_KEY is not configured"));

        String msg = useCase.execute("user01", "2024-01", 3, DAYS, List.of(vc));

        assertThat(msg).isEqualTo("이번 주 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.");
        verify(weeklyEmotionReportRepository, never()).save(any());
    }

    @Test
    @DisplayName("첫 일기 등록 후 AI 호출이 실패해도 기록이 없다는 이전 응답을 반환하지 않는다")
    void execute_aiFailsAfterFirstDiary_doesNotReturnCachedNoData() {
        stubCache();
        useCase.execute("user01", "2024-01", 3, List.of(), List.of());
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willThrow(new IllegalStateException("OpenAI 5xx"));

        String msg = useCase.execute("user01", "2024-01", 3, AFTER_DELETION, List.of(latest));

        assertThat(msg).isEqualTo("이번 주 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.");
        verify(weeklyEmotionReportRepository).save(any());
    }

    @Test
    @DisplayName("삭제 후 AI 호출이 실패하면 이전 리포트를 반환하지 않고 다음 조회 때 재시도한다")
    void execute_aiFailsWithStaleCache_doesNotShowStaleReport() {
        stubCache();
        given(openAiWeeklyReportClient.generateWeeklyReport(any(), any(), any()))
                .willReturn("삭제 전 리포트")
                .willThrow(new IllegalStateException("OpenAI 5xx"))
                .willReturn("삭제 후 리포트");
        useCase.execute("user01", "2024-01", 3, DAYS, List.of(older, latest));

        String msg = useCase.execute("user01", "2024-01", 3, AFTER_DELETION, List.of(latest));

        assertThat(msg).isEqualTo("이번 주 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.");
        verify(weeklyEmotionReportRepository).save(any());
        assertThat(useCase.execute("user01", "2024-01", 3, AFTER_DELETION, List.of(latest)))
                .isEqualTo("삭제 후 리포트");
    }
}
