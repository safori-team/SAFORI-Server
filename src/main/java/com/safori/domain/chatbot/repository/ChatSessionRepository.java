package com.safori.domain.chatbot.repository;

import com.safori.domain.chatbot.entity.ChatSession;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ChatSessionRepository extends JpaRepository<ChatSession, String> {

    Page<ChatSession> findByUser_UsernameOrderByLastMessageAtDescIdDesc(String username, Pageable pageable);

    @Query("""
            select s from ChatSession s
            where s.user.username = :username
              and s.lastMessageAt >= :start and s.lastMessageAt < :end
            order by s.lastMessageAt desc, s.id desc
            """)
    Page<ChatSession> findByLastActivity(@Param("username") String username,
                                         @Param("start") LocalDateTime start,
                                         @Param("end") LocalDateTime end,
                                         Pageable pageable);

    /** 대상자 판정(추가 상담 반복 이용): 이 시각 이후 최신 상담 3회. */
    List<ChatSession> findTop3ByUser_IdAndCreatedDateGreaterThanEqualOrderByCreatedDateDesc(Long userId,
                                                                                         LocalDateTime since);
}

