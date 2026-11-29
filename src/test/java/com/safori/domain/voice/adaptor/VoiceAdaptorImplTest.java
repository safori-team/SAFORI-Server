package com.safori.domain.voice.adaptor;

import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.exception.VoiceHandler;
import com.safori.domain.voice.repository.VoiceRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class VoiceAdaptorImplTest {

    @Mock VoiceRepository voiceRepository;
    @InjectMocks VoiceAdaptorImpl adaptor;

    @Test
    @DisplayName("queryOwnedById - 본인 일기면 반환")
    void owned_returnsVoice() {
        Voice voice = Voice.builder().id(1L).build();
        given(voiceRepository.findByIdAndUser_Username(1L, "u")).willReturn(Optional.of(voice));

        assertThat(adaptor.queryOwnedById(1L, "u")).isSameAs(voice);
    }

    @Test
    @DisplayName("queryOwnedById - 남의 일기면 NO_PERMISSION")
    void otherOwner_throwsNoPermission() {
        given(voiceRepository.findByIdAndUser_Username(1L, "attacker")).willReturn(Optional.empty());
        given(voiceRepository.existsById(1L)).willReturn(true);

        assertThatThrownBy(() -> adaptor.queryOwnedById(1L, "attacker")).isSameAs(VoiceHandler.NO_PERMISSION);
    }

    @Test
    @DisplayName("queryOwnedById - 없는 일기면 NOT_FOUND")
    void missing_throwsNotFound() {
        given(voiceRepository.findByIdAndUser_Username(9L, "u")).willReturn(Optional.empty());
        given(voiceRepository.existsById(9L)).willReturn(false);

        assertThatThrownBy(() -> adaptor.queryOwnedById(9L, "u")).isSameAs(VoiceHandler.NOT_FOUND);
    }
}
