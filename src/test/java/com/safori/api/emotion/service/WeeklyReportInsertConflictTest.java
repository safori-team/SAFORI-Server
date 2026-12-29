package com.safori.api.emotion.service;

import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.voice.entity.WeeklyEmotionReport;
import com.safori.domain.voice.repository.WeeklyEmotionReportRepository;
import com.safori.infra.openai.OpenAiWeeklyReportClient;
import org.hibernate.dialect.MySQLDialect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WeeklyReportInsertConflictTest {

    private final WeeklyEmotionReportRepository reports = mock(WeeklyEmotionReportRepository.class);
    private final UserAdaptor users = mock(UserAdaptor.class);
    private final GetWeeklyEmotionReportUseCase useCase =
            new GetWeeklyEmotionReportUseCase(users, reports, mock(OpenAiWeeklyReportClient.class));

    @BeforeEach
    void setUp() {
        given(users.queryUserByUsername("reader")).willReturn(User.builder().id(7L).build());
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_weekly_report_user_month_week", "weekly_emotion_report.uq_weekly_report_user_month_week"})
    @DisplayName("데이터가 없는 요청은 먼저 저장된 다른 감정 기록의 리포트를 반환하지 않는다")
    void duplicateOnSameWeek(String key) {
        var winner = WeeklyEmotionReport.builder().latestVoiceCompositeId(42L).reportMessage("다른 입력의 리포트").build();
        given(reports.findByUser_IdAndReportMonthAndReportWeek(7L, "2024-01", 3))
                .willReturn(Optional.empty()).willReturn(Optional.of(winner));
        given(reports.save(any())).willThrow(duplicate(key));

        assertThat(read()).isEqualTo("해당 주에는 감정분석 데이터가 없었습니다.");
        verify(reports).save(any());
    }

    @Test
    @DisplayName("중복 오류 후에도 같은 사용자의 같은 주차에 저장된 행이 없으면 예외를 전파한다")
    void missingWinner() {
        var failure = duplicate("uq_weekly_report_user_month_week");
        given(reports.save(any())).willThrow(failure);

        assertThatThrownBy(this::read).isSameAs(failure);
    }

    @Test
    @DisplayName("다른 제약 위반은 재조회 없이 전파한다")
    void unrelatedConstraint() {
        var failure = duplicate("weekly_emotion_report.PRIMARY");
        given(reports.save(any())).willThrow(failure);

        assertThatThrownBy(this::read).isSameAs(failure);
        verify(reports).findByUser_IdAndReportMonthAndReportWeek(7L, "2024-01", 3);
    }

    private String read() {
        return useCase.execute("reader", "2024-01", 3, List.of(), List.of());
    }

    private DataIntegrityViolationException duplicate(String key) {
        var sql = new SQLException("Duplicate entry '7-2024-01-3' for key '" + key + "'", "23000", 1062);
        var cause = new MySQLDialect().buildSQLExceptionConversionDelegate().convert(sql, "duplicate", "insert");
        return new DataIntegrityViolationException("duplicate", cause);
    }
}
