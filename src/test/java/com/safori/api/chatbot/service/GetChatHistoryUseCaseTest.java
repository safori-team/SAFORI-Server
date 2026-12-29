package com.safori.api.chatbot.service;

import com.safori.domain.chatbot.adaptor.ChatMessageAdaptor;
import com.safori.domain.chatbot.adaptor.ChatSessionAdaptor;
import com.safori.domain.chatbot.entity.ChatMessage;
import com.safori.domain.chatbot.entity.ChatReplyStatus;
import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.chatbot.entity.MessageOrigin;
import com.safori.domain.chatbot.exception.ChatbotHandler;
import com.safori.domain.chatbot.policy.ConversationTurnPolicy;
import com.safori.domain.chatbot.service.ChatbotDomainService;
import com.safori.domain.chatbot.service.ChatbotMessageMapper;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;

import static com.safori.domain.chatbot.entity.ChatReplyStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GetChatHistoryUseCaseTest {

    @Mock UserAdaptor users;
    @Mock ChatSessionAdaptor sessions;
    @Mock ChatMessageAdaptor messages;
    @Mock ChatbotDomainService service;
    @Mock ConversationTurnPolicy turnPolicy;
    @Mock ChatbotMessageMapper mapper;
    @InjectMocks GetChatHistoryUseCase useCase;

    private final User user = User.builder().username("tester").build();
    private final ChatSession session = ChatSession.create(user);
    private final String id = session.getId();

    @BeforeEach
    void setUp() {
        given(users.queryUserByUsername("tester")).willReturn(user);
        given(sessions.queryById(id)).willReturn(session);
    }

    @ParameterizedTest
    @EnumSource(value = ChatReplyStatus.class, names = {"COMPLETED", "FAILED"})
    @DisplayName("첫 페이지를 읽은 직후 답변 처리가 끝나도 최신 말풍선과 상담 상태가 일치한다")
    void usesFirstPageSnapshot(ChatReplyStatus settled) {
        given(messages.queryBySessionId(id, PageRequest.of(0, 20)))
                .willReturn(new PageImpl<>(List.of(turn(2, PROCESSING), turn(1, COMPLETED))));
        // 별도 조회를 한다면 같은 턴이 이미 처리된 상태로 보인다.
        lenient().when(messages.queryLatestBySessionId(id)).thenReturn(Optional.of(turn(2, settled)));

        var result = useCase.execute("tester", id, 1, 20);

        assertThat(result.items()).last().satisfies(item -> {
            assertThat(item.messageId()).isEqualTo(2L);
            assertThat(item.replyStatus()).isEqualTo(PROCESSING);
            assertThat(result.replyStatus()).isEqualTo(item.replyStatus());
        });
        verify(messages, never()).queryLatestBySessionId(id);
    }

    @Test
    @DisplayName("대화가 없으면 상태를 따로 조회하지 않고 null을 반환한다")
    void emptyFirstPage() {
        given(messages.queryBySessionId(id, PageRequest.of(0, 20))).willReturn(Page.empty());

        var result = useCase.execute("tester", id, 1, 20);

        assertThat(result.items()).isEmpty();
        assertThat(result.replyStatus()).isNull();
        verify(messages, never()).queryLatestBySessionId(id);
    }

    @Test
    @DisplayName("과거 대화 페이지에서도 상담 상태는 최신 턴을 따른다")
    void olderPageUsesLatestTurn() {
        var page = PageRequest.of(1, 1);
        given(messages.queryBySessionId(id, page)).willReturn(new PageImpl<>(List.of(turn(1, COMPLETED)), page, 2));
        given(messages.queryLatestBySessionId(id)).willReturn(Optional.of(turn(2, PROCESSING)));

        var result = useCase.execute("tester", id, 2, 1);

        assertThat(result.items()).last().satisfies(item -> assertThat(item.replyStatus()).isEqualTo(COMPLETED));
        assertThat(result.replyStatus()).isEqualTo(PROCESSING);
    }

    @Test
    @DisplayName("소유권 확인에 실패하면 대화와 답변 상태를 조회하지 않는다")
    void deniesBeforeReadingMessages() {
        willThrow(ChatbotHandler.SESSION_NO_PERMISSION).given(service).verifyOwnership(session, user);

        assertThatThrownBy(() -> useCase.execute("tester", id, 1, 20))
                .isSameAs(ChatbotHandler.SESSION_NO_PERMISSION);
        verifyNoInteractions(messages);
    }

    private ChatMessage turn(long messageId, ChatReplyStatus status) {
        return ChatMessage.builder().id(messageId).session(session)
                .origin(MessageOrigin.USER_TEXT).replyStatus(status).build();
    }
}
