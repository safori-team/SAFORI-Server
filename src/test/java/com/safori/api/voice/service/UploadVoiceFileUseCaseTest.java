package com.safori.api.voice.service;

import com.safori.common.service.S3PresignService;
import com.safori.domain.question.entity.QuestionCategory;
import com.safori.domain.question.exception.QuestionHandler;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.adaptor.VoiceAdaptor;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.exception.VoiceHandler;
import com.safori.domain.voice.service.VoiceDomainService;
import com.safori.infra.ai.gemini.GeminiVoiceAnalyzer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class UploadVoiceFileUseCaseTest {

    @Mock UserAdaptor userAdaptor;
    @Mock VoiceAdaptor voiceAdaptor;
    @Mock VoiceDomainService voiceDomainService;
    @Mock GeminiVoiceAnalyzer geminiVoiceAnalyzer;
    @Mock S3PresignService storage;
    @Mock User user;
    @Mock Voice voice;

    private UploadVoiceFileUseCase useCase() {
        return new UploadVoiceFileUseCase(userAdaptor, voiceAdaptor, voiceDomainService, geminiVoiceAnalyzer,
                TransactionOperations.withoutTransaction(), Optional.of(storage));
    }

    @Test
    @DisplayName("업로드 성공 - voice 저장 + 질문 연결 후 voiceId 반환")
    void execute_savesVoiceAndLinksQuestion() {
        String username = "testUser";
        String voiceKey = "voices/testUser/uuid.m4a";
        QuestionCategory category = QuestionCategory.EMOTION;
        int index = 0;

        given(storage.hasNonEmptyObject(voiceKey)).willReturn(true);
        given(voiceAdaptor.queryByUsernameAndCreatedAt(eq(username), any(LocalDate.class))).willReturn(List.of());
        given(userAdaptor.queryUserByUsernameForUpdate(username)).willReturn(user);
        given(voiceDomainService.uploadVoiceFile(user, voiceKey)).willReturn(voice);
        given(voice.getId()).willReturn(1L);

        Long voiceId = useCase().execute(username, category, index, voiceKey);

        assertThat(voiceId).isEqualTo(1L);
        verify(voiceDomainService).uploadVoiceFile(user, voiceKey);
        verify(voiceDomainService).linkVoiceQuestion(voice, category, index);
        verify(geminiVoiceAnalyzer).analyzeAsync(1L, voiceKey);
    }

    @Test
    @DisplayName("유효하지 않은 질문 인덱스 - QUESTION_NOT_FOUND, 저장 안 함")
    void execute_invalidQuestionIndex_throws() {
        assertThatThrownBy(() ->
                useCase().execute("testUser", QuestionCategory.EMOTION, 999, "voices/u/uuid.m4a"))
                .isInstanceOf(QuestionHandler.class);

        verifyNoInteractions(storage, userAdaptor);
        verify(voiceDomainService, never()).uploadVoiceFile(user, "voices/u/uuid.m4a");
    }

    @Test
    @DisplayName("오늘 이미 일기 있으면 - ALREADY_EXISTS_TODAY, 저장 안 함")
    void execute_alreadyHasTodayVoice_throws() {
        String username = "testUser";
        given(storage.hasNonEmptyObject("voices/testUser/uuid.m4a")).willReturn(true);
        given(voiceAdaptor.queryByUsernameAndCreatedAt(eq(username), any(LocalDate.class)))
                .willReturn(List.of(voice));

        assertThatThrownBy(() ->
                useCase().execute(username, QuestionCategory.EMOTION, 0, "voices/testUser/uuid.m4a"))
                .isSameAs(VoiceHandler.ALREADY_EXISTS_TODAY);

        var order = inOrder(userAdaptor, voiceAdaptor);
        order.verify(userAdaptor).queryUserByUsernameForUpdate(username);
        order.verify(voiceAdaptor).queryByUsernameAndCreatedAt(eq(username), any(LocalDate.class));
        verifyNoInteractions(voiceDomainService, geminiVoiceAnalyzer);
    }

    @Test
    @DisplayName("남의 voiceKey - NO_PERMISSION, 조회·저장·분석 안 함")
    void execute_foreignVoiceKey_throws() {
        assertThatThrownBy(() ->
                useCase().execute("testUser", QuestionCategory.EMOTION, 0, "voices/other/uuid.m4a"))
                .isSameAs(VoiceHandler.NO_PERMISSION);

        verifyNoInteractions(userAdaptor, voiceAdaptor, voiceDomainService, geminiVoiceAnalyzer);
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("저장소 설정이 없으면 일기를 작성하거나 분석하지 않는다")
    void noStorageStopsRegistration() {
        var upload = new UploadVoiceFileUseCase(userAdaptor, voiceAdaptor, voiceDomainService, geminiVoiceAnalyzer,
                TransactionOperations.withoutTransaction(), Optional.empty());

        assertThatThrownBy(() -> upload.execute("testUser", QuestionCategory.EMOTION, 0, "voices/testUser/uuid.m4a"))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(userAdaptor, voiceAdaptor, voiceDomainService, geminiVoiceAnalyzer);
    }
}
