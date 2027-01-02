package com.safori.api.voice.service;

import com.safori.common.config.JpaAuditingConfig;
import com.safori.common.exception.GeneralException;
import com.safori.common.service.S3PresignService;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@DataJpaTest(properties = "spring.cloud.aws.s3.bucket=test-recordings")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({JpaAuditingConfig.class, UploadVoiceFileUseCase.class, VoiceDomainServiceImpl.class,
        UserAdaptorImpl.class, VoiceAdaptorImpl.class, DailyVoiceUploadTest.Storage.class})
class DailyVoiceUploadTest {

    @TestConfiguration
    static class Storage {
        @Bean
        S3PresignService storage(S3Client client) {
            return new S3PresignService(mock(S3Presigner.class), client);
        }
    }

    @MockitoBean S3Client s3;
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
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            HeadObjectRequest request = call.getArgument(0);
            assertThat(request.bucket()).isEqualTo("test-recordings");
            assertThat(request.key()).startsWith("voices/" + username + "/");
            return HeadObjectResponse.builder().contentLength(128L).build();
        }).when(s3).headObject(any(HeadObjectRequest.class));
    }

    @Test
    @DisplayName("빈 파일은 일기로 저장하지 않고 정상 업로드 후 같은 날 다시 등록할 수 있다")
    void emptyRecordingDoesNotConsumeToday() {
        doReturn(HeadObjectResponse.builder().contentLength(0L).build(),
                HeadObjectResponse.builder().contentLength(128L).build())
                .when(s3).headObject(any(HeadObjectRequest.class));

        assertThatThrownBy(() -> register("empty")).isSameAs(VoiceHandler.NOT_FOUND);
        assertThat(voices.findByUser_Username(username)).isEmpty();
        verifyNoInteractions(analyzer);
        Long id = register("retry");
        verify(analyzer).analyzeAsync(id, "voices/" + username + "/retry.m4a");
    }

    @Test
    @DisplayName("저장소에 파일이 없으면 일기나 질문을 저장하지 않고 분석하지 않는다")
    void missingRecordingIsRejected() {
        doThrow(NoSuchKeyException.builder().build(), S3Exception.builder().statusCode(404).build())
                .when(s3).headObject(any(HeadObjectRequest.class));

        assertThatThrownBy(() -> register("missing")).isSameAs(VoiceHandler.NOT_FOUND);
        assertThatThrownBy(() -> register("missing")).isSameAs(VoiceHandler.NOT_FOUND);
        assertThat(voices.findByUser_Username(username)).isEmpty();
        verifyNoInteractions(questions, analyzer);
    }

    @Test
    @DisplayName("저장소 장애는 파일 없음으로 처리하지 않고 일기를 저장하지 않는다")
    void storageFailureStopsRegistration() {
        var unavailable = S3Exception.builder().statusCode(503).build();
        var denied = S3Exception.builder().statusCode(403).build();
        var missingBucket = NoSuchBucketException.builder().statusCode(404).build();
        doThrow(unavailable, denied, missingBucket).when(s3).headObject(any(HeadObjectRequest.class));

        assertThatThrownBy(() -> register("unavailable")).isSameAs(unavailable);
        assertThatThrownBy(() -> register("denied")).isSameAs(denied);
        assertThatThrownBy(() -> register("bucket")).isSameAs(missingBucket);
        assertThat(voices.findByUser_Username(username)).isEmpty();
        verifyNoInteractions(questions, analyzer);
    }

    @Test
    @DisplayName("파일 크기를 확인할 수 없으면 일기를 저장하지 않는다")
    void missingLengthStopsRegistration() {
        doReturn(HeadObjectResponse.builder().build()).when(s3).headObject(any(HeadObjectRequest.class));

        assertThatThrownBy(() -> register("unknown")).isInstanceOf(IllegalStateException.class);
        assertThat(voices.findByUser_Username(username)).isEmpty();
        verifyNoInteractions(questions, analyzer);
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
