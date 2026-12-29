package com.safori.api.chatbot.service;

import com.safori.api.chatbot.dto.ChatHistoryResponse;
import com.safori.api.chatbot.dto.ChatMessageItemResponse;
import com.safori.common.annotation.UseCase;
import com.safori.domain.chatbot.adaptor.ChatMessageAdaptor;
import com.safori.domain.chatbot.adaptor.ChatSessionAdaptor;
import com.safori.domain.chatbot.entity.ChatMessage;
import com.safori.domain.chatbot.entity.ChatReplyStatus;
import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.chatbot.entity.MessageOrigin;
import com.safori.domain.chatbot.policy.ConversationTurnPolicy;
import com.safori.domain.chatbot.service.ChatbotDomainService;
import com.safori.domain.chatbot.service.ChatbotMessageMapper;
import com.safori.domain.user.adaptor.UserAdaptor;
import com.safori.domain.user.entity.User;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@UseCase
@RequiredArgsConstructor
public class GetChatHistoryUseCase {

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private final UserAdaptor userAdaptor;
    private final ChatSessionAdaptor chatSessionAdaptor;
    private final ChatMessageAdaptor chatMessageAdaptor;
    private final ChatbotDomainService chatbotDomainService;
    private final ConversationTurnPolicy turnPolicy;
    private final ChatbotMessageMapper mapper;

    @Transactional(readOnly = true)
    public ChatHistoryResponse execute(String username, String sessionId, int page, int size) {
        if (page < 1) page = 1;
        if (size < 1) size = DEFAULT_SIZE;
        if (size > MAX_SIZE) size = MAX_SIZE;

        User user = userAdaptor.queryUserByUsername(username);
        ChatSession session = chatSessionAdaptor.queryById(sessionId);
        chatbotDomainService.verifyOwnership(session, user);

        Page<ChatMessage> p = chatMessageAdaptor.queryBySessionId(
                sessionId, PageRequest.of(page - 1, size));
        List<ChatMessage> ordered = new ArrayList<>(p.getContent());
        Collections.reverse(ordered);

        List<ChatMessageItemResponse> messages = new ArrayList<>(ordered.size() * 2);
        for (ChatMessage m : ordered) {
            if (m.getOrigin() != MessageOrigin.MIND_DIARY) {
                messages.add(new ChatMessageItemResponse(
                        m.getId(),
                        "user",
                        m.getUserInput(),
                        m.getVoice() == null ? null : m.getVoice().getId(),
                        m.getVoiceKey(),
                        null, null, null, null, null, null, null, null, null,
                        m.getCreatedDate(),
                        null   // 응답 생성 상태는 assistant 항목에만 의미가 있다
                ));
            }
            JsonNode bot = m.getBotResponse();
            messages.add(new ChatMessageItemResponse(
                    m.getId(),
                    "assistant",
                    null, null, null,
                    text(bot, "empathy"),
                    text(bot, "detected_distortion"),
                    text(bot, "analysis"),
                    text(bot, "socratic_question"),
                    text(bot, "alternative_thought"),
                    mapper.emotion(bot),
                    m.getFeedbackEmotion() == null ? null : m.getFeedbackEmotion().getCode(),
                    m.getFeedbackDetail(),
                    m.getFeedbackAt(),
                    m.getCreatedDate(),
                    m.getReplyStatus()
            ));
        }

        // 첫 페이지를 읽은 직후 답변이 완성돼도 말풍선과 세션 상태가 엇갈리지 않도록 같은 행을 쓴다.
        // 과거 페이지에는 최신 턴이 없으므로 별도로 조회한다.
        Optional<ChatMessage> latest = page == 1
                ? p.stream().findFirst()
                : chatMessageAdaptor.queryLatestBySessionId(sessionId);
        ChatReplyStatus sessionReplyStatus = latest.map(ChatMessage::getReplyStatus).orElse(null);

        // 턴 소진과 위기 종료는 별개 경로다 — 위기는 2턴째에도 닫을 수 있어 턴 수로 복원되지 않는다
        boolean crisisClosed = session.isCrisisClosed();

        return new ChatHistoryResponse(
                sessionId,
                messages,
                page,
                size,
                p.getTotalElements(),
                p.getTotalPages() == 0 ? 1 : p.getTotalPages(),
                p.hasNext(),
                turnPolicy.isClosed(session) || crisisClosed,
                crisisClosed,
                sessionReplyStatus
        );
    }

    private String text(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}
