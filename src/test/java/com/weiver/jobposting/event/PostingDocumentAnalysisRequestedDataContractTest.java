package com.weiver.jobposting.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.weiver.global.event.dto.EventEnvelope;
import com.weiver.global.event.dto.EventType;
import com.weiver.global.event.util.EventRoutingKeys;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;
import com.weiver.jobposting.event.dto.PostingDocumentAnalysisRequestedData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ② 요청 data를 AI 협의안(Issue #211 유의사항)의 snake_case 필드로 직렬화하고,
 * 공통 봉투 1.0과 routing key로 AI 큐 바인딩에 실리는지 확인한다.
 */
class PostingDocumentAnalysisRequestedDataContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    @DisplayName("공고·두 버전과 제출본 서류를 협의안의 필드 이름과 형식으로 직렬화한다")
    void serializesAgreedFields() {
        PostingDocumentAnalysisRequestedData data = PostingDocumentAnalysisRequestedData.of(
                42L, "3b7e2a1c-0d4f-4a8e-9a51-6f2b8c1d9e10", 1, 2, snapshot(portfolio()));

        JsonNode json = objectMapper.valueToTree(data);

        assertThat(json.properties()).extracting(entry -> entry.getKey()).containsExactly(
                "applicant_id", "posting_public_id", "jd_version", "submission_version",
                "educations", "experiences", "certifications", "awards", "essay", "portfolio");
        assertThat(json.get("applicant_id").isIntegralNumber()).isTrue();
        assertThat(json.get("jd_version").asInt()).isEqualTo(1);
        assertThat(json.get("submission_version").asInt()).isEqualTo(2);
        assertThat(json.at("/educations/0").properties()).extracting(entry -> entry.getKey())
                .containsExactly("education_level", "school_name", "major", "graduation_status");
        JsonNode experience = json.at("/experiences/0");
        assertThat(experience.properties()).extracting(entry -> entry.getKey()).containsExactly(
                "experience_name", "position_title", "employment_type", "start_date", "end_date", "responsibilities");
        assertThat(experience.get("start_date").asText()).isEqualTo("2023-01-01");
        assertThat(experience.get("end_date").isNull()).isTrue();
        assertThat(json.get("certifications").get(0).asText()).isEqualTo("정보처리기사");
        assertThat(json.at("/awards/0").properties()).extracting(entry -> entry.getKey())
                .containsExactly("award_name", "issuer", "award_date");
        assertThat(json.at("/essay/0").properties()).extracting(entry -> entry.getKey())
                .containsExactly("question", "answer");
        assertThat(json.at("/portfolio/portfolio_public_id").asText()).isEqualTo("4ac088ca-3460-4db2-99b8-67302c22a104");
        JsonNode file = json.at("/portfolio/file");
        assertThat(file.properties()).extracting(entry -> entry.getKey())
                .containsExactly("bucket", "key", "file_name", "file_size", "version_id");
        assertThat(file.get("file_size").asLong()).isEqualTo(8_400_000L);
        assertThat(file.get("version_id").isNull()).isTrue();
    }

    @Test
    @DisplayName("빈 항목은 [], PDF가 없는 제출본은 portfolio를 JSON null로 남긴다")
    void keepsEmptyAndNullFields() {
        PostingDocumentSnapshot empty = new PostingDocumentSnapshot(List.of(), List.of(), List.of(), List.of(),
                List.of(new PostingDocumentSnapshot.EssayData("Q", "A")), null);

        JsonNode json = objectMapper.valueToTree(PostingDocumentAnalysisRequestedData.of(42L, "p", 1, 1, empty));

        assertThat(json.get("educations").isArray()).isTrue();
        assertThat(json.get("educations")).isEmpty();
        assertThat(json.has("portfolio")).isTrue();
        assertThat(json.get("portfolio").isNull()).isTrue();
    }

    @Test
    @DisplayName("POSTING_DOCUMENT_ANALYSIS_REQUESTED는 posting.document.analysis.requested로 공통 봉투에 실린다")
    void serializesRequestEnvelope() {
        var envelope = EventEnvelope.request(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED,
                PostingDocumentAnalysisRequestedData.of(42L, "p", 1, 1, snapshot(portfolio())), "event-1");

        JsonNode json = objectMapper.valueToTree(envelope);

        assertThat(EventRoutingKeys.from(EventType.POSTING_DOCUMENT_ANALYSIS_REQUESTED))
                .isEqualTo("posting.document.analysis.requested")
                .matches("[a-z.]+\\.requested");
        assertThat(json.get("event_id").asText()).isEqualTo("event-1");
        assertThat(json.get("event_type").asText()).isEqualTo("POSTING_DOCUMENT_ANALYSIS_REQUESTED");
        assertThat(json.get("version").asText()).isEqualTo("1.0");
        assertThat(json.get("correlation_id").isNull()).isTrue();
        assertThat(json.at("/data/submission_version").asInt()).isEqualTo(1);
    }

    private PostingDocumentSnapshot snapshot(PostingDocumentSnapshot.PortfolioData portfolio) {
        return new PostingDocumentSnapshot(
                List.of(new PostingDocumentSnapshot.EducationData("BACHELOR", "한양대학교", "컴퓨터학부", "GRADUATED")),
                List.of(new PostingDocumentSnapshot.ExperienceData("예시페이", "백엔드 개발자", "FULL_TIME",
                        LocalDate.of(2023, 1, 1), null, "Java와 Spring으로 결제 API 개발")),
                List.of("정보처리기사"),
                List.of(new PostingDocumentSnapshot.AwardData("해커톤 대상", "예시재단", LocalDate.of(2024, 5, 1))),
                List.of(new PostingDocumentSnapshot.EssayData("성능을 개선한 경험을 알려주세요.", "인덱스를 적용했습니다.")),
                portfolio);
    }

    private PostingDocumentSnapshot.PortfolioData portfolio() {
        return new PostingDocumentSnapshot.PortfolioData("4ac088ca-3460-4db2-99b8-67302c22a104",
                PostingDocumentSnapshot.PortfolioFileData.of("example-private", "portfolios/example.pdf",
                        "portfolio.pdf", 8_400_000L));
    }
}
