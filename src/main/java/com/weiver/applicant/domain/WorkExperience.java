package com.weiver.applicant.domain;


import com.weiver.applicant.dto.request.put.WorkExperienceUpdateDetailDTO;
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
    }

}
