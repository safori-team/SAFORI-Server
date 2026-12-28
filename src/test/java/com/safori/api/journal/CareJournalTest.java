package com.safori.api.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.safori.api.operator.dto.CreateOrganizationRequest;
import com.safori.api.operator.service.CreateOrganizationUseCase;
import com.safori.domain.user.entity.Gender;
import com.safori.domain.user.service.UserDomainService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * 일지: 폼(하위 항목 트리), 등록(폼 규칙 검사·작성 당시 상태 스냅샷), 상세(섹션별 트리), 대상자 상세의 최근 조치 기록.
 */
// 동시 요청 테스트는 트랜잭션을 실제 커밋하므로 다른 테스트와 DB를 공유하지 않는다.
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:journal;MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE")
@Transactional
class CareJournalTest {

    private static final String KEY_HEADER = "Idempotency-Key";
    private static final String VALID_BODY = journal("""
            {"optionCode":"VISIT"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
            """);
    private static final String RECIPIENTS = "/v1/api/admin/care-recipients";

    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy springSecurityFilterChain;
    @Autowired ObjectMapper objectMapper;
    @Autowired CreateOrganizationUseCase createOrganizationUseCase;
    @Autowired UserDomainService userDomainService;

    private MockMvc mockMvc;
    private String token;
    private String adminToken;
    private String recipient;
    private String managerId;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = webAppContextSetup(context).addFilters(springSecurityFilterChain).build();
        createOrganizationUseCase.execute(CreateOrganizationRequest.builder()
                .organizationName("행복복지관").adminLoginId("orgadmin01").adminPassword("tempPass1234")
                .adminName("이관리").adminPhone("01011112222").build());
        String body = mockMvc.perform(post("/v1/api/auth/sign-in").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"orgadmin01\",\"password\":\"tempPass1234\"}"))
                .andReturn().getResponse().getContentAsString();
        token = "Bearer " + objectMapper.readTree(body).at("/result/accessToken").asText();

        userDomainService.registerUser("elder001", "elderPass1", "김영희", Gender.FEMALE, LocalDate.of(1960, 3, 12), null, null);
        recipient = json(perform(post(RECIPIENTS), "{\"loginId\":\"elder001\"}")).at("/result/recipientPublicId").asText();
        perform(post("/v1/api/admin/dev/care-recipients/" + recipient + "/records"),
                "{\"reasonType\":\"SAME_EMOTION_REPEAT\",\"reasonMessage\":\"최근 일기 3건 중 2건에서 슬픔 계열 감정이 반복됐어요.\"}");

        // 일지는 현재 담당자만 쓴다. 담당자를 배정하고 담당자로 진행한다.
        managerId = json(perform(post("/v1/api/admin/managers"), """
                {"name":"박지현","phone":"01012345678","jobTitle":"사회복지사","active":true,
                 "loginId":"worker001","password":"workPass1234"}
                """)).at("/result/managerId").asText();
        perform(post(RECIPIENTS + "/" + recipient + "/manager"), "{\"managerId\":\"" + managerId + "\"}");
        adminToken = token;
        token = workerToken("worker001");
    }

    @Test
    @DisplayName("폼: 섹션 순서와 하위 항목(정서 변화 → 6개)")
    void form() throws Exception {
        perform(get("/v1/api/admin/journal-form"), null)
                .andExpect(jsonPath("$.result.groups[*].code").value(contains("METHOD", "RESULT", "CONDITION", "ACTION", "FOLLOW_UP")))
                .andExpect(jsonPath("$.result.groups[2].options[1].code").value("EMOTION_CHANGE"))
                .andExpect(jsonPath("$.result.groups[2].options[1].children.length()").value(6))
                .andExpect(jsonPath("$.result.groups[2].options[0].exclusive").value(true));
    }

    @Test
    @DisplayName("등록 → 상세(섹션별 트리·작성 당시 상태) → 대상자 상세 최근 조치 기록·목록 최근 안부 확인")
    void writeAndRead() throws Exception {
        String journalId = json(perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"VISIT"},{"optionCode":"CONTACTED"},
                {"optionCode":"EMOTION_CHANGE"},{"optionCode":"LONELINESS"},{"optionCode":"EMOTION_OTHER","text":"자녀 이야기에 눈물"},
                {"optionCode":"WELLBEING_CHECKED"},{"optionCode":"GUARDIAN_CONTACT_NEEDED"}
                """)).andExpect(status().isOk())).at("/result/journalId").asText();

        perform(get(RECIPIENTS + "/" + recipient + "/journals/" + journalId), null)
                .andExpect(jsonPath("$.result.recipientName").value("김영희"))
                .andExpect(jsonPath("$.result.writerName").value("박지현"))
                .andExpect(jsonPath("$.result.statusCode").value("CAUTION"))
                .andExpect(jsonPath("$.result.processingStatus").value("UNCHECKED"))
                .andExpect(jsonPath("$.result.writtenAt").exists())
                .andExpect(jsonPath("$.result.guardianVisible").value(true))
                .andExpect(jsonPath("$.result.sections[*].code").value(contains("METHOD", "RESULT", "CONDITION", "ACTION", "FOLLOW_UP")))
                .andExpect(jsonPath("$.result.sections[2].items[0].label").value("정서 변화"))
                .andExpect(jsonPath("$.result.sections[2].items[0].children[*].label").value(contains("외로움 표현", "기타")))
                .andExpect(jsonPath("$.result.sections[2].items[0].children[1].text").value("자녀 이야기에 눈물"))
                .andExpect(jsonPath("$.result.reason.title").value("동일 감정 반복"))
                .andExpect(jsonPath("$.result.reason.message").value("최근 일기 3건 중 2건에서 슬픔 계열 감정이 반복됐어요."))
                .andExpect(jsonPath("$.result.reason.guidance").exists());

        perform(get(RECIPIENTS + "/" + recipient), null)
                .andExpect(jsonPath("$.result.recentActions[0].journalId").value(journalId))
                .andExpect(jsonPath("$.result.recentActions[0].method").value("방문"))
                .andExpect(jsonPath("$.result.recentActions[0].statusCode").value("CAUTION"))
                .andExpect(jsonPath("$.result.recentActions[0].result").value("연락됨"))
                .andExpect(jsonPath("$.result.recentActions[0].actions[0]").value("안부 확인 완료"))
                .andExpect(jsonPath("$.result.recentActions[0].followUps[0]").value("보호자 연락 필요"));
        perform(get(RECIPIENTS), null)
                .andExpect(jsonPath("$.result.recipients.items[0].lastCheckedAt").value("2026-09-13T14:00:00"));
    }

    @Test
    @DisplayName("목록: 기간 안 일지를 확인 일시 최신순으로, 확인 방식·결과·작성 당시 상태와 함께. 이름 검색, 기간 역전은 4460")
    void list() throws Exception {
        perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"PHONE"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
                """).replace("2026-09-13T14:00:00", "2026-09-10T09:00:00"));
        perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"VISIT"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
                """));

        perform(get("/v1/api/admin/journals").param("from", "2026-09-01").param("to", "2026-09-30"), null)
                .andExpect(jsonPath("$.result.journals.totalElements").value(2))
                .andExpect(jsonPath("$.result.journals.items[0].method").value("방문"))
                .andExpect(jsonPath("$.result.journals.items[0].result").value("연락됨"))
                .andExpect(jsonPath("$.result.journals.items[0].statusCode").value("CAUTION"))
                .andExpect(jsonPath("$.result.journals.items[0].reasonMessage").value("최근 일기 3건 중 2건에서 슬픔 계열 감정이 반복됐어요."))
                .andExpect(jsonPath("$.result.journals.items[0].processingStatus").value("UNCHECKED"))
                .andExpect(jsonPath("$.result.journals.items[0].recipientName").value("김영희"))
                .andExpect(jsonPath("$.result.journals.items[0].writerName").value("박지현"))
                .andExpect(jsonPath("$.result.journals.items[1].method").value("전화"));
        perform(get("/v1/api/admin/journals").param("from", "2026-09-11").param("to", "2026-09-13"), null)
                .andExpect(jsonPath("$.result.journals.totalElements").value(1));
        perform(get("/v1/api/admin/journals").param("from", "2026-09-01").param("to", "2026-09-30")
                .param("keyword", "없는이름"), null)
                .andExpect(jsonPath("$.result.journals.totalElements").value(0));
        perform(get("/v1/api/admin/journals").param("from", "2026-09-30").param("to", "2026-09-01"), null)
                .andExpect(jsonPath("$.code").value(4460));
        perform(get("/v1/api/admin/journals"), null)
                .andExpect(jsonPath("$.result.to").value(LocalDate.now().toString()));
    }

    @Test
    @DisplayName("보호자 공개 토글. 보호자는 노션 권한표상 일지 목록·상세가 403")
    void guardianVisibility() throws Exception {
        String shown = json(perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"VISIT"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
                """))).at("/result/journalId").asText();
        String hidden = json(perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"PHONE"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
                """))).at("/result/journalId").asText();
        perform(patch(RECIPIENTS + "/" + recipient + "/journals/" + hidden), "{\"guardianVisible\":false}")
                .andExpect(jsonPath("$.result.guardianVisible").value(false));

        token = adminToken;
        perform(post("/v1/api/admin/guardians"), """
                {"name":"김희영","phone":"010-3333-4444","careRecipientId":"%s","relation":"CHILD","active":true,
                 "loginId":"guard001","password":"guardPass1234"}
                """.formatted(recipient));
        String body = mockMvc.perform(post("/v1/api/auth/sign-in").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"guard001\",\"password\":\"guardPass1234\"}"))
                .andReturn().getResponse().getContentAsString();
        token = "Bearer " + objectMapper.readTree(body).at("/result/accessToken").asText();

        perform(get("/v1/api/admin/journals"), null).andExpect(status().isForbidden());
        perform(get(RECIPIENTS + "/" + recipient + "/journals/" + shown), null).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자는 일지를 쓸 수 없다(4461). 폼 규칙 위반은 4457: 단일 섹션 2개, 특이사항 없음+다른 상태, 부모 없는 하위 항목, 기타 입력 누락, 필수 섹션 누락")
    void invalidSelections() throws Exception {
        String worker = token;
        token = adminToken;
        perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal("""
                {"optionCode":"VISIT"},{"optionCode":"CONTACTED"},{"optionCode":"NO_ISSUE"}
                """)).andExpect(jsonPath("$.code").value(4461));
        token = worker;
        for (String selections : new String[]{
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"PHONE\"},{\"optionCode\":\"CONTACTED\"},{\"optionCode\":\"NO_ISSUE\"}",
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"CONTACTED\"},{\"optionCode\":\"NO_ISSUE\"},{\"optionCode\":\"SLEEP_CHANGE\"}",
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"CONTACTED\"},{\"optionCode\":\"LONELINESS\"}",
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"CONTACTED\"},{\"optionCode\":\"CONDITION_OTHER\"}",
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"CONTACTED\"}",
                "{\"optionCode\":\"VISIT\"},{\"optionCode\":\"CONTACTED\"},{\"optionCode\":\"NO_SUCH\"}"}) {
            perform(post(RECIPIENTS + "/" + recipient + "/journals"), journal(selections))
                    .andExpect(jsonPath("$.code").value(4457));
        }
    }

    @Test
    @DisplayName("성공한 요청 키를 다시 쓰면 내용이나 대소문자가 바뀌어도 기존 일지를 노출하지 않고 거부한다")
    void duplicateKey() throws Exception {
        String key = UUID.randomUUID().toString();
        write(key, VALID_BODY).andExpect(status().isOk());
        write(key, VALID_BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4462)).andExpect(jsonPath("$.result").doesNotExist());
        write(key.toUpperCase(), VALID_BODY.replace("다음 주 재방문", "다른 메모"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(4462));
        expectJournalCount(1);
    }

    @Test
    @DisplayName("내용과 확인 일시가 같아도 키가 다르거나 키를 보내지 않으면 각각 저장한다")
    void separateAndLegacyRequests() throws Exception {
        write(UUID.randomUUID().toString(), VALID_BODY).andExpect(status().isOk());
        write(UUID.randomUUID().toString(), VALID_BODY).andExpect(status().isOk());
        for (int i = 0; i < 2; i++) {
            perform(post(RECIPIENTS + "/" + recipient + "/journals"), VALID_BODY).andExpect(status().isOk());
        }
        expectJournalCount(4);
    }

    @Test
    @DisplayName("빈 값과 UUID 형식이 아닌 키를 거절한다")
    void malformedKeys() throws Exception {
        for (String key : new String[]{"", "invalid", "1-2-3-4-5", UUID.randomUUID() + ",another"}) {
            write(key, VALID_BODY).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4000));
        }
        expectJournalCount(0);
    }

    @Test
    @DisplayName("선택 항목 검증에 실패한 요청의 키로 다시 저장할 수 있다")
    void failedWriteDoesNotReserveKey() throws Exception {
        String key = UUID.randomUUID().toString();
        write(key, VALID_BODY.replace("VISIT", "NOT_AN_OPTION")).andExpect(jsonPath("$.code").value(4457));
        write(key, VALID_BODY).andExpect(status().isOk());
        expectJournalCount(1);
    }

    @Test
    @DisplayName("같은 작성자가 같은 키로 다른 대상자의 일지를 저장할 수 있다")
    void keyIsScopedToRecipient() throws Exception {
        String key = UUID.randomUUID().toString();
        write(key, VALID_BODY).andExpect(status().isOk());
        token = adminToken;
        userDomainService.registerUser("elder002", "elderPass1", "박영희", Gender.FEMALE, LocalDate.of(1960, 3, 12), null, null);
        String other = json(perform(post(RECIPIENTS), "{\"loginId\":\"elder002\"}")).at("/result/recipientPublicId").asText();
        perform(post(RECIPIENTS + "/" + other + "/manager"), "{\"managerId\":\"" + managerId + "\"}").andExpect(status().isOk());
        token = workerToken("worker001");
        perform(post(RECIPIENTS + "/" + other + "/journals").header(KEY_HEADER, key), VALID_BODY)
                .andExpect(status().isOk());
        expectJournalCount(2);
    }

    @Test
    @DisplayName("담당자 변경 후 같은 키로 요청하면 전 담당자는 거부하고 새 담당자는 허용한다")
    void reassignmentTakesPrecedenceOverDuplicate() throws Exception {
        String key = UUID.randomUUID().toString();
        write(key, VALID_BODY).andExpect(status().isOk());
        String formerWorker = token;
        token = adminToken;
        String otherManager = json(perform(post("/v1/api/admin/managers"), """
                {"name":"이은지","phone":"01012345679","jobTitle":"사회복지사","active":true,
                 "loginId":"worker002","password":"workPass1234"}
                """)).at("/result/managerId").asText();
        perform(post(RECIPIENTS + "/" + recipient + "/manager"), "{\"managerId\":\"" + otherManager + "\"}")
                .andExpect(status().isOk());
        token = formerWorker;
        write(key, VALID_BODY).andExpect(status().isForbidden());
        token = workerToken("worker002");
        write(key, VALID_BODY).andExpect(status().isOk());
        expectJournalCount(2);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DirtiesContext
    @DisplayName("두 요청이 동시에 같은 키로 저장하면 하나만 성공하고 나머지는 409를 받는다")
    void concurrentRequests() throws Exception {
        String key = UUID.randomUUID().toString();
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Integer> submit = () -> {
            start.await(10, TimeUnit.SECONDS);
            var response = write(key, VALID_BODY);
            if (response.andReturn().getResponse().getStatus() == 409) {
                response.andExpect(jsonPath("$.code").value(4462));
            }
            return response.andReturn().getResponse().getStatus();
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(submit);
            var second = pool.submit(submit);
            assertThat(new int[]{first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        expectJournalCount(1);
    }

    private ResultActions write(String key, String body) throws Exception {
        return perform(post(RECIPIENTS + "/" + recipient + "/journals").header(KEY_HEADER, key), body);
    }

    private void expectJournalCount(int expected) throws Exception {
        perform(get("/v1/api/admin/journals").param("from", "2026-09-01").param("to", "2026-09-30"), null)
                .andExpect(jsonPath("$.result.journals.totalElements").value(expected));
    }

    private String workerToken(String loginId) throws Exception {
        var signIn = mockMvc.perform(post("/v1/api/auth/sign-in").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"username":"%s","password":"workPass1234"}
                        """.formatted(loginId))).andExpect(status().isOk());
        return "Bearer " + json(signIn).at("/result/accessToken").asText();
    }

    private static String journal(String selections) {
        return """
                {"confirmedAt":"2026-09-13T14:00:00","memo":"다음 주 재방문","guardianVisible":true,
                 "selections":[%s]}
                """.formatted(selections);
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String body) throws Exception {
        request.header(HttpHeaders.AUTHORIZATION, token);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request);
    }

    private JsonNode json(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
