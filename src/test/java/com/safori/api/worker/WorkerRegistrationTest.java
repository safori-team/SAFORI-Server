package com.safori.api.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.safori.api.operator.dto.CreateOrganizationRequest;
import com.safori.api.operator.service.CreateOrganizationUseCase;
import com.safori.domain.account.entity.BackofficeAccountStatus;
import com.safori.domain.account.repository.BackofficeAccountRepository;
import com.safori.domain.organization.repository.OrganizationMemberRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * 담당자 등록: 관리자 기관에 바로 ACTIVE 담당자로 소속, 등록한 계정으로 CARE_WORKER 로그인.
 */
@SpringBootTest
@Transactional
class WorkerRegistrationTest {

    private static final String REGISTER = "/v1/api/admin/managers";

    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy springSecurityFilterChain;
    @Autowired ObjectMapper objectMapper;
    @Autowired CreateOrganizationUseCase createOrganizationUseCase;
    @Autowired EntityManager entityManager;
    @Autowired BackofficeAccountRepository accountRepository;
    @Autowired OrganizationMemberRepository memberRepository;

    private MockMvc mockMvc;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = webAppContextSetup(context).addFilters(springSecurityFilterChain).build();
        createOrganizationUseCase.execute(CreateOrganizationRequest.builder()
                .organizationName("사포리 복지관").adminLoginId("orgadmin01").adminPassword("tempPass1234")
                .adminName("이관리").adminPhone("01011112222").build());
        adminToken = "Bearer " + signIn("orgadmin01", "tempPass1234")
                .andReturn().getResponse().getContentAsString().transform(this::accessToken);
    }

    @Test
    @DisplayName("등록한 담당자는 바로 ACTIVE로 소속되고, 그 계정으로 로그인하면 role=CARE_WORKER")
    void registeredWorkerCanSignIn() throws Exception {
        register(body("worker01", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.managerId").isNotEmpty())
                .andExpect(jsonPath("$.result.loginId").value("worker01"));

        var account = accountRepository.findByLoginId("worker01").orElseThrow();
        assertThat(account.getPhone()).isEqualTo("01012345678");
        assertThat(memberRepository.findCurrentByAccount(account).orElseThrow().getJobTitle()).isEqualTo("사회복지사");

        signIn("worker01", "workPass1234")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.role").value("CARE_WORKER"));
    }

    @Test
    @DisplayName("비활성화로 등록하면 로그인 불가(4351), 아이디 중복은 4350, 비밀번호 규칙 위반은 400")
    void inactiveDuplicateAndInvalidInput() throws Exception {
        register(body("worker02", false)).andExpect(status().isOk());
        signIn("worker02", "workPass1234").andExpect(jsonPath("$.code").value(4351));

        register(body("worker02", true)).andExpect(jsonPath("$.code").value(4350));

        register(body("worker03", true).replace("workPass1234", "onlyletters"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("정보 수정: 이름·연락처·직종이 바뀌고, 비활성화하면 로그인 불가. 없는 담당자·관리자 본인은 4307")
    void updateWorker() throws Exception {
        String managerId = objectMapper.readTree(register(body("worker04", true))
                .andReturn().getResponse().getContentAsString()).at("/result/managerId").asText();

        update(managerId, """
                {"name":"박수정","phone":"01099998888","jobTitle":"생활복지사","active":false}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.name").value("박수정"))
                .andExpect(jsonPath("$.result.phone").value("01099998888"))
                .andExpect(jsonPath("$.result.jobTitle").value("생활복지사"))
                .andExpect(jsonPath("$.result.active").value(false));
        signIn("worker04", "workPass1234").andExpect(jsonPath("$.code").value(4351));

        String validBody = """
                {"name":"박수정","phone":"01099998888","jobTitle":"생활복지사","active":true}
                """;
        update("no-such-manager", validBody).andExpect(jsonPath("$.code").value(4307));
        String adminId = accountRepository.findByLoginId("orgadmin01").orElseThrow().getAccountUuid();
        update(adminId, validBody).andExpect(jsonPath("$.code").value(4307));
    }

    @Test
    @DisplayName("담당자를 정지한 뒤 이전 화면에서 저장하면 계정과 직종을 변경하지 않고 4309를 반환한다")
    void staleWorkerEditCannotReactivateAccount() throws Exception {
        register(body("worker05", true)).andExpect(status().isOk());
        var account = accountRepository.findByLoginId("worker05").orElseThrow();
        String id = account.getAccountUuid();
        update(id, """
                {"name":"박담당","phone":"01012345678","jobTitle":"사회복지사","active":false}
                """).andExpect(status().isOk());
        long suspendedVersion = account.getAuthVersion();
        String change = """
                {"name":"박수정","phone":"01099998888","jobTitle":"생활복지사","active":true}
                """;

        update(id, change, "true").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(4309));
        assertThat(account.isActive()).isFalse();
        assertThat(account.getAuthVersion()).isEqualTo(suspendedVersion);
        assertThat(account.getName()).isEqualTo("박담당");
        assertThat(account.getPhone()).isEqualTo("01012345678");
        assertThat(memberRepository.findCurrentByAccount(account).orElseThrow().getJobTitle()).isEqualTo("사회복지사");

        update(id, change, "false").andExpect(status().isOk())
                .andExpect(jsonPath("$.result.active").value(true))
                .andExpect(jsonPath("$.result.name").value("박수정"));
    }

    @Test
    @DisplayName("영속성 컨텍스트에 활성 상태가 남아 있어도 잠근 계정의 최신 상태로 충돌을 판단한다")
    void stalePersistenceContextCannotBypassStatusCheck() throws Exception {
        register(body("worker07", true)).andExpect(status().isOk());
        var cached = accountRepository.findByLoginId("worker07").orElseThrow();
        long suspendedVersion = cached.getAuthVersion() + 1;
        // 다른 요청이 먼저 정지한 상황을 재현한다. 벌크 수정은 이미 읽은 엔티티를 갱신하지 않는다.
        entityManager.createQuery("""
                update BackofficeAccount a set a.status = :status, a.authVersion = a.authVersion + 1
                where a.id = :id
                """).setParameter("status", BackofficeAccountStatus.SUSPENDED)
                .setParameter("id", cached.getId()).executeUpdate();
        assertThat(cached.isActive()).isTrue();

        update(cached.getAccountUuid(), """
                {"name":"박수정","phone":"01099998888","jobTitle":"생활복지사","active":true}
                """, "true").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(4309));

        entityManager.flush();
        entityManager.clear();
        var stored = accountRepository.findByLoginId("worker07").orElseThrow();
        assertThat(stored.isActive()).isFalse();
        assertThat(stored.getAuthVersion()).isEqualTo(suspendedVersion);
        assertThat(stored.getName()).isEqualTo("박담당");
    }

    @Test
    @DisplayName("담당자 수정에서 잘못된 상태 헤더는 400으로 거절하고 다른 역할은 기존처럼 4307로 처리한다")
    void invalidWorkerPrecondition() throws Exception {
        register(body("worker06", true)).andExpect(status().isOk());
        var account = accountRepository.findByLoginId("worker06").orElseThrow();
        String change = """
                {"name":"박수정","phone":"01099998888","jobTitle":"생활복지사","active":false}
                """;
        update(account.getAccountUuid(), change, "1")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4000));
        assertThat(account.isActive()).isTrue();
        assertThat(account.getName()).isEqualTo("박담당");
        String adminId = accountRepository.findByLoginId("orgadmin01").orElseThrow().getAccountUuid();
        update(adminId, change, "false").andExpect(jsonPath("$.code").value(4307));
    }

    private ResultActions update(String managerId, String body, String expectedActive) throws Exception {
        return mockMvc.perform(put(REGISTER + "/" + managerId).header(HttpHeaders.AUTHORIZATION, adminToken)
                .header("X-Expected-Active", expectedActive)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions update(String managerId, String body) throws Exception {
        return mockMvc.perform(put(REGISTER + "/" + managerId).header(HttpHeaders.AUTHORIZATION, adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(String loginId, boolean active) {
        return """
                {"name":"박담당","phone":"010-1234-5678","jobTitle":"사회복지사","active":%s,
                 "loginId":"%s","password":"workPass1234"}
                """.formatted(active, loginId);
    }

    private ResultActions register(String body) throws Exception {
        return mockMvc.perform(post(REGISTER).header(HttpHeaders.AUTHORIZATION, adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions signIn(String username, String password) throws Exception {
        return mockMvc.perform(post("/v1/api/auth/sign-in").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
    }

    private String accessToken(String responseBody) {
        try {
            return objectMapper.readTree(responseBody).at("/result/accessToken").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
