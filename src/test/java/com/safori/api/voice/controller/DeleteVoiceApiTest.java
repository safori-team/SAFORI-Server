package com.safori.api.voice.controller;

import com.safori.api.common.advice.ExceptionAdvice;
import com.safori.api.voice.service.DeleteVoiceUseCase;
import com.safori.domain.chatbot.service.ChatbotDomainService;
import com.safori.domain.voice.adaptor.VoiceAdaptor;
import com.safori.domain.voice.entity.Voice;
import com.safori.domain.voice.exception.VoiceHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@ExtendWith(MockitoExtension.class)
class DeleteVoiceApiTest {
    private static final String PATH = "/v1/api/users/voices/7";
    private static final String HEADER = "X-Expected-Diary-Date";

    private final VoiceAdaptor voices = mock(VoiceAdaptor.class);
    private final ChatbotDomainService chats = mock(ChatbotDomainService.class);
    @Spy private final DeleteVoiceUseCase useCase = new DeleteVoiceUseCase(voices, chats);
    @InjectMocks private VoiceApiController controller;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var user = User.withUsername("owner").password("unused").roles("USER").build();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(user, null));
        mvc = standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new ExceptionAdvice())
                .build();
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("오늘 쓴 일기를 오늘 날짜로 다시 작성하면 연결된 상담과 일기를 삭제한다")
    void rewriteToday() throws Exception {
        LocalDate today = LocalDate.now();
        ownedDiary(today);
        mvc.perform(delete(PATH).header(HEADER, today.toString())).andExpect(status().isOk());
        verify(chats).deleteTriggerAndSessionByVoiceId(7L);
        verify(voices).deleteById(7L);
    }

    @Test
    @DisplayName("날짜 헤더가 없는 일반 삭제는 지난 일기도 삭제할 수 있다")
    void ordinaryDelete() throws Exception {
        ownedDiary(LocalDate.now().minusDays(1));
        mvc.perform(delete(PATH)).andExpect(status().isOk());
        verify(chats).deleteTriggerAndSessionByVoiceId(7L);
        verify(voices).deleteById(7L);
    }

    @Test
    @DisplayName("확인창을 띄운 뒤 자정이 지나면 일기 작성일이 요청과 일치해도 거절한다")
    void crossedMidnight() throws Exception {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        ownedDiary(yesterday);
        reject(delete(PATH).header(HEADER, yesterday.toString()), 4155);
    }

    @Test
    @DisplayName("오늘 날짜로 지난 일기를 새로 쓸 수 없다")
    void wrongDiary() throws Exception {
        LocalDate today = LocalDate.now();
        ownedDiary(today.minusDays(1));
        reject(delete(PATH).header(HEADER, today.toString()), 4155);
    }

    @Test
    @DisplayName("새로 불러온 오늘 일기에 어제 확인한 날짜를 전달하면 거절한다")
    void wrongConfirmationDate() throws Exception {
        LocalDate today = LocalDate.now();
        ownedDiary(today);
        reject(delete(PATH).header(HEADER, today.minusDays(1).toString()), 4155);
    }

    @Test
    @DisplayName("일기 작성일을 확인할 수 없으면 거절한다")
    void unknownCreationDate() throws Exception {
        given(voices.queryOwnedById(7L, "owner")).willReturn(Voice.builder().build());
        reject(delete(PATH).header(HEADER, LocalDate.now().toString()), 4155);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "invalid", "2026-02-30"})
    @DisplayName("날짜 헤더가 비어 있거나 형식이 잘못돼도 일반 삭제로 처리하지 않는다")
    void invalidDate(String value) throws Exception {
        ownedDiary(LocalDate.now());
        reject(delete(PATH).header(HEADER, value), 4155);
    }

    @Test
    @DisplayName("같은 날짜를 두 번 전달해도 거절한다")
    void duplicateHeaders() throws Exception {
        LocalDate today = LocalDate.now();
        ownedDiary(today);
        reject(delete(PATH).header(HEADER, today.toString(), today.toString()), 4155);
    }

    @Test
    @DisplayName("날짜를 확인하기 전에 일기 소유권부터 검사한다")
    void ownershipFirst() throws Exception {
        given(voices.queryOwnedById(7L, "owner")).willThrow(VoiceHandler.NO_PERMISSION);
        reject(delete(PATH).header(HEADER, "invalid"), 4151);
    }

    private void ownedDiary(LocalDate date) {
        given(voices.queryOwnedById(7L, "owner"))
                .willReturn(Voice.builder().createdDate(date.atStartOfDay()).build());
    }

    private void reject(MockHttpServletRequestBuilder request, int expectedCode) throws Exception {
        var result = mvc.perform(request);
        verify(chats, never()).deleteTriggerAndSessionByVoiceId(7L);
        verify(voices, never()).deleteById(7L);
        result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(expectedCode));
    }
}
