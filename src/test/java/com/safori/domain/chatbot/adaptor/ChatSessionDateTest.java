package com.safori.domain.chatbot.adaptor;

import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(ChatSessionAdaptorImpl.class)
class ChatSessionDateTest {

    @Autowired ChatSessionAdaptor sessions;
    @Autowired EntityManager em;

    @Test
    @DisplayName("선택한 날 자정부터 다음 날 자정 직전까지 본인의 마지막 활동만 집계한다")
    void filtersByOwnerAndLastMessageBeforePaging() {
        User owner = user("owner");
        LocalDate date = LocalDate.of(2025, 12, 31);
        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = date.plusDays(1).atStartOfDay();
        session(owner, 1, start.minusSeconds(1));
        String midnight = session(owner, 8, start);
        String olderId = session(owner, 2, date.atTime(12, 0));
        String newerId = session(owner, 3, date.atTime(12, 0));
        String last = session(owner, 4, end.minusNanos(1_000));
        session(owner, 5, end);
        session(user("other"), 6, date.atTime(15, 0));
        session(owner, 7, null);
        em.flush();
        em.clear();

        var first = sessions.queryByUsernameAndDate("owner", date, PageRequest.of(0, 2));
        var second = sessions.queryByUsernameAndDate("owner", date, PageRequest.of(1, 2));

        assertThat(first.getTotalElements()).isEqualTo(4);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.hasNext()).isTrue();
        assertThat(first.getContent()).extracting(ChatSession::getId).containsExactly(last, newerId);
        assertThat(second.getContent()).extracting(ChatSession::getId).containsExactly(olderId, midnight);
        assertThat(second.hasNext()).isFalse();
    }

    @Test
    @DisplayName("전체 상담 목록도 마지막 활동 시각이 같으면 ID 내림차순으로 페이지를 나눈다")
    void breaksTiesAcrossPagesWithoutDateFilter() {
        User owner = user("owner");
        LocalDateTime time = LocalDateTime.of(2026, 1, 1, 0, 0);
        String low = session(owner, 1, time);
        String high = session(owner, 2, time);
        String previous = session(owner, 3, time.minusSeconds(1));
        session(user("other"), 4, time.plusSeconds(1));
        em.flush();
        em.clear();

        var first = sessions.queryByUsername("owner", PageRequest.of(0, 1));
        var second = sessions.queryByUsername("owner", PageRequest.of(1, 1));
        var third = sessions.queryByUsername("owner", PageRequest.of(2, 1));

        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(ChatSession::getId).containsExactly(high);
        assertThat(second.getContent()).extracting(ChatSession::getId).containsExactly(low);
        assertThat(third.getContent()).extracting(ChatSession::getId).containsExactly(previous);
    }

    private User user(String username) {
        User user = User.builder().username(username).userUuid(UUID.randomUUID().toString())
                .role(Role.USER).password("pw").name(username).build();
        em.persist(user);
        return user;
    }

    private String session(User owner, long number, LocalDateTime lastMessageAt) {
        String id = new UUID(0, number).toString();
        em.persist(ChatSession.builder().id(id).user(owner).lastMessageAt(lastMessageAt).build());
        return id;
    }
}
