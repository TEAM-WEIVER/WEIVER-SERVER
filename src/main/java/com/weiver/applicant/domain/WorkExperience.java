package com.weiver.applicant.domain;


import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateDetailDTO;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
// 지원자 목록의 최근 직무 서브쿼리(applicant_id 조건 + MAX(experience_id))용 인덱스.
// 운영은 배포 전에 docs/sql/applicant-189-index.sql로 같은 이름의 인덱스를 CONCURRENTLY 생성한다.
@Table(
        name = "work_experiences",
        indexes = @Index(
                name = "idx_work_experiences_applicant_experience",
                columnList = "applicant_id, experience_id"
        )
)
public class WorkExperience extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "experience_id")
    private Long experienceId;

    @Column(name = "company_name", nullable = false)
    private String companyName; // 회사명

    @Column(name = "start_date", columnDefinition = "DATE", nullable = false)
    private LocalDate startDate;    // 입사일

    @Column(name = "end_date", columnDefinition = "DATE")
    private LocalDate endDate;  // 퇴사일

    @Enumerated(EnumType.STRING)
    @Column(name = "employment_type", nullable = false)
    private EmploymentType employmentType;  // 경력 형태

    @Enumerated(EnumType.STRING)
    @Column(name = "employment_status")
    private EmploymentStatus employmentStatus;  // 재직 상태

    @Column(name = "position", nullable = false)
    private String position;    // 직급

    @Column(name = "duties", columnDefinition = "TEXT")
    private String duties;  // 담당 업무

    @Column(name = "is_recognized", nullable = false)
    private boolean isRecognized;   // 경력 여부

    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applicant_id", nullable = false)
    private Applicant applicant;

    // 운영 NOT NULL은 이관 뒤 수동 DDL로 건다(이관 전 행은 NULL).
    @ToString.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resume_id")
    private Resume resume;

    /** 이력서 항목 API용 생성. applicant는 이력서의 구직자로 맞춘다. */
    public static WorkExperience create(Resume resume, WorkExperienceItemRequestDTO dto) {
        WorkExperience experience = WorkExperience.builder()
                .resume(resume)
                .applicant(resume.getApplicant())
                .build();
        experience.update(dto);
        return experience;
    }

    /** 이력서 항목 API용 한 칸 저장(항목 전체 값). 인정 여부를 생략하면 true다. */
    public void update(WorkExperienceItemRequestDTO dto) {
        this.companyName = dto.companyName();
        this.position = dto.position();
        this.employmentType = dto.employmentType();
        this.employmentStatus = dto.employmentStatus();
        // 이력서 API는 년월로 받는다(#276). 컬럼은 DATE 그대로 두고 그달 1일로 저장한다.
        this.startDate = dto.startDate().atDay(1);
        this.endDate = dto.endDate() != null ? dto.endDate().atDay(1) : null;
        this.duties = dto.duties();
        this.isRecognized = dto.recognizedOrDefault();
    }

    /** 다른 이력서로 모든 필드를 복사한 새 항목(PK 없음)을 만든다. */
    public WorkExperience copyTo(Resume target) {
        return WorkExperience.builder()
                .resume(target)
                .applicant(target.getApplicant())
                .companyName(companyName)
                .startDate(startDate)
                .endDate(endDate)
                .employmentType(employmentType)
                .employmentStatus(employmentStatus)
                .position(position)
                .duties(duties)
                .isRecognized(isRecognized)
                .build();
    }

    /**
     * 편의 메소드
     * */
    public void updateWorkExperience(WorkExperienceUpdateDetailDTO updateDTO){
        this.companyName = updateDTO.companyName();
        this.startDate = updateDTO.startDate();
        this.endDate = updateDTO.endDate();
        this.employmentType = updateDTO.employmentType();
        this.position = updateDTO.position();
        this.duties = updateDTO.duties();
        this.isRecognized = updateDTO.isRecognized();
        // 기존 경로는 재직 상태를 받지 않으므로 퇴사일로 파생한다.
        this.employmentStatus = EmploymentStatus.fromEndDate(updateDTO.endDate());
    }

}
