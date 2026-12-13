package com.weiver.jobposting.domain;

import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;

/**
 * 공고별 지원 서류 제출본 1건. '포트폴리오 저장 및 완료'로 확정한 서류를 버전마다 보존한다.
 *
 * <p>버전은 공고마다 1부터 증가하며 JD 버전과 별개다. 이후 서류를 고쳐도 이 행은 바뀌지 않는다.
 * 공고만 수정하면 같은 제출본을 새 JD와 함께 다시 분석한다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(
        name = "posting_document_submissions",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_posting_document_submissions_posting_version",
                columnNames = {"job_posting_id", "submission_version"}
        ),
        indexes = @Index(
                name = "idx_posting_document_submissions_posting_file",
                columnList = "job_posting_id, portfolio_file_key"
        )
)
public class PostingDocumentSubmission extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "submission_id")
    private Long submissionId;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_posting_id", nullable = false, updatable = false)
    private ApplicantJobPosting jobPosting;

    @Column(name = "submission_version", nullable = false, updatable = false)
    private int submissionVersion;

    /** 제출 서류 전체({@link PostingDocumentSnapshot}의 저장 형태). 분석 요청 data의 서류 필드와 같다. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "snapshot", nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> snapshot;

    /** 스냅샷의 SHA-256(소문자 hex). 직전 제출본과 서류가 같은지 비교한다. */
    @Column(name = "content_hash", nullable = false, updatable = false, length = 64)
    private String contentHash;

    /**
     * 제출본이 참조하는 PDF의 S3 객체 키(디코딩된 키). 포트폴리오 교체·삭제가 이 객체를 지우지 않도록 조회한다.
     * PDF 없는 제출본을 허용할 때를 대비해 null을 허용한다.
     */
    @Column(name = "portfolio_file_key", updatable = false, columnDefinition = "TEXT")
    private String portfolioFileKey;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private OffsetDateTime submittedAt;

    public static PostingDocumentSubmission submit(
            ApplicantJobPosting jobPosting,
            int submissionVersion,
            Map<String, Object> snapshot,
            String contentHash,
            String portfolioFileKey,
            OffsetDateTime submittedAt
    ) {
        if (submissionVersion < 1) {
            throw new IllegalArgumentException("submissionVersion must be positive");
        }
        return PostingDocumentSubmission.builder()
                .jobPosting(Objects.requireNonNull(jobPosting, "jobPosting must not be null"))
                .submissionVersion(submissionVersion)
                .snapshot(Objects.requireNonNull(snapshot, "snapshot must not be null"))
                .contentHash(Objects.requireNonNull(contentHash, "contentHash must not be null"))
                .portfolioFileKey(portfolioFileKey)
                .submittedAt(Objects.requireNonNull(submittedAt, "submittedAt must not be null"))
                .build();
    }

    public boolean hasSameContent(String contentHash) {
        return this.contentHash.equals(contentHash);
    }

    public int nextVersion() {
        return submissionVersion + 1;
    }
}
