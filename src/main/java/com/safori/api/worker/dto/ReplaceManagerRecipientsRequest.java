package com.safori.api.worker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Schema(description = "담당자의 배정 대상자를 이 목록과 똑같이 맞춘다")
public record ReplaceManagerRecipientsRequest(
        @Schema(description = "체크된 대상자 식별자(public_id) 전체. 빈 목록이면 모두 배정 해제")
        @NotNull List<String> careRecipientIds,
        @Schema(description = "저장 전에 확인한 기존 배정 대상자 식별자 전체. 빈 목록은 미배정. 두 확인 필드를 함께 생략하면 기존 앱과 동일하게 처리")
        Set<@NotBlank String> expectedCareRecipientIds,
        @Schema(description = "새로 선택한 대상자 식별자별 기존 담당자 식별자. 미배정은 null, 추가 대상이 없으면 빈 객체")
        Map<@NotBlank String, String> expectedManagerByRecipient
) {
}
