package com.safori.infra.openai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 캐시 비교용으로 호칭과 감정 내역이 담긴 프롬프트 원문 대신 해시만 저장한다. */
final class ReportInputFingerprint {

    private ReportInputFingerprint() {
    }

    static String of(String systemPrompt, String userPrompt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(systemPrompt.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(userPrompt.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
