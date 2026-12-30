package com.safori.domain.notification.repository;

import com.safori.domain.notification.entity.DeviceToken;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DeviceTokenRepository extends JpaRepository<DeviceToken, Long> {

    Optional<DeviceToken> findByToken(String token);

    List<DeviceToken> findAllByUser_Id(Long userId);

    List<DeviceToken> findAllByAccount_Id(Long accountId);

    // 로그인 계정이 바뀌면 같은 행에 새 소유자가 기록된다. 삭제하는 시점의 소유자까지 조건에 넣는다.
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM DeviceToken d WHERE d.token = :token AND d.user.id = :userId")
    void deleteForUser(@Param("token") String token, @Param("userId") Long userId);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM DeviceToken d WHERE d.token = :token AND d.account.id = :accountId")
    void deleteForAccount(@Param("token") String token, @Param("accountId") Long accountId);

    void deleteAllByTokenIn(List<String> tokens);
}
