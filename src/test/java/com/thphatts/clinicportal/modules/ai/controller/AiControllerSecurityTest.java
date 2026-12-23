package com.thphatts.clinicportal.modules.ai.controller;

import com.thphatts.clinicportal.config.security.CustomUserDetailsService;
import com.thphatts.clinicportal.config.security.JwtAuthenticationFilter;
import com.thphatts.clinicportal.config.security.JwtTokenProvider;
import com.thphatts.clinicportal.config.security.SecurityConfig;
import com.thphatts.clinicportal.config.security.UserPrincipal;
import com.thphatts.clinicportal.modules.ai.dto.AiChatRequest;
import com.thphatts.clinicportal.modules.ai.service.AiService;
import com.thphatts.clinicportal.modules.ai.service.agent.AiAgentService;
import com.thphatts.clinicportal.modules.user.entity.User;
import com.thphatts.clinicportal.modules.user.entity.enums.Role;
import com.thphatts.clinicportal.modules.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtTokenProvider.class, CustomUserDetailsService.class})
@TestPropertySource(properties = {
        "app.jwt.secret=c2VjcmV0S2V5Rm9ySnd0VG9rZW5HZW5lcmF0aW9uVGVzdGluZ1B1cnBvc2VzT25seTEyMzQ1Njc4OTA=",
        "app.jwt.expiration-ms=86400000"
})
@DisplayName("AiController Security Tests")
class AiControllerSecurityTest {

    private static final String PATIENT_ID = "patient-1";
    private static final String PATIENT_USERNAME = "patient";
    private static final String CHAT_PAYLOAD = "{\"message\":\"xin chào\"}";
    private static final String SYMPTOM_PAYLOAD =
            "{\"symptoms\":\"ho\",\"durationDays\":1,\"patientAge\":30,\"medicalHistory\":\"Không\"}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private UserRepository userRepository;

    @MockBean
    private AiService aiService;

    @MockBean
    private AiAgentService aiAgentService;

    @MockBean
    private StringRedisTemplate stringRedisTemplate;

    private String jwtToken;

    @BeforeEach
    void setUp() {
        User patient = User.builder()
                .id(PATIENT_ID)
                .username(PATIENT_USERNAME)
                .email("patient@example.com")
                .password("encoded-password")
                .role(Role.ROLE_PATIENT)
                .build();
        jwtToken = jwtTokenProvider.generateToken(patient);
        when(userRepository.findByUsername(PATIENT_USERNAME)).thenReturn(Optional.of(patient));
    }

    @Test
    @DisplayName("Từ chối mọi endpoint AI khi không có Authorization")
    void anonymousRequestsAreForbiddenWithoutCallingServices() throws Exception {
        mockMvc.perform(post("/api/v1/ai/summarize-medical-record/1"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CHAT_PAYLOAD))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/ai/chat/stream").param("message", "x"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/ai/agent/action").param("command", "x"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/ai/analyze-symptoms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SYMPTOM_PAYLOAD))
                .andExpect(status().isForbidden());

        verifyNoInteractions(aiService, aiAgentService);
    }

    @Test
    @DisplayName("JWT bệnh nhân được truyền thành UserPrincipal tới các service AI")
    void authenticatedPatientIsPassedToAiServices() throws Exception {
        AiChatRequest chatRequest = new AiChatRequest("xin chào", null, null);
        AiChatRequest streamRequest = new AiChatRequest("x", null, null);
        SseEmitter emitter = new SseEmitter();
        when(aiService.streamChat(eq(streamRequest), any(UserPrincipal.class))).thenReturn(emitter);

        mockMvc.perform(post("/api/v1/ai/chat")
                        .header("Authorization", "Bearer " + jwtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CHAT_PAYLOAD))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/ai/chat/stream")
                        .header("Authorization", "Bearer " + jwtToken)
                        .param("message", "x"))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());
        emitter.complete();

        mockMvc.perform(post("/api/v1/ai/agent/action")
                        .header("Authorization", "Bearer " + jwtToken)
                        .param("command", "x"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/ai/summarize-medical-record/1")
                        .header("Authorization", "Bearer " + jwtToken))
                .andExpect(status().isOk());

        verify(aiService).chat(eq(chatRequest), argThat(AiControllerSecurityTest::isExpectedPatient));
        verify(aiService).streamChat(eq(streamRequest), argThat(AiControllerSecurityTest::isExpectedPatient));
        verify(aiAgentService).processUserAction(eq("x"), argThat(AiControllerSecurityTest::isExpectedPatient));
        verify(aiService).summarizeMedicalRecord(eq(1L), argThat(AiControllerSecurityTest::isExpectedPatient));
    }

    private static boolean isExpectedPatient(UserPrincipal user) {
        return user != null
                && PATIENT_ID.equals(user.getUserId())
                && PATIENT_USERNAME.equals(user.getUsername())
                && user.getRole() == Role.ROLE_PATIENT;
    }
}
