package com.safori.api.chatbot.service;

import com.safori.domain.chatbot.adaptor.ChatMessageAdaptor;
import com.safori.domain.chatbot.adaptor.ChatSessionAdaptor;
import com.safori.domain.chatbot.entity.ChatMessage;
import com.safori.domain.chatbot.entity.ChatReplyStatus;
import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.chatbot.policy.ConversationLimitProperties;
import com.safori.domain.chatbot.service.ChatbotMessageMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GetChatSessionsUseCaseTest {

    private final ChatSessionAdaptor sessions = mock(ChatSessionAdaptor.class);
    private final ChatMessageAdaptor messages = mock(ChatMessageAdaptor.class);
    private final ConversationLimitProperties limits = mock(ConversationLimitProperties.class);
    private final GetChatSessionsUseCase useCase =
            new GetChatSessionsUseCase(sessions, messages, limits, mock(ChatbotMessageMapper.class));

    @Test
    @DisplayName("날짜를 지정하지 않으면 기존 목록의 페이지 번호와 최대 크기를 유지한다")
    void originalListWithoutDate() {
        var pageable = PageRequest.of(1, 100);
        when(sessions.queryByUsername("me", pageable)).thenReturn(Page.empty(pageable));
        var result = useCase.execute("me", 2, 200, null);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.items()).isEmpty();
        verifyNoInteractions(messages);
    }

    @Test
    @DisplayName("날짜에 해당하는 상담의 총 건수와 답변 처리 상태를 돌려준다")
    void paginatesOnlyMatches() {
        var date = LocalDate.of(2026, 1, 1);
        var pageable = PageRequest.of(0, 1);
        var session = ChatSession.builder().id("chat").lastMessageAt(date.atStartOfDay()).build();
        var latest = mock(ChatMessage.class);
        when(latest.getUserInput()).thenReturn("안녕하세요");
        when(latest.getReplyStatus()).thenReturn(ChatReplyStatus.PROCESSING);
        when(limits.getMaxUserTurns()).thenReturn(10);
        when(sessions.queryByUsernameAndDate("me", date, pageable))
                .thenReturn(new PageImpl<>(List.of(session), pageable, 2));
        when(messages.queryLatestBySessionIds(List.of("chat"))).thenReturn(Map.of("chat", latest));

        var result = useCase.execute("me", 1, 1, date);
        assertThat(result.totalElements()).isEqualTo(2);
        assertThat(result.hasNext()).isTrue();
        assertThat(result.items()).singleElement().satisfies(item -> {
            assertThat(item.lastUpdated()).isEqualTo(date.atStartOfDay());
            assertThat(item.replyStatus()).isEqualTo(ChatReplyStatus.PROCESSING);
        });
    }
}
