package com.weiver.applicant.domain;

import com.weiver.applicant.type.ResumeType;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.Check;

import java.util.Objects;

/**
 * 이력서 헤더. 학력·경력·자격증·수상 항목이 이 헤더에 속한다.
 *
 * <p>MASTER는 구직자당 1벌이고 공고가 없으며 master_flag가 TRUE다. APPLICATION은 공고당 1벌이고 master_flag가 NULL이다.
 * 유일성은 (applicant_id, master_flag) 유일 제약(NULL은 서로 다르게 취급)과 job_posting_id 유일 제약으로,
 * 유형별 모양은 CHECK 제약으로 DB가 보장한다. 생성은 정적 팩토리로만 한다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder(access = AccessLevel.PRIVATE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "resumes", uniqueConstraints = @UniqueConstraint(
        name = "uk_resumes_applicant_master", columnNames = {"applicant_id", "master_flag"}))
@Check(name = "ck_resumes_type_shape", constraints =
        "(resume_type = 'MASTER' AND job_posting_id IS NULL AND master_flag IS TRUE)"
                + " OR (resume_type = 'APPLICATION' AND job_posting_id IS NOT NULL AND master_flag IS NULL)")
public class Resume extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "resume_id")
    private Long resumeId;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    @Enumerated(EnumType.STRING)
    @Column(name = "resume_type", nullable = false)
    private ResumeType resumeType;

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_posting_id", unique = true)
    private ApplicantJobPosting jobPosting;

    @Column(name = "master_flag")
    private Boolean masterFlag;

    public static Resume master(Applicant applicant) {
        return Resume.builder()
                .applicant(Objects.requireNonNull(applicant))
                .resumeType(ResumeType.MASTER)
                .masterFlag(Boolean.TRUE)
                .build();
    }

    /** 공고 소유자와 구직자가 다르면 공고 존재를 드러내지 않도록 JOB_POSTING_NOT_FOUND로 거부한다. */
    public static Resume application(Applicant applicant, ApplicantJobPosting jobPosting) {
        Objects.requireNonNull(applicant);
        Objects.requireNonNull(jobPosting);
        if (!isSameApplicant(applicant, jobPosting.getApplicant())) {
            throw new BusinessException(ErrorCode.JOB_POSTING_NOT_FOUND);
        }
        return Resume.builder()
                .applicant(applicant)
                .resumeType(ResumeType.APPLICATION)
                .jobPosting(jobPosting)
                .build();
    }

    public boolean isMaster() {
        return resumeType == ResumeType.MASTER;
    }

    private static boolean isSameApplicant(Applicant applicant, Applicant postingOwner) {
        if (applicant == postingOwner) {
            return true;
        }
        return postingOwner != null
                && applicant.getApplicantId() != null
                && applicant.getApplicantId().equals(postingOwner.getApplicantId());
    }
}
