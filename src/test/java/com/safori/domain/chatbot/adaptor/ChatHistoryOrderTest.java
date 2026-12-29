package com.safori.domain.chatbot.adaptor;

import com.safori.domain.chatbot.entity.ChatMessage;
import com.safori.domain.chatbot.entity.ChatReplyStatus;
import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.chatbot.entity.MessageOrigin;
import com.safori.domain.chatbot.repository.ChatMessageRepository;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class ChatHistoryOrderTest {

    @Autowired ChatMessageRepository repository;
    @Autowired EntityManager em;

    @Test
    @DisplayName("생성 시각이 같으면 상세 첫 페이지와 최신 턴 조회가 모두 큰 ID부터 반환한다")
    void pageAndLatestUseSameTieBreaker() {
        User user = User.builder().username("tester").role(Role.USER).build();
        em.persist(user);
        ChatSession session = ChatSession.create(user);
        em.persist(session);
        String id = session.getId();
        ChatMessage older = saveTurn(session, ChatReplyStatus.COMPLETED);
        ChatMessage latest = saveTurn(session, ChatReplyStatus.PROCESSING);
        // 감사 기능이 기록한 생성 시각을 같은 값으로 맞춘다.
        em.flush();
        em.createQuery("update ChatMessage m set m.createdDate = :time where m.session.id = :id")
                .setParameter("time", LocalDateTime.of(2026, 1, 1, 12, 0))
                .setParameter("id", id).executeUpdate();
        em.clear();

        var adaptor = new ChatMessageAdaptorImpl(repository);
        assertThat(adaptor.queryLatestBySessionId(id)).map(ChatMessage::getId).contains(latest.getId());
        assertThat(adaptor.queryBySessionId(id, PageRequest.of(0, 1)))
                .extracting(ChatMessage::getId).containsExactly(latest.getId());
        assertThat(adaptor.queryBySessionId(id, PageRequest.of(1, 1)))
                .extracting(ChatMessage::getId).containsExactly(older.getId());
    }

    private ChatMessage saveTurn(ChatSession session, ChatReplyStatus status) {
        return repository.save(ChatMessage.builder().session(session)
                .origin(MessageOrigin.USER_TEXT).replyStatus(status).build());
    }
}
