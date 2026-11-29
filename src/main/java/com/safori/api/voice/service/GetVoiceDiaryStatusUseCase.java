package com.safori.api.voice.service;

import com.safori.api.voice.dto.VoiceDiaryStatusResponse;
import com.safori.common.annotation.UseCase;
import com.safori.domain.voice.adaptor.VoiceAdaptor;
import com.safori.domain.voice.entity.Voice;
import lombok.RequiredArgsConstructor;

@UseCase
@RequiredArgsConstructor
public class GetVoiceDiaryStatusUseCase {

    private final VoiceAdaptor voiceAdaptor;

    public VoiceDiaryStatusResponse execute(Long voiceId, String username) {
        Voice voice = voiceAdaptor.queryOwnedById(voiceId, username);

        return VoiceDiaryStatusResponse.builder()
                .voiceId(voiceId)
                .diaryStatus(voice.getAnalysisStatus())
                .build();
    }
}
