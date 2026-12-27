package com.safori.domain.chatbot.service;

import com.safori.common.config.ChatbotConfig;
import com.safori.common.exception.GeneralException;
import com.safori.domain.chatbot.adaptor.ChatMessageAdaptorImpl;
import com.safori.domain.chatbot.adaptor.ChatSessionAdaptorImpl;
import com.safori.domain.chatbot.entity.ChatSession;
import com.safori.domain.chatbot.entity.CrisisTrigger;
import com.safori.domain.chatbot.entity.MessageOrigin;
import com.safori.domain.chatbot.exception.ChatbotHandler;
import com.safori.domain.chatbot.model.ChatbotReply;
import com.safori.domain.chatbot.policy.ConversationTurnPolicy;
import com.safori.domain.chatbot.policy.CrisisGuardrailPolicy;
import com.safori.domain.chatbot.policy.MindDiaryTriggerEvaluator;
import com.safori.domain.chatbot.repository.ChatMessageRepository;
import com.safori.domain.chatbot.repository.ChatSessionRepository;
import com.safori.domain.user.entity.Role;
import com.safori.domain.user.entity.User;
import com.safori.domain.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.safori.domain.chatbot.entity.MessageOrigin.USER_TEXT;
import static com.safori.domain.chatbot.entity.MessageOrigin.USER_VOICE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = "safori.chatbot.conversation.max-user-turns=1")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ChatbotDomainServiceImpl.class, ChatSessionAdaptorImpl.class, ChatMessageAdaptorImpl.class,
        ChatbotConfig.class, ConversationTurnPolicy.class, CrisisGuardrailPolicy.class})
class ChatReplyConcurrencyTest {

    @Autowired ChatbotDomainService domain;
    @Autowired UserRepository users;
    @Autowired ChatSessionRepository sessions;
    @Autowired ChatMessageRepository messages;
    @MockitoBean MindDiaryTriggerEvaluator evaluator;
    @MockitoBean ChatbotMessageMapper mapper;
    @MockitoBean CrisisClassifier classifier;

    private User owner;
    private String sessionId;

    @BeforeEach
    void setUp() {
        String uuid = UUID.randomUUID().toString();
        owner = users.save(User.builder().userUuid(uuid).username(uuid)
                .role(Role.USER).password("pw").name("tester").build());
        sessionId = sessions.save(ChatSession.create(owner)).getId();
    }

    @Test
    @DisplayName("글과 음성이 동시에 사전 검사를 통과해도 한 상담에는 한 건만 저장한다")
    void onlyOneMessageStartsAfterBothRequestsPassPrecheck() throws Exception {
        var bothChecked = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var text = pool.submit(() -> tryBegin(USER_TEXT, bothChecked));
            var voice = pool.submit(() -> tryBegin(USER_VOICE, bothChecked));

            assertThat(List.of(text.get(15, TimeUnit.SECONDS), voice.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(messages.countBySession_Id(sessionId)).isOne();
            assertThat(domain.hasReplyInProgress(sessionId)).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean tryBegin(MessageOrigin origin, CyclicBarrier bothChecked) throws Exception {
        assertThat(domain.hasReplyInProgress(sessionId)).isFalse();
        bothChecked.await(10, TimeUnit.SECONDS);
        try {
            String voiceKey = origin == USER_VOICE ? "chat/test.m4a" : null;
            assertThat(domain.beginMessage(sessionId, "오늘은 산책했어요", origin, voiceKey)).isNotNull();
            return true;
        } catch (GeneralException error) {
            assertThat(error).isSameAs(ChatbotHandler.REPLY_IN_PROGRESS);
            return false;
        }
    }

    @Test
    @DisplayName("음성 인식 중 마지막 답변이 완료되면 연장하기 전에는 새 발화를 받지 않는다")
    void rechecksTurnLimitBeforeWriting() {
        Long last = domain.beginMessage(sessionId, "첫 발화", USER_TEXT, null);
        domain.settleMessage(last, ChatbotReply.fallback(), false);
        assertThatThrownBy(() -> domain.beginMessage(sessionId, "다음 발화", USER_VOICE, "chat/test.m4a"))
                .isSameAs(ChatbotHandler.SESSION_CLOSED);
        assertThat(messages.countBySession_Id(sessionId)).isOne();

        domain.extendSession(sessionId);
        assertThat(domain.beginMessage(sessionId, "다음 발화", USER_TEXT, null)).isNotNull();
    }

    @Test
    @DisplayName("사전 검사 후 안전을 위해 종료된 상담에는 답변 생성을 시작하지 않는다")
    void rechecksCrisisClosureBeforeWriting() {
        domain.closeSessionByCrisis(sessionId, CrisisTrigger.HIGH_RISK_KEYWORD);
        assertThatThrownBy(() -> domain.beginMessage(sessionId, "발화", USER_TEXT, null))
                .isSameAs(ChatbotHandler.SESSION_CRISIS_CLOSED);
        assertThat(messages.countBySession_Id(sessionId)).isZero();
    }

    @Test
    @DisplayName("같은 사용자의 다른 상담은 진행할 수 있고 실패한 답변은 다시 요청할 수 있다")
    void anotherSessionAndRetryAfterSettlementAreAllowed() {
        String otherId = sessions.save(ChatSession.create(owner)).getId();
        Long first = domain.beginMessage(sessionId, "첫 발화", USER_TEXT, null);

        assertThat(domain.beginMessage(otherId, "다른 상담", USER_TEXT, null)).isNotNull();
        domain.settleMessage(first, ChatbotReply.fallback(), true);
        assertThat(domain.beginMessage(sessionId, "첫 발화", USER_TEXT, null)).isNotEqualTo(first);
        assertThat(messages.countBySession_Id(sessionId)).isEqualTo(2);
    }
}
