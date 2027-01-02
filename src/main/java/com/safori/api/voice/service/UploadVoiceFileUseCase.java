package com.safori.api.voice.service;

import com.safori.common.annotation.UseCase;
import com.safori.common.service.S3PresignService;
import com.safori.common.consts.UserServiceQuestionStaticValues;
import com.safori.domain.question.entity.QuestionCategory;
import com.safori.domain.question.exception.QuestionHandler;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.VoiceKey;
import com.safori.domain.voice.adaptor.VoiceAdaptor;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.exception.VoiceHandler;
import com.safori.domain.voice.service.VoiceDomainService;
import com.safori.infra.ai.gemini.GeminiVoiceAnalyzer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Slf4j
@UseCase
@RequiredArgsConstructor
public class UploadVoiceFileUseCase {

    private final UserAdaptor userAdaptor;
    private final VoiceAdaptor voiceAdaptor;
    private final VoiceDomainService voiceDomainService;
    private final GeminiVoiceAnalyzer geminiVoiceAnalyzer;
    private final TransactionOperations transactions;
    private final Optional<S3PresignService> storage;

    public Long execute(String username, QuestionCategory questionCategory, int questionIndex,
                        String voiceKey) {
        validateQuestion(questionCategory, questionIndex);
        // 남의 키를 일기로 등록하면 그 음성의 전사·재생 URL이 내 일기로 노출된다
        VoiceKey.verifyOwnedBy(username, voiceKey);

        // 파일 확인 중에는 사용자 행을 잠그지 않는다. 하루 한 건 제한은 아래 트랜잭션에서 검사한다.
        S3PresignService s3 = storage.orElseThrow(() -> new IllegalStateException("S3가 구성되지 않았습니다."));
        if (!s3.hasNonEmptyObject(voiceKey)) {
            throw VoiceHandler.NOT_FOUND;
        }

        record SavedVoice(Long voiceId, Long userId) {}
        SavedVoice saved = transactions.execute(status -> {
            // 첫 일기는 잠글 행이 없으므로 사용자 행부터 잠근다. 잠금을 얻은 뒤에 오늘 일기를 조회한다.
            User user = userAdaptor.queryUserByUsernameForUpdate(username);
            if (!voiceAdaptor.queryByUsernameAndCreatedAt(username, LocalDate.now()).isEmpty()) {
                throw VoiceHandler.ALREADY_EXISTS_TODAY;
            }
            Voice voice = voiceDomainService.uploadVoiceFile(user, voiceKey);
            voiceDomainService.linkVoiceQuestion(voice, questionCategory, questionIndex);
            return new SavedVoice(voice.getId(), user.getId());
        });

        // 분석 스레드에서 일기와 질문을 함께 읽을 수 있도록 커밋 후에 요청한다.
        log.atInfo().addKeyValue("voiceId", saved.voiceId()).addKeyValue("userId", saved.userId()).log("Voice uploaded");
        geminiVoiceAnalyzer.analyzeAsync(saved.voiceId(), voiceKey);

        return saved.voiceId();
    }

    private void validateQuestion(QuestionCategory questionCategory, int questionIndex) {
        if (questionCategory == null) {
            throw QuestionHandler.NOT_FOUND;
        }
        List<String> questions = UserServiceQuestionStaticValues.QUESTION_MAP.get(questionCategory.name());
        if (questions == null || questionIndex < 0 || questionIndex >= questions.size()) {
            throw QuestionHandler.NOT_FOUND;
        }
    }
}
