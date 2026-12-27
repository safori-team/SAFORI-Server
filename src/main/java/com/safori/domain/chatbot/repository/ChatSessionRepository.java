package com.safori.domain.chatbot.repository;

import com.safori.domain.chatbot.entity.ChatSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ChatSessionRepository extends JpaRepository<ChatSession, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM ChatSession s WHERE s.id = :sessionId")
    Optional<ChatSession> findByIdForUpdate(@Param("sessionId") String sessionId);

    Page<ChatSession> findByUser_UsernameOrderByLastMessageAtDesc(String username, Pageable pageable);

    /** 대상자 판정(추가 상담 반복 이용): 이 시각 이후 최신 상담 3회. */
    List<ChatSession> findTop3ByUser_IdAndCreatedDateGreaterThanEqualOrderByCreatedDateDesc(Long userId,
                                                                                         LocalDateTime since);
}

