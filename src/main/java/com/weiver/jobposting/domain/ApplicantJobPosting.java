package com.weiver.jobposting.domain;

import com.weiver.applicant.domain.Applicant;
import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "applicant_job_postings", indexes = @Index(
        name = "idx_applicant_job_postings_owner_id", columnList = "applicant_id, job_posting_id"))
public class ApplicantJobPosting extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "job_posting_id")
    private Long jobPostingId;

    @Builder.Default
    @Column(name = "public_id", nullable = false, unique = true, updatable = false, length = 36)
    private String publicId = UUID.randomUUID().toString();

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "position_name", nullable = false)
    private String positionName;

    @Column(name = "description", nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(name = "url", columnDefinition = "TEXT")
    private String url;

    /** 구직자 본인이 이 공고에 남기는 메모(#246). 공고당 하나이며 비어 있으면 NULL이다. */
    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    /** 노트를 통째로 바꾼다. 비어 있거나 공백뿐이면 NULL로 저장한다. */
    public void updateNote(String note) {
        this.note = (note == null || note.isBlank()) ? null : note;
    }
}
