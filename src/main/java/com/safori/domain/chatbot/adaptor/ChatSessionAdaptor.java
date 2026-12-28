package com.safori.domain.chatbot.adaptor;

import com.safori.domain.chatbot.entity.ChatSession;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;

public interface ChatSessionAdaptor {
    ChatSession queryById(String sessionId);
    Page<ChatSession> queryByUsername(String username, Pageable pageable);
    Page<ChatSession> queryByUsernameAndDate(String username, LocalDate date, Pageable pageable);
    ChatSession save(ChatSession session);
    void delete(ChatSession session);
}

