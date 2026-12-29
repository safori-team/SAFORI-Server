package com.safori.api.emotion.service;

import com.safori.api.common.dto.WeekDay;
import com.safori.api.emotion.dto.WeekDayEmotion;
import com.safori.domain.emotion.entity.EmotionType;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.safori.domain.user.repository.UserRepository;
import com.safori.domain.voice.entity.VoiceComposite;
import com.safori.domain.voice.repository.WeeklyEmotionReportRepository;
import com.safori.infra.openai.OpenAiWeeklyReportClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class WeeklyReportFirstReadTest {

    @Autowired UserRepository users;
    @Autowired WeeklyEmotionReportRepository reports;

    @ParameterizedTest
    @EnumSource(value = EmotionType.class, names = {"HAPPY", "SAD"})
    @DisplayName("두 요청이 같은 주를 처음 조회하면 캐시는 한 건만 남고 각 응답은 요청 당시의 감정을 반영한다")
    void concurrentFirstReads(EmotionType secondEmotion) throws Exception {
        String username = "first-read-" + secondEmotion;
        User user = users.save(User.builder().username(username).build());
        UserAdaptor adaptor = mock(UserAdaptor.class);
        given(adaptor.queryUserByUsername(username)).willReturn(user);
        OpenAiWeeklyReportClient client = mock(OpenAiWeeklyReportClient.class);
        CyclicBarrier bothMissed = new CyclicBarrier(2);
        given(client.generateWeeklyReport(any(), any(), any())).willAnswer(call -> {
            // 두 요청이 모두 캐시 조회를 마치기 전에는 저장을 시작하지 않는다.
            bothMissed.await(5, TimeUnit.SECONDS);
            List<WeekDayEmotion> days = call.getArgument(2);
            return days.get(0).getEmotionType().name();
        });
        var useCase = new GetWeeklyEmotionReportUseCase(adaptor, reports, client);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> read(useCase, username, EmotionType.HAPPY));
            var second = pool.submit(() -> read(useCase, username, secondEmotion));
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("HAPPY");
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(secondEmotion.name());
        } finally {
            pool.shutdownNow();
        }
        assertThat(reports.findByUser_IdAndReportMonthAndReportWeek(user.getId(), "2024-01", 3))
                .hasValueSatisfying(report -> assertThat(report.getReportMessage()).isIn("HAPPY", secondEmotion.name()));
    }

    private String read(GetWeeklyEmotionReportUseCase useCase, String username, EmotionType emotion) {
        var day = WeekDayEmotion.builder().date(LocalDate.of(2024, 1, 15)).weekDay(WeekDay.MON)
                .emotionType(emotion).voiceId(1L).build();
        return useCase.execute(username, "2024-01", 3, List.of(day), List.of(VoiceComposite.builder().id(1L).build()));
    }
}
