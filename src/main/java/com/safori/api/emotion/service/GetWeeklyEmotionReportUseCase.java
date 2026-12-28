package com.safori.api.emotion.service;

import com.safori.common.annotation.UseCase;
import com.safori.api.emotion.dto.WeekDayEmotion;
import com.safori.domain.user.UserHonorific;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.VoiceComposite;
import com.safori.domain.voice.entity.WeeklyEmotionReport;
import com.safori.domain.voice.repository.WeeklyEmotionReportRepository;
import com.safori.infra.openai.OpenAiWeeklyReportClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 클래스 단위 트랜잭션을 두지 않는다. OpenAI 호출(수 초)은 트랜잭션 밖에서 하고,
 * 조회·저장은 각 저장소 메서드의 짧은 트랜잭션으로 끝낸다.
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class GetWeeklyEmotionReportUseCase {

    private static final String NO_DATA_MESSAGE = "해당 주에는 감정분석 데이터가 없었습니다.";
    private static final String REPORT_UNAVAILABLE_MESSAGE = "이번 주 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.";

    private final UserAdaptor userAdaptor;
    private final WeeklyEmotionReportRepository weeklyEmotionReportRepository;
    private final OpenAiWeeklyReportClient openAiWeeklyReportClient;

    public String execute(String username, String month, int week, List<WeekDayEmotion> weeklyEmotions, List<VoiceComposite> composites) {
        User user = userAdaptor.queryUserByUsername(username);
        Long latestVoiceCompositeId = composites.stream()
                .max(Comparator
                        .comparing(VoiceComposite::getCreatedDate)
                        .thenComparing(VoiceComposite::getId))
                .map(VoiceComposite::getId)
                .orElse(null);

        WeeklyEmotionReport cached = weeklyEmotionReportRepository
                .findByUser_IdAndReportMonthAndReportWeek(user.getId(), month, week)
                .orElse(null);

        if (latestVoiceCompositeId == null || weeklyEmotions.stream().noneMatch(day -> day.getEmotionType() != null)) {
            if (cached != null && cached.getLatestVoiceCompositeId() == null) {
                return NO_DATA_MESSAGE;
            }
            return saveOrUpdate(cached, user, month, week, null, null, NO_DATA_MESSAGE).getReportMessage();
        }

        // 이전 일기를 삭제해도 최신 ID는 그대로일 수 있다. 입력을 확인할 수 없는 기존 캐시도 다시 생성한다.
        String displayName = UserHonorific.displayName(user);
        String inputFingerprint = OpenAiWeeklyReportClient.inputFingerprint(displayName, user.getGender(), weeklyEmotions);
        if (cached != null && Objects.equals(cached.getLatestVoiceCompositeId(), latestVoiceCompositeId)
                && inputFingerprint.equals(cached.getInputFingerprint())) {
            return cached.getReportMessage();
        }

        // AI 리포트 생성은 부가 정보다. OpenAI 미설정/장애로 실패해도 주간 감정 데이터 응답을
        // 막지 않는다(과거엔 예외가 그대로 전파돼 데이터가 있는 주차 전체가 500이 났다).
        // 실패분은 캐시에 저장하지 않아, 다음 조회 때 정상화되면 자동으로 다시 시도된다.
        String reportMessage;
        try {
            reportMessage = openAiWeeklyReportClient.generateWeeklyReport(
                    displayName, user.getGender(), weeklyEmotions);
        } catch (Exception e) {
            log.atWarn().addKeyValue("client", "weeklyReport").addKeyValue("userId", user.getId())
                    .addKeyValue("month", month).addKeyValue("week", week)
                    .addKeyValue("reason", e.getClass().getSimpleName()).setCause(e).log("OpenAI call failed");
            return REPORT_UNAVAILABLE_MESSAGE;
        }
        return saveOrUpdate(cached, user, month, week, latestVoiceCompositeId, inputFingerprint, reportMessage).getReportMessage();
    }

    private WeeklyEmotionReport saveOrUpdate(WeeklyEmotionReport cached,
                                             User user,
                                             String month,
                                             int week,
                                             Long latestVoiceCompositeId,
                                             String inputFingerprint,
                                             String reportMessage) {
        if (cached != null) {
            cached.update(latestVoiceCompositeId, inputFingerprint, reportMessage);
            return weeklyEmotionReportRepository.save(cached);
        }

        WeeklyEmotionReport created = WeeklyEmotionReport.builder()
                .user(user)
                .reportMonth(month)
                .reportWeek(week)
                .latestVoiceCompositeId(latestVoiceCompositeId)
                .inputFingerprint(inputFingerprint)
                .reportMessage(reportMessage)
                .build();
        return weeklyEmotionReportRepository.save(created);
    }
}
