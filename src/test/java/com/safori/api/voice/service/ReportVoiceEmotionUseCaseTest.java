package com.safori.api.voice.service;

import com.safori.domain.emotion.entity.EmotionType;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.adaptor.VoiceAdaptor;
import com.safori.domain.voice.adaptor.VoiceEmotionReportAdaptor;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.entity.VoiceEmotionReport;
import com.safori.domain.voice.exception.VoiceHandler;
import com.safori.infra.ai.gemini.GeminiVoiceAnalyzer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ReportVoiceEmotionUseCaseTest {

    @Mock VoiceAdaptor voiceAdaptor;
    @Mock VoiceEmotionReportAdaptor voiceEmotionReportAdaptor;
    @Mock GeminiVoiceAnalyzer geminiVoiceAnalyzer;
    @InjectMocks ReportVoiceEmotionUseCase useCase;

    private Voice voiceWithStatus(Voice.AnalysisStatus status) {
        User user = User.builder().username("owner").build();
        return Voice.builder().id(1L).user(user).voiceKey("voices/owner/k.m4a").analysisStatus(status).build();
    }

    @ParameterizedTest
    @EnumSource(value = Voice.AnalysisStatus.class, names = {"PROCESSING", "FAILED"})
    @DisplayName("분석 중이거나 분석에 실패한 일기는 신고를 저장하거나 재분석하지 않는다")
    void execute_analysisNotCompleted_rejectsReport(Voice.AnalysisStatus status) {
        given(voiceAdaptor.queryOwnedById(1L, "owner")).willReturn(voiceWithStatus(status));

        assertThatThrownBy(() -> useCase.execute(1L, "owner", EmotionType.SAD, null))
                .isSameAs(VoiceHandler.ANALYSIS_NOT_COMPLETED);

        verifyNoInteractions(voiceEmotionReportAdaptor, geminiVoiceAnalyzer);
    }

    @Test
    @DisplayName("최초 신고 - 일기의 user 로 저장 후 재분석 비동기 트리거")
    void execute_firstReport_savesAndTriggersReanalysis() {
        Voice voice = voiceWithStatus(Voice.AnalysisStatus.COMPLETED);
        given(voiceAdaptor.queryOwnedById(1L, "owner")).willReturn(voice);
        given(voiceEmotionReportAdaptor.findByVoiceIdAndUsername(1L, "owner")).willReturn(Optional.empty());

        useCase.execute(1L, "owner", EmotionType.SAD, "실제로 슬펐어요");

        ArgumentCaptor<VoiceEmotionReport> saved = ArgumentCaptor.forClass(VoiceEmotionReport.class);
        verify(voiceEmotionReportAdaptor).save(saved.capture());
        assertThat(saved.getValue().getUser()).isSameAs(voice.getUser());
        verify(geminiVoiceAnalyzer).reanalyzeAsync(1L, "voices/owner/k.m4a", EmotionType.SAD, "실제로 슬펐어요");
    }

    @Test
    @DisplayName("재신고 - 기존 신고 덮어쓰기 후 재분석 트리거")
    void execute_reReport_updatesAndTriggersReanalysis() {
        Voice voice = voiceWithStatus(Voice.AnalysisStatus.COMPLETED);
        VoiceEmotionReport existing = org.mockito.Mockito.mock(VoiceEmotionReport.class);
        given(voiceAdaptor.queryOwnedById(1L, "owner")).willReturn(voice);
        given(voiceEmotionReportAdaptor.findByVoiceIdAndUsername(1L, "owner")).willReturn(Optional.of(existing));

        useCase.execute(1L, "owner", EmotionType.HAPPY, "다시 보니 기뻤어요");

        verify(existing).update(EmotionType.HAPPY, "다시 보니 기뻤어요");
        verify(voiceEmotionReportAdaptor, never()).save(any(VoiceEmotionReport.class));
        verify(geminiVoiceAnalyzer).reanalyzeAsync(1L, "voices/owner/k.m4a", EmotionType.HAPPY, "다시 보니 기뻤어요");
    }

    @Test
    @DisplayName("타인 소유 신고 - NO_PERMISSION, 재분석 안 함")
    void execute_notOwner_throwsAndNoReanalysis() {
        given(voiceAdaptor.queryOwnedById(1L, "attacker")).willThrow(VoiceHandler.NO_PERMISSION);

        assertThatThrownBy(() -> useCase.execute(1L, "attacker", EmotionType.SAD, "msg"))
                .isSameAs(VoiceHandler.NO_PERMISSION);

        verifyNoInteractions(voiceEmotionReportAdaptor, geminiVoiceAnalyzer);
    }
}
