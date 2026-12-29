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
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 클래스 단위 트랜잭션을 두지 않는다. OpenAI 호출(수 초)은 트랜잭션 밖에서 하고,
 * 조회·저장은 각 저장소 메서드의 짧은 트랜잭션으로 끝낸다.
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class GetWeeklyEmotionReportUseCase {

    // MySQL은 제약명에 테이블명을 붙일 수 있고, H2는 스키마명과 인덱스 접미사를 붙인다.
    private static final Pattern WEEKLY_REPORT_KEY = Pattern.compile(
            "(?:\\w+\\.)?uq_weekly_report_user_month_week(?:_index_[0-9a-f]+)?", Pattern.CASE_INSENSITIVE);

    private static final String NO_DATA_MESSAGE = "해당 주에는 감정분석 데이터가 없었습니다.";
    private static final String REPORT_UNAVAILABLE_MESSAGE = "이번 주 감정 리포트를 준비하지 못했습니다. 잠시 후 다시 확인해주세요.";

    private final UserAdaptor userAdaptor;
    private final WeeklyEmotionReportRepository weeklyEmotionReportRepository;
    private final OpenAiWeeklyReportClient openAiWeeklyReportClient;

    public String execute(String username, String month, int week, List<WeekDayEmotion> weeklyEmotions, List<VoiceComposite> composites) {
        User user = userAdaptor.queryUserByUsername(username);
        // 가장 최근에 업데이트 된 주간 데이터 있는지 확인
        Long latestVoiceCompositeId = composites.stream()
                .max(Comparator
                        .comparing(VoiceComposite::getCreatedDate)
                        .thenComparing(VoiceComposite::getId))
                .map(VoiceComposite::getId)
                .orElse(null);

        // 기존에 리포트 작성한 데이터 불러오기(업데이트 시간 비교용)
        WeeklyEmotionReport cached = weeklyEmotionReportRepository
                .findByUser_IdAndReportMonthAndReportWeek(user.getId(), month, week)
                .orElse(null);

        if (latestVoiceCompositeId == null) {
            if (cached != null && cached.getLatestVoiceCompositeId() == null) {
                return cached.getReportMessage();
            }
            return saveOrUpdate(cached, user, month, week, null, NO_DATA_MESSAGE).getReportMessage();
        }

        if (cached != null && Objects.equals(cached.getLatestVoiceCompositeId(), latestVoiceCompositeId)) {
            return cached.getReportMessage();
        }

        // AI 리포트 생성은 부가 정보다. OpenAI 미설정/장애로 실패해도 주간 감정 데이터 응답을
        // 막지 않는다(과거엔 예외가 그대로 전파돼 데이터가 있는 주차 전체가 500이 났다).
        // 실패분은 캐시에 저장하지 않아, 다음 조회 때 정상화되면 자동으로 다시 시도된다.
        String reportMessage;
        try {
            reportMessage = openAiWeeklyReportClient.generateWeeklyReport(
                    UserHonorific.displayName(user), user.getGender(), weeklyEmotions);
        } catch (Exception e) {
            // 캐시나 안내 문구로 응답한다
            log.atWarn().addKeyValue("client", "weeklyReport").addKeyValue("userId", user.getId())
                    .addKeyValue("month", month).addKeyValue("week", week)
                    .addKeyValue("reason", e.getClass().getSimpleName()).setCause(e).log("OpenAI call failed");
            return cached != null ? cached.getReportMessage() : REPORT_UNAVAILABLE_MESSAGE;
        }
        return saveOrUpdate(cached, user, month, week, latestVoiceCompositeId, reportMessage).getReportMessage();
    }

    private WeeklyEmotionReport saveOrUpdate(WeeklyEmotionReport cached,
                                             User user,
                                             String month,
                                             int week,
                                             Long latestVoiceCompositeId,
                                             String reportMessage) {
        if (cached != null) {
            cached.update(latestVoiceCompositeId, reportMessage);
            return weeklyEmotionReportRepository.save(cached);
        }

        WeeklyEmotionReport created = WeeklyEmotionReport.builder()
                .user(user)
                .reportMonth(month)
                .reportWeek(week)
                .latestVoiceCompositeId(latestVoiceCompositeId)
                .reportMessage(reportMessage)
                .build();
        try {
            return weeklyEmotionReportRepository.save(created);
        } catch (DataIntegrityViolationException e) {
            if (!isWeeklyReportConflict(e) || weeklyEmotionReportRepository
                    .findByUser_IdAndReportMonthAndReportWeek(user.getId(), month, week).isEmpty()) {
                throw e;
            }
            // 먼저 저장된 캐시는 그대로 둔다. 두 요청의 감정 기록이 다를 수 있어 이번 요청의 결과를 반환한다.
            return created;
        }
    }

    private boolean isWeeklyReportConflict(DataIntegrityViolationException e) {
        return e.getCause() instanceof ConstraintViolationException violation
                && violation.getKind() == ConstraintViolationException.ConstraintKind.UNIQUE
                && violation.getConstraintName() != null
                && WEEKLY_REPORT_KEY.matcher(violation.getConstraintName()).matches();
    }
}
