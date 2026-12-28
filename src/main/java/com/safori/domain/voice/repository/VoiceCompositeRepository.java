package com.safori.domain.voice.repository;

import com.safori.domain.voice.entity.VoiceComposite;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface VoiceCompositeRepository extends JpaRepository<VoiceComposite, Long> {

    /**
     * 분석을 마친 일기만 작성일(voice.createdDate) 기준으로 조회한다. end 는 exclusive.
     * 소분류 분석을 기다리는 동안에도 composite 가 먼저 저장될 수 있다.
     * composite.createdDate 는 분석(재분석) 시각이라 작성일과 어긋날 수 있어 쓰지 않는다.
     * 호출부가 작성일로 요일을 묶으므로 voice 를 함께 가져온다.
     */
    @Query("select vc from VoiceComposite vc join fetch vc.voice v "
            + "where v.user.username = :username and v.createdDate >= :start and v.createdDate < :end "
            + "and v.analysisStatus = com.safori.domain.voice.entity.Voice.AnalysisStatus.COMPLETED")
    List<VoiceComposite> findByUsernameAndDiaryDateRange(
            @Param("username") String username,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end
    );

    /**
     * 기간 내 작성한 마음일기(분석 완료)를 하나라도 가진 사용자 ID 목록(중복 제거).
     * 주간 리포트 푸시 대상 선정에 쓰인다. 기간은 일기 작성일 기준, end 는 exclusive.
     */
    @Query("select distinct v.user.id from VoiceComposite vc join vc.voice v "
            + "where v.createdDate >= :start and v.createdDate < :end "
            + "and v.analysisStatus = com.safori.domain.voice.entity.Voice.AnalysisStatus.COMPLETED")
    List<Long> findDistinctUserIdsByDiaryDateRange(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end
    );

    List<VoiceComposite> findByVoice_IdIn(List<Long> voiceIds);

    Optional<VoiceComposite> findByVoice_Id(Long voiceId);

    /**
     * 같은 트랜잭션 안에서 삭제 → 재삽입할 때 쓰는 벌크 삭제. 파생 삭제는 INSERT가 먼저 플러시돼
     * {@code uq_vcp_voice}를 위반할 수 있다. 상세는 {@link VoiceEmotionLabelRepository#deleteAllByVoiceIdInBulk}.
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from VoiceComposite x where x.voice.id = :voiceId")
    void deleteAllByVoiceIdInBulk(@Param("voiceId") Long voiceId);
}
