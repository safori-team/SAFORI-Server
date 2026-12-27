package com.safori.api.voice.service;

import com.safori.common.config.JpaAuditingConfig;
import com.safori.common.exception.GeneralException;
import com.safori.domain.question.entity.QuestionCategory;
import com.safori.domain.question.entity.VoiceQuestion;
import com.safori.domain.user.adaptor.UserAdaptorImpl;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import com.safori.domain.user.repository.UserRepository;
import com.safori.domain.voice.adaptor.VoiceAdaptorImpl;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.exception.VoiceHandler;
import com.safori.domain.voice.repository.VoiceQuestionRepository;
import com.safori.domain.voice.repository.VoiceRepository;
import com.safori.domain.voice.service.VoiceDomainServiceImpl;
import com.safori.infra.ai.gemini.GeminiVoiceAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({JpaAuditingConfig.class, UploadVoiceFileUseCase.class, VoiceDomainServiceImpl.class,
        UserAdaptorImpl.class, VoiceAdaptorImpl.class})
class DailyVoiceUploadTest {

    @Autowired UploadVoiceFileUseCase upload;
    @Autowired UserRepository users;
    @Autowired VoiceRepository voices;
    @MockitoSpyBean VoiceQuestionRepository questions;
    @MockitoBean GeminiVoiceAnalyzer analyzer;

    private String username;

    @BeforeEach
    void setUp() {
        username = UUID.randomUUID().toString();
        users.save(User.builder().userUuid(username).username(username)
                .role(Role.USER).password("pw").name("tester").build());
    }

    @Test
    @DisplayName("같은 사용자가 동시에 일기 두 건을 등록해도 한 건만 저장하고 분석한다")
    void onlyOneDailyUploadSucceeds() throws Exception {
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> tryUpload(start, "first"));
            var second = pool.submit(() -> tryUpload(start, "second"));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }

        assertThat(voices.findByUser_Username(username)).singleElement().satisfies(voice -> {
            assertThat(voice.getAnalysisStatus()).isEqualTo(Voice.AnalysisStatus.PROCESSING);
            var question = questions.findByVoice_Id(voice.getId()).orElseThrow();
            assertThat(question.getQuestionCategory()).isEqualTo(QuestionCategory.EMOTION);
            assertThat(question.getQuestionIndex()).isZero();
            verify(analyzer).analyzeAsync(voice.getId(), voice.getVoiceKey());
        });
        verifyNoMoreInteractions(analyzer);
    }

    private boolean tryUpload(CyclicBarrier start, String file) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            register(file);
            return true;
        } catch (GeneralException e) {
            assertThat(e).isSameAs(VoiceHandler.ALREADY_EXISTS_TODAY);
            return false;
        }
    }

    @Test
    @DisplayName("질문 연결에 실패하면 일기도 남기지 않고 분석을 요청하지 않는다")
    void rollsBackIfLinkFails() {
        doThrow(new IllegalStateException("link failed")).when(questions).save(any(VoiceQuestion.class));
        assertThatThrownBy(() -> register("failed")).isInstanceOf(IllegalStateException.class);
        assertThat(voices.findByUser_Username(username)).isEmpty();
        verifyNoInteractions(analyzer);
    }

    @Test
    @DisplayName("저장과 질문 연결을 커밋한 뒤에 분석을 요청하며 삭제한 날에도 다시 쓸 수 있다")
    void analyzesAfterCommitAndAllowsRewriteAfterDeletion() {
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(questions.findByVoice_Id(call.getArgument(0))).isPresent();
            return null;
        }).when(analyzer).analyzeAsync(any(), any());

        Long first = register("first");
        voices.deleteById(first);
        assertThat(register("second")).isNotEqualTo(first);
        assertThat(voices.findByUser_Username(username)).hasSize(1);
        verify(analyzer, times(2)).analyzeAsync(any(), any());
    }

    private Long register(String file) {
        return upload.execute(username, QuestionCategory.EMOTION, 0, "voices/" + username + "/" + file + ".m4a");
    }
}
