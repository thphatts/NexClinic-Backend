package com.thphatts.clinicportal.modules.ai.controller;

import com.thphatts.clinicportal.modules.ai.dto.AiChatRequest;
import com.thphatts.clinicportal.modules.ai.dto.SymptomAnalysisRequest;
import com.thphatts.clinicportal.modules.ai.dto.AiChatResponse;
import com.thphatts.clinicportal.modules.patient.dto.MedicalRecordSummaryResponse;
import com.thphatts.clinicportal.modules.ai.dto.SymptomAnalysisResponse;
import com.thphatts.clinicportal.config.security.UserPrincipal;
import com.thphatts.clinicportal.modules.ai.dto.AiAgentActionResult;
import com.thphatts.clinicportal.modules.ai.service.AiService;
import com.thphatts.clinicportal.modules.ai.service.agent.AiAgentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
public class AiController {

    private final AiService aiService;
    private final AiAgentService aiAgentService;

    @PostMapping("/chat")
    public ResponseEntity<AiChatResponse> chat(@Valid @RequestBody AiChatRequest request, @AuthenticationPrincipal UserPrincipal currentUser) {
        AiChatResponse response = aiService.chat(request, currentUser);
        return ResponseEntity.ok(response);
    }

    @GetMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(
            @RequestParam String message,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String context,
            @AuthenticationPrincipal UserPrincipal currentUser
    ) {
        return aiService.streamChat(new AiChatRequest(message, sessionId, context), currentUser);
    }

    @PostMapping("/agent/action")
    @PreAuthorize("isAuthenticated()")
    // Annotation dùng để chặn truy cập nếu User chưa đăng nhập
    public ResponseEntity<AiAgentActionResult> processAgentAction(@RequestParam String command,@AuthenticationPrincipal UserPrincipal currentUser) {
        AiAgentActionResult result = aiAgentService.processUserAction(command, currentUser);
        return ResponseEntity.ok(result);   
    }

    @PostMapping("/analyze-symptoms")
    public ResponseEntity<SymptomAnalysisResponse> analyzeSymptoms(@Valid @RequestBody SymptomAnalysisRequest request) {
        SymptomAnalysisResponse response = aiService.analyzeSymptoms(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/summarize-medical-record/{id}")
    @PreAuthorize("isAuthenticated()")
    // Annotation dùng để chặn truy cập nếu User chưa đăng nhập
    public ResponseEntity<MedicalRecordSummaryResponse> summarizeMedicalRecord(@PathVariable Long id, @AuthenticationPrincipal UserPrincipal currentUser) {
        MedicalRecordSummaryResponse response = aiService.summarizeMedicalRecord(id, currentUser);
        return ResponseEntity.ok(response);
    }
}
