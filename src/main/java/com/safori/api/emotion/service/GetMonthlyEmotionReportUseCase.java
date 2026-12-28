package com.safori.api.emotion.service;

import com.safori.common.annotation.UseCase;
import com.safori.domain.emotion.entity.EmotionType;
import com.safori.domain.user.UserHonorific;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.MonthlyEmotionReport;
import com.safori.domain.voice.entity.VoiceComposite;
import com.safori.domain.voice.repository.MonthlyEmotionReportRepository;
import com.safori.infra.openai.OpenAiMonthlyReportClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 클래스 단위 트랜잭션을 두지 않는다. OpenAI 호출(수 초)은 트랜잭션 밖에서 하고,
 * 조회·저장은 각 저장소 메서드의 짧은 트랜잭션으로 끝낸다.
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class GetMonthlyEmotionReportUseCase {

    private static final String NO_DATA_MESSAGE = "해당 달에는 감정 분석 데이터가 없었습니다.";
    private static final String REPORT_UNAVAILABLE_MESSAGE = "이번 달 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.";

    private final UserAdaptor userAdaptor;
    private final MonthlyEmotionReportRepository monthlyEmotionReportRepository;
    private final OpenAiMonthlyReportClient openAiMonthlyReportClient;

    public String execute(String username, String month, Map<EmotionType, Long> emotionCounts, List<VoiceComposite> composites) {
        User user = userAdaptor.queryUserByUsername(username);
        Long latestVoiceCompositeId = composites.stream()
                .max(Comparator
                        .comparing(VoiceComposite::getCreatedDate)
                        .thenComparing(VoiceComposite::getId))
                .map(VoiceComposite::getId)
                .orElse(null);

        MonthlyEmotionReport cached = monthlyEmotionReportRepository
                .findByUser_IdAndReportMonth(user.getId(), month)
                .orElse(null);

        if (latestVoiceCompositeId == null || emotionCounts.values().stream().noneMatch(count -> count > 0)) {
            if (cached != null && cached.getLatestVoiceCompositeId() == null) {
                return NO_DATA_MESSAGE;
            }
            return saveOrUpdate(cached, user, month, null, null, NO_DATA_MESSAGE).getReportMessage();
        }

        // 이전 일기를 삭제해도 최신 ID는 그대로일 수 있다. 입력을 확인할 수 없는 기존 캐시도 다시 생성한다.
        String displayName = UserHonorific.displayName(user);
        String inputFingerprint = OpenAiMonthlyReportClient.inputFingerprint(displayName, user.getGender(), emotionCounts);
        if (cached != null && Objects.equals(cached.getLatestVoiceCompositeId(), latestVoiceCompositeId)
                && inputFingerprint.equals(cached.getInputFingerprint())) {
            return cached.getReportMessage();
        }

        // AI 리포트 생성은 부가 정보다. OpenAI 미설정/장애로 실패해도 월간 감정 집계 응답을
        // 막지 않는다(과거엔 예외가 그대로 전파돼 데이터가 있는 달 전체가 500이 났다).
        // 실패분은 캐시에 저장하지 않아, 다음 조회 때 정상화되면 자동으로 다시 시도된다.
        String reportMessage;
        try {
            reportMessage = openAiMonthlyReportClient.generateMonthlyReport(
                    displayName, user.getGender(), emotionCounts);
        } catch (Exception e) {
            log.atWarn().addKeyValue("client", "monthlyReport").addKeyValue("userId", user.getId())
                    .addKeyValue("month", month).addKeyValue("reason", e.getClass().getSimpleName())
                    .setCause(e).log("OpenAI call failed");
            return REPORT_UNAVAILABLE_MESSAGE;
        }
        return saveOrUpdate(cached, user, month, latestVoiceCompositeId, inputFingerprint, reportMessage).getReportMessage();
    }

    private MonthlyEmotionReport saveOrUpdate(MonthlyEmotionReport cached,
                                              User user,
                                              String month,
                                              Long latestVoiceCompositeId,
                                              String inputFingerprint,
                                              String reportMessage) {
        if (cached != null) {
            cached.update(latestVoiceCompositeId, inputFingerprint, reportMessage);
            return monthlyEmotionReportRepository.save(cached);
        }

        MonthlyEmotionReport created = MonthlyEmotionReport.builder()
                .user(user)
                .reportMonth(month)
                .latestVoiceCompositeId(latestVoiceCompositeId)
                .inputFingerprint(inputFingerprint)
                .reportMessage(reportMessage)
                .build();
        return monthlyEmotionReportRepository.save(created);
    }
}
