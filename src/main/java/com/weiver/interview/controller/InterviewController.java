package com.weiver.interview.controller;

import com.weiver.global.common.ApiResponse;
import com.weiver.global.common.UserRole;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.security.principal.AuthenticatedPrincipal;
import com.weiver.interview.dto.response.InterviewAnalysisSubmitResponse;
import com.weiver.interview.dto.response.InterviewAnswerAudioResponseDTO;
import com.weiver.interview.dto.response.InterviewReportDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewSessionDetailResponseDTO;
import com.weiver.interview.dto.response.InterviewTranscriptResponseDTO;
import com.weiver.interview.service.InterviewAnswerVoiceService;
import com.weiver.interview.service.InterviewFlowService;
import com.weiver.interview.service.InterviewHistoryService;
import com.weiver.interview.service.InterviewReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@Tag(name = "Interview", description = "AI 면접 세션 REST API")
@RestController
@RequestMapping("/api/interviews")
@RequiredArgsConstructor
public class InterviewController {

    private final InterviewFlowService interviewFlowService;
    private final InterviewAnswerVoiceService interviewAnswerVoiceService;
    private final InterviewHistoryService interviewHistoryService;
    private final InterviewReportService interviewReportService;

    @Operation(
            summary = "면접 분석 요청 (면접 결과 제출)",
            description = "종료된 면접 세션의 최종 평가 생성을 구직자가 직접 요청한다. "
                    + "AI 서버에 면접 스크립트 저장을 요청하고, 저장이 끝나면 서버가 이어서 리포트 생성을 요청한다.\n\n"
                    + "- 면접이 종료(FINISHED)된 세션만 요청할 수 있다(그 전이면 `INTERVIEW_NOT_FINISHED`).\n"
                    + "- 제출한 뒤 실패(FAILED)한 면접은 다시 제출할 수 있다. 스크립트 저장부터 다시 한다.\n"
                    + "- 이미 요청한 면접이면 `INTERVIEW_ANALYSIS_ALREADY_REQUESTED`로 거절된다.\n"
                    + "- 질문을 받지 못해 제출하기 전에 실패한 면접이면 `INTERVIEW_NOT_SUBMITTABLE`로 거절된다. "
                    + "새 면접을 시작해야 한다.\n"
                    + "- 제출할 세션은 공고별 목록(`GET /api/job-postings/{postingPublicId}/interviews`)의 "
                    + "`status`가 `FINISHED`이거나 제출한 뒤 `FAILED`가 된 세션이다."
    )
    @PostMapping("/{interviewSessionId}/analysis")
    public ResponseEntity<ApiResponse<InterviewAnalysisSubmitResponse>> requestInterviewAnalysis(
            @Parameter(description = "분석을 요청할 면접 세션 ID(UUID)") @PathVariable UUID interviewSessionId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        InterviewAnalysisSubmitResponse response =
                interviewFlowService.requestAnalysis(interviewSessionId, principal.publicId());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(
            summary = "AI 면접 답변 녹음 제출 (서버 STT)",
            description = "답변 녹음 파일을 서버가 텍스트로 변환해 답변으로 반영한다. 인식된 텍스트는 응답에 포함되지 않으며, "
                    + "다음 질문은 기존처럼 STOMP `QUESTION_READY`로 전달된다. 기존 텍스트 답변 경로(STOMP `/answers`)도 유지된다. "
                    + "두 경로 모두 이미 보낸 답변은 바꿀 수 없다.\n\n"
                    + "- 요청: `multipart/form-data` — `file`(녹음 파일), `question_code`, `sequence` "
                    + "(+ `Authorization`, `X-XSRF-TOKEN` 헤더)\n"
                    + "- 허용 형식: `audio/webm`, `audio/ogg`, `audio/mp4` (브라우저 녹음 형식). 최대 10MB, 답변 최대 120초\n\n"
                    + "**오류 코드**\n"
                    + "- 400 `INTERVIEW_ANSWER_AUDIO_INVALID`: 빈 파일 또는 허용 외 형식 / 400 `INTERVIEW_ANSWER_TOO_LONG`: 녹음이 120초(+여유 5초) 초과\n"
                    + "- 400 `BAD_REQUEST`: 대상 질문이 없거나 이미 답변한 질문\n"
                    + "- 413 `INTERVIEW_ANSWER_AUDIO_TOO_LARGE`: 업로드 한도(10MB) 초과\n"
                    + "- 409 `INTERVIEW_QUESTION_NOT_READY` / `INTERVIEW_ALREADY_COMPLETED`: 지금 답변할 수 없는 상태\n"
                    + "- 409 `APPLICANT_ANALYSIS_NOT_COMPLETED`: 공고가 없거나 공고 분석이 완료되지 않은 면접(음성 인식 전에 거절)\n"
                    + "- 422 `INTERVIEW_ANSWER_NOT_RECOGNIZED`: 음성이 인식되지 않음(재녹음 안내)\n"
                    + "- 429 `SPEECH_PROVIDER_RATE_LIMITED`: 음성 인식 한도 초과(잠시 후 재업로드) / 502 `SPEECH_TRANSCRIPTION_FAILED`: 음성 인식 실패(재업로드 안내)"
    )
    @PostMapping(value = "/{interviewSessionId}/answers/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<InterviewAnswerAudioResponseDTO>> submitAudioAnswer(
            @Parameter(description = "면접 세션 ID(UUID)") @PathVariable UUID interviewSessionId,
            @Parameter(description = "답변 녹음 파일(webm, ogg, mp4)") @RequestPart("file") MultipartFile file,
            @Parameter(description = "답변 대상 질문 코드", example = "S_01_00") @RequestParam("question_code") String questionCode,
            @Parameter(description = "답변 대상 질문 순서", example = "1") @RequestParam("sequence") Integer sequence,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        InterviewAnswerAudioResponseDTO response = interviewAnswerVoiceService.submitAudioAnswer(
                interviewSessionId, principal.publicId(), questionCode, sequence, file);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(
            summary = "면접 세션 상세·리포트 조회",
            description = "내 면접 세션의 상태 원문과 시작 공고, 상세 리포트를 돌려준다.\n\n"
                    + "- `posting_public_id`: 공고 연결 이전에 만든 세션은 null\n"
                    + "- `report`: 이 세션의 상세 리포트가 저장돼 있을 때만 `{skill_analysis, culture_analysis}`, 없으면 null\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `INTERVIEW_SESSION_NOT_FOUND`(없거나 타인 세션)"
    )
    @GetMapping("/{interviewSessionId}")
    public ResponseEntity<ApiResponse<InterviewSessionDetailResponseDTO>> getInterviewSession(
            @Parameter(description = "면접 세션 ID(UUID)") @PathVariable UUID interviewSessionId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        InterviewSessionDetailResponseDTO response =
                interviewHistoryService.getDetail(principal.publicId(), interviewSessionId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(
            summary = "역량 리포트 상세 조회",
            description = "내 면접 세션의 리포트를 화면 값으로 가공해 돌려준다.\n\n"
                    + "- `skill_fit.overall_score`: 기술핏 총점(0~100 척도, 실제 20~100). 역량 6개와 기술 정확성 중 점수가 있는 "
                    + "기준의 평균(1~5)을 환산한 값. 점수가 있는 기준이 없으면 null\n"
                    + "- `skill_fit.competencies`: 역량 6개의 퍼센트(점수 1~5 ×20)와 근거 질문 코드(`evidence_question_codes`, 빈 배열 가능). "
                    + "순서는 성장가능성, 일관성, 문제해결력, 논리성, 협업 및 팀워크, 대처능력으로 고정. 점수가 없는 역량은 빠짐. "
                    + "`description`은 AI 평가 이유(없으면 null)\n"
                    + "- `skill_fit.competency_summary`: 퍼센트 상위 2개 역량으로 서버가 만든 요약 문장. 역량이 없으면 null\n"
                    + "- `skill_fit.technical_accuracy`: 항상 있는 객체. 기술 정확성 등급(`level`, 1~5 또는 null)과 "
                    + "평가 이유(`description`). `level`이 null이면 `description`은 측정하지 못한 이유\n"
                    + "- `skill_fit.skill_tags`: 이 면접에서 나온 기술스택 키워드. 없거나 면접별 저장 이전의 리포트면 빈 배열\n"
                    + "- `culture_fit.culturefit_style`: 이 세션의 좌표로 판정한 스타일. "
                    + "`culturefit_style_description`은 그 스타일의 고정 설명문(스타일이 없으면 null)\n"
                    + "- `culture_fit.axes`: 4개 문화 축과 하위 가치의 퍼센트, `top_two_axes`: 점수 상위 2개 축\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `INTERVIEW_SESSION_NOT_FOUND`(없거나 타인 세션) "
                    + "/ 404 `DETAIL_ANALYSIS_REPORT_NOT_FOUND`(리포트가 아직 없음)"
    )
    @GetMapping("/{interviewSessionId}/report")
    public ResponseEntity<ApiResponse<InterviewReportDetailResponseDTO>> getInterviewReport(
            @Parameter(description = "면접 세션 ID(UUID)") @PathVariable UUID interviewSessionId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        String applicantPublicId = requireApplicant(principal);
        return ResponseEntity.ok(ApiResponse.success(
                interviewReportService.getReport(applicantPublicId, interviewSessionId)));
    }

    @Operation(
            summary = "면접 스크립트 조회",
            description = "내 면접 세션의 문답을 기술 면접(`skill`, 질문 코드 `S_`)과 컬처 면접(`culture`, 질문 코드 `C_`)으로 "
                    + "나눠 돌려준다. 역량·가치별 구분은 저장돼 있지 않다.\n\n"
                    + "- 401 `UNAUTHORIZED` / 403 `FORBIDDEN`(구직자 아님) / 404 `INTERVIEW_SESSION_NOT_FOUND`(없거나 타인 세션)"
    )
    @GetMapping("/{interviewSessionId}/transcript")
    public ResponseEntity<ApiResponse<InterviewTranscriptResponseDTO>> getInterviewTranscript(
            @Parameter(description = "면접 세션 ID(UUID)") @PathVariable UUID interviewSessionId,
            @AuthenticationPrincipal @Parameter(hidden = true) AuthenticatedPrincipal principal
    ) {
        String applicantPublicId = requireApplicant(principal);
        return ResponseEntity.ok(ApiResponse.success(
                interviewReportService.getTranscript(applicantPublicId, interviewSessionId)));
    }

    private String requireApplicant(AuthenticatedPrincipal principal) {
        if (principal == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (principal.role() != UserRole.APPLICANT) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return principal.publicId();
    }
}
