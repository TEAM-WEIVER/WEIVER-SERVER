package com.weiver.global.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

    // ===================== AUTH =====================
    UNAUTHORIZED("UNAUTHORIZED", HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    FORBIDDEN("FORBIDDEN", HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    MISSING_COOKIE("MISSING_COOKIE", HttpStatus.BAD_REQUEST, "필수 쿠키가 누락되었습니다."),
    USER_NOT_FOUND("USER_NOT_FOUND", HttpStatus.NOT_FOUND, "존재하지 않는 사용자입니다."),
    TOO_MANY_LOGIN_ATTEMPTS("TOO_MANY_LOGIN_ATTEMPTS", HttpStatus.TOO_MANY_REQUESTS, "로그인 시도 횟수를 초과했습니다. 잠시 후 다시 시도해 주세요."),

    // ===================== TOKEN =====================
    TOKEN_EXPIRED("TOKEN_EXPIRED", HttpStatus.UNAUTHORIZED, "액세스 토큰이 만료되었습니다."),
    INVALID_TOKEN("INVALID_TOKEN", HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    BLACKLISTED_TOKEN("BLACKLISTED_TOKEN", HttpStatus.UNAUTHORIZED, "로그아웃된 토큰입니다."),
    REFRESH_TOKEN_NOT_FOUND("REFRESH_TOKEN_NOT_FOUND", HttpStatus.UNAUTHORIZED, "리프레시 토큰이 존재하지 않습니다."),
    REFRESH_TOKEN_EXPIRED("REFRESH_TOKEN_EXPIRED", HttpStatus.UNAUTHORIZED, "리프레시 토큰이 만료되었습니다. 다시 로그인해 주세요."),
    TOKEN_REUSE_DETECTED("TOKEN_REUSE_DETECTED", HttpStatus.UNAUTHORIZED, "리프레시 토큰 재사용이 감지되었습니다. 다시 로그인해 주세요."),

    // ===================== EMAIL =====================
    EMAIL_NOT_FOUND("EMAIL_NOT_FOUND", HttpStatus.NOT_FOUND, "이메일 템플릿이 없습니다."),
    EMAIL_ALREADY_EXISTS("EMAIL_ALREADY_EXISTS", HttpStatus.CONFLICT, "이미 사용 중인 이메일입니다."),
    EMAIL_SEND_FAILED("EMAIL_SEND_FAILED", HttpStatus.INTERNAL_SERVER_ERROR, "이메일 인증번호 전송에 실패했습니다."),
    INVALID_VERIFICATION_CODE("INVALID_VERIFICATION_CODE", HttpStatus.BAD_REQUEST, "이메일 인증번호가 올바르지 않습니다."),
    VERIFICATION_CODE_EXPIRED("VERIFICATION_CODE_EXPIRED", HttpStatus.BAD_REQUEST, "이메일 인증번호가 만료되었습니다. 다시 요청해 주세요."),
    TOO_MANY_VERIFICATION_ATTEMPTS("TOO_MANY_VERIFICATION_ATTEMPTS", HttpStatus.BAD_REQUEST, "인증 시도 횟수를 초과했습니다. 잠시 후 다시 시도해 주세요."),
    TOO_MANY_EMAIL_REQUESTS("TOO_MANY_EMAIL_REQUESTS", HttpStatus.TOO_MANY_REQUESTS, "인증번호 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."),
    EMAIL_NOT_VERIFIED("EMAIL_NOT_VERIFIED", HttpStatus.FORBIDDEN, "이메일 인증이 완료되지 않았습니다."),

    // ===================== VALIDATION =====================
    VALIDATION_FAILED("VALIDATION_FAILED", HttpStatus.BAD_REQUEST, "입력값 검증에 실패했습니다."),
    BIND_FAILED("BIND_FAILED", HttpStatus.BAD_REQUEST, "요청 파라미터 처리에 실패했습니다."),
    MALFORMED_JSON("MALFORMED_JSON", HttpStatus.BAD_REQUEST, "요청 본문의 형식이 올바르지 않습니다."),
    METHOD_NOT_ALLOWED("METHOD_NOT_ALLOWED", HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 HTTP 메서드입니다."),
    UNSUPPORTED_MEDIA_TYPE("UNSUPPORTED_MEDIA_TYPE", HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 Content-Type입니다."),

    // ===================== APPLICANT =====================
    APPLICANT_NOT_FOUND("APPLICANT_NOT_FOUND", HttpStatus.NOT_FOUND, "존재하지 않는 사용자입니다."),
    APPLICANT_ALREADY_EXISTS("APPLICANT_ALREADY_EXISTS", HttpStatus.CONFLICT, "이미 가입된 사용자입니다."),
    KAKAO_WITHDRAWAL_UNAVAILABLE("KAKAO_WITHDRAWAL_UNAVAILABLE", HttpStatus.CONFLICT, "현재 카카오가 연결된 계정의 탈퇴를 처리할 수 없습니다."),
    INVALID_PASSWORD("INVALID_PASSWORD", HttpStatus.UNAUTHORIZED, "비밀번호가 올바르지 않습니다."),
    INVALID_CURRENT_PASSWORD("INVALID_CURRENT_PASSWORD", HttpStatus.BAD_REQUEST, "현재 비밀번호가 올바르지 않습니다."),
    INVALID_PASSWORD_REAUTH_TOKEN("INVALID_PASSWORD_REAUTH_TOKEN", HttpStatus.BAD_REQUEST, "비밀번호 재인증이 만료되었거나 유효하지 않습니다."),
    PASSWORD_CONFIRM_NOT_MATCH("PASSWORD_CONFIRM_NOT_MATCH", HttpStatus.BAD_REQUEST, "비밀번호와 비밀번호 확인이 일치하지 않습니다."),
    REQUIRED_AGREEMENT_NOT_ACCEPTED("REQUIRED_AGREEMENT_NOT_ACCEPTED", HttpStatus.BAD_REQUEST, "필수 약관에 동의해야 합니다."),
    INVALID_KAKAO_OAUTH_TICKET("INVALID_KAKAO_OAUTH_TICKET", HttpStatus.BAD_REQUEST, "카카오 인증이 만료되었거나 유효하지 않습니다."),
    KAKAO_OAUTH_CANCELLED("KAKAO_OAUTH_CANCELLED", HttpStatus.BAD_REQUEST, "카카오 인증을 취소했습니다."),
    KAKAO_OAUTH_UNAVAILABLE("KAKAO_OAUTH_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE, "현재 카카오 인증을 사용할 수 없습니다."),
    KAKAO_PROVIDER_ERROR("KAKAO_PROVIDER_ERROR", HttpStatus.BAD_GATEWAY, "카카오 인증을 완료할 수 없습니다."),
    KAKAO_ACCOUNT_ALREADY_LINKED("KAKAO_ACCOUNT_ALREADY_LINKED", HttpStatus.CONFLICT, "이미 연결된 카카오 계정입니다."),
    PASSWORD_ALREADY_CONFIGURED("PASSWORD_ALREADY_CONFIGURED", HttpStatus.CONFLICT, "이미 이메일 비밀번호를 사용하고 있습니다."),
    INVALID_SIGNUP_TOKEN("INVALID_SIGNUP_TOKEN", HttpStatus.BAD_REQUEST, "회원가입 토큰이 유효하지 않거나 만료되었습니다."),
    SIGNUP_NOT_COMPLETED("SIGNUP_NOT_COMPLETED", HttpStatus.FORBIDDEN, "회원가입이 완료되지 않은 계정입니다."),
    PROFILE_DOCUMENT_INCOMPLETE("PROFILE_DOCUMENT_INCOMPLETE", HttpStatus.BAD_REQUEST, "제출에 필요한 서류가 모두 작성되지 않았습니다."),
    PROFILE_ALREADY_SUBMITTED("PROFILE_ALREADY_SUBMITTED", HttpStatus.CONFLICT, "이미 제출된 프로필입니다."),

    // ===================== COMPANY =====================
    COMPANY_NOT_FOUND("COMPANY_NOT_FOUND", HttpStatus.NOT_FOUND, "존재하지 않는 기업입니다."),

    // ===================== RESUME =====================
    RESUME_NOT_FOUND("RESUME_NOT_FOUND", HttpStatus.NOT_FOUND, "이력서를 찾을 수 없습니다."),
    RESUME_ALREADY_EXISTS("RESUME_ALREADY_EXISTS", HttpStatus.CONFLICT, "이미 이 공고의 이력서가 있습니다."),
    RESUME_SECTION_NOT_EMPTY("RESUME_SECTION_NOT_EMPTY", HttpStatus.CONFLICT, "항목이 있는 섹션은 '해당 없음'으로 바꿀 수 없습니다."),
    RESUME_INCOMPLETE("RESUME_INCOMPLETE", HttpStatus.CONFLICT, "학력을 1건 이상 입력해야 작성 완료할 수 있습니다."),
    EDUCATION_NOT_FOUND("EDUCATION_NOT_FOUND", HttpStatus.NOT_FOUND, "학력 정보를 찾을 수 없습니다."),
    CERTIFICATION_NOT_FOUND("CERTIFICATION_NOT_FOUND", HttpStatus.NOT_FOUND, "자격증 정보를 찾을 수 없습니다."),
    AWARD_NOT_FOUND("AWARD_NOT_FOUND", HttpStatus.NOT_FOUND, "수상 이력을 찾을 수 없습니다."),
    EXPERIENCE_NOT_FOUND("EXPERIENCE_NOT_FOUND", HttpStatus.NOT_FOUND, "경력 정보를 찾을 수 없습니다."),
    PORTFOLIO_NOT_FOUND("PORTFOLIO_NOT_FOUND", HttpStatus.NOT_FOUND, "포트폴리오를 찾을 수 없습니다."),
    PORTFOLIO_ALREADY_EXISTS("PORTFOLIO_ALREADY_EXISTS", HttpStatus.CONFLICT, "이미 포트폴리오가 존재합니다."),
    PORTFOLIO_INVALID_FILE_TYPE("PORTFOLIO_INVALID_FILE_TYPE", HttpStatus.BAD_REQUEST, "포트폴리오 파일은 PDF만 업로드할 수 있습니다."),
    PORTFOLIO_FILE_TOO_LARGE("PORTFOLIO_FILE_TOO_LARGE", HttpStatus.PAYLOAD_TOO_LARGE, "포트폴리오 파일이 허용된 크기(10MB)를 초과했습니다."),
    PORTFOLIO_FILE_LOCKED("PORTFOLIO_FILE_LOCKED", HttpStatus.CONFLICT, "프로필 분석이 진행 중이라 포트폴리오 파일을 교체할 수 없습니다."),

    // ===================== REPORT =====================
    REPORT_NOT_FOUND("REPORT_NOT_FOUND", HttpStatus.NOT_FOUND, "보고서를 찾을 수 없습니다."),


    // ===================== ESSAY-ANSWER =====================
    ESSAY_ANSWER_NOT_FOUND("ESSAY_ANSWER_NOT_FOUND", HttpStatus.NOT_FOUND, "자기소개서를 찾을 수 없습니다."),
    ESSAY_QUESTION_NOT_FOUND("ESSAY_QUESTION_NOT_FOUND", HttpStatus.NOT_FOUND, "자기소개서 문항을 찾을 수 없습니다."),
    ESSAY_ANSWER_ALREADY_EXISTS("ESSAY_ANSWER_ALREADY_EXISTS", HttpStatus.CONFLICT, "이미 자기소개서가 존재합니다."),
    ESSAY_ANSWER_COUNT_MISMATCH("ESSAY_ANSWER_COUNT_MISMATCH", HttpStatus.BAD_REQUEST, "자기소개서 답변 개수가 올바르지 않습니다."),
    ESSAY_ANSWER_QUESTION_MISMATCH("ESSAY_ANSWER_QUESTION_MISMATCH", HttpStatus.BAD_REQUEST, "자기소개서 답변 문항이 요청과 일치하지 않습니다."),
    ESSAY_ANSWER_TOO_LONG("ESSAY_ANSWER_TOO_LONG", HttpStatus.BAD_REQUEST, "자기소개서 답변이 허용된 최대 글자 수를 초과했습니다."),

    // ===================== NOTIFICATION =====================
    NOTIFICATION_NOT_FOUND("NOTIFICATION_NOT_FOUND", HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다."),
    NOTIFICATION_FORBIDDEN("NOTIFICATION_FORBIDDEN", HttpStatus.FORBIDDEN, "해당 알림에 대한 접근 권한이 없습니다."),

    // ===================== JOB_POSTING =====================
    JOB_POSTING_NOT_FOUND("JOB_POSTING_NOT_FOUND", HttpStatus.NOT_FOUND, "존재하지 않는 공고입니다."),
    POSTING_DOCUMENTS_INCOMPLETE("POSTING_DOCUMENTS_INCOMPLETE", HttpStatus.CONFLICT, "제출에 필요한 공고별 서류가 없습니다."),
    POSTING_ANALYSIS_IN_PROGRESS("POSTING_ANALYSIS_IN_PROGRESS", HttpStatus.CONFLICT, "분석이 진행 중이라 처리할 수 없습니다."),
    POSTING_ANALYSIS_ALREADY_COMPLETED("POSTING_ANALYSIS_ALREADY_COMPLETED", HttpStatus.CONFLICT, "이미 분석이 완료된 공고입니다."),
    POSTING_ANALYSIS_NOT_AVAILABLE("POSTING_ANALYSIS_NOT_AVAILABLE", HttpStatus.CONFLICT, "현재 상태에서는 분석을 요청할 수 없습니다."),
    POSTING_JD_LOCKED("POSTING_JD_LOCKED", HttpStatus.CONFLICT, "JD 분석이 완료된 공고는 수정할 수 없습니다."),
    POSTING_DOCUMENTS_LOCKED("POSTING_DOCUMENTS_LOCKED", HttpStatus.CONFLICT, "서류 분석이 완료된 공고의 지원 서류는 수정할 수 없습니다."),
    POSTING_INTERVIEW_IN_PROGRESS("POSTING_INTERVIEW_IN_PROGRESS", HttpStatus.CONFLICT, "면접 결과를 처리 중인 공고는 삭제할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    // ===================== INTERVIEW =====================
    INTERVIEW_SESSION_NOT_FOUND("INTERVIEW_SESSION_NOT_FOUND", HttpStatus.NOT_FOUND, "면접 세션을 찾을 수 없습니다."),
    INTERVIEW_ALREADY_COMPLETED("INTERVIEW_ALREADY_COMPLETED", HttpStatus.CONFLICT, "이미 완료된 면접입니다."),
    APPLICANT_ANALYSIS_NOT_COMPLETED("APPLICANT_ANALYSIS_NOT_COMPLETED", HttpStatus.CONFLICT, "지원자 분석이 완료되지 않았습니다."),
    INTERVIEW_NOT_FINISHED("INTERVIEW_NOT_FINISHED", HttpStatus.CONFLICT, "종료되지 않은 면접은 분석을 요청할 수 없습니다."),
    INTERVIEW_ANALYSIS_ALREADY_REQUESTED("INTERVIEW_ANALYSIS_ALREADY_REQUESTED", HttpStatus.CONFLICT, "이미 분석을 요청한 면접입니다."),
    INTERVIEW_NOT_SUBMITTABLE("INTERVIEW_NOT_SUBMITTABLE", HttpStatus.CONFLICT, "질문을 받지 못해 끝난 면접입니다. 새 면접을 시작해 주세요."),
    INVALID_INTERVIEW_TYPE("INVALID_INTERVIEW_TYPE", HttpStatus.BAD_REQUEST, "잘못된 인터뷰 타입입니다."),
    INTERVIEW_QUESTION_NOT_READY("INTERVIEW_QUESTION_NOT_READY", HttpStatus.CONFLICT, "답변할 수 있는 질문 상태가 아닙니다."),
    INTERVIEW_ANSWER_AUDIO_INVALID("INTERVIEW_ANSWER_AUDIO_INVALID", HttpStatus.BAD_REQUEST, "답변 녹음 파일이 비어 있거나 지원하지 않는 형식입니다."),
    INTERVIEW_ANSWER_AUDIO_TOO_LARGE("INTERVIEW_ANSWER_AUDIO_TOO_LARGE", HttpStatus.PAYLOAD_TOO_LARGE, "답변 녹음 파일이 허용된 크기를 초과했습니다."),
    INTERVIEW_ANSWER_TOO_LONG("INTERVIEW_ANSWER_TOO_LONG", HttpStatus.BAD_REQUEST, "답변 녹음이 허용된 최대 시간을 초과했습니다."),
    INTERVIEW_ANSWER_NOT_RECOGNIZED("INTERVIEW_ANSWER_NOT_RECOGNIZED", HttpStatus.UNPROCESSABLE_ENTITY, "음성이 인식되지 않았습니다. 다시 녹음해 주세요."),
    INTERVIEW_SESSION_CONFLICT("INTERVIEW_SESSION_CONFLICT", HttpStatus.CONFLICT, "면접 진행 상태가 동시에 변경되었습니다. 잠시 후 다시 시도해 주세요."),

    // ===================== MATCHING =====================
    MATCH_NOT_FOUND("MATCH_NOT_FOUND", HttpStatus.NOT_FOUND, "매칭 결과를 찾을 수 없습니다."),

    // ===================== ANALYSIS =====================
    DETAIL_ANALYSIS_REPORT_NOT_FOUND("DETAIL_ANALYSIS_REPORT_NOT_FOUND", HttpStatus.NOT_FOUND, "상세 분석 리포트를 찾을 수 없습니다."),

    // ===================== SPEECH =====================
    SPEECH_PROVIDER_RATE_LIMITED("SPEECH_PROVIDER_RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS, "음성 처리 요청 한도를 초과했습니다. 잠시 후 다시 시도해 주세요."),
    SPEECH_TRANSCRIPTION_FAILED("SPEECH_TRANSCRIPTION_FAILED", HttpStatus.BAD_GATEWAY, "음성 인식에 실패했습니다. 다시 시도해 주세요."),
    SPEECH_SYNTHESIS_FAILED("SPEECH_SYNTHESIS_FAILED", HttpStatus.BAD_GATEWAY, "음성 합성에 실패했습니다."),

    // ===================== SERVER =====================
    BAD_REQUEST("BAD_REQUEST", HttpStatus.BAD_REQUEST, "잘못된 요청입니다."),
    INTERNAL_SERVER_ERROR("INTERNAL_SERVER_ERROR", HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다."),
    FAIL_DELETE_FILE("FAIL_DELETE_FILE", HttpStatus.INTERNAL_SERVER_ERROR, "S3 파일 삭제 실패");
    public final String code;
    public final HttpStatus httpStatus;
    public final String defaultMessage;

    ErrorCode(String code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }
}
