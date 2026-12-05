package com.weiver.applicant.domain;

import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.put.EducationUpdateDetailDTO;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.Status;
import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.YearMonth;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "educations")
public class Education extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "education_id")
    private Long educationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "degree", nullable = false)
    private Degree degree;

    @Column(name = "school_name", nullable = false)
    private String schoolName;

    @Column(name = "major", nullable = false)
    private String major;

    @Column(name = "gpa", columnDefinition = "DECIMAL(3,2)")
    private BigDecimal gpa;

    @Column(name = "gpa_scale", columnDefinition = "DECIMAL(2,1)")
    private BigDecimal gpaScale;

    @Column(name = "start_date", columnDefinition = "DATE", nullable = false)
    private YearMonth startDate;

    @Column(name = "end_date", columnDefinition = "DATE")
    private YearMonth endDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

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
    public static Education create(Resume resume, EducationItemRequestDTO dto) {
        Education education = Education.builder()
                .resume(resume)
                .applicant(resume.getApplicant())
                .build();
        education.update(dto);
        return education;
    }

    /** 이력서 항목 API용 한 칸 저장(항목 전체 값). */
    public void update(EducationItemRequestDTO dto) {
        this.degree = dto.degreeType();
        this.schoolName = dto.schoolName();
        this.major = dto.major();
        this.gpa = dto.gpa();
        this.gpaScale = dto.gpaScale();
        this.startDate = dto.startDate();
        this.endDate = dto.endDate();
        this.status = dto.status();
    }

    /** 다른 이력서로 모든 필드를 복사한 새 항목(PK 없음)을 만든다. */
    public Education copyTo(Resume target) {
        return Education.builder()
                .resume(target)
                .applicant(target.getApplicant())
                .degree(degree)
                .schoolName(schoolName)
                .major(major)
                .gpa(gpa)
                .gpaScale(gpaScale)
                .startDate(startDate)
                .endDate(endDate)
                .status(status)
                .build();
    }

    /**
     * 편의 메소드
     * */
    public void updateEducation(EducationUpdateDetailDTO updateDTO){
        this.degree = updateDTO.degreeType();
        this.schoolName = updateDTO.schoolName();
        this.major = updateDTO.major();
        this.gpa = BigDecimal.valueOf(updateDTO.gpa());
        this.startDate = updateDTO.startDate();
        this.endDate = updateDTO.endDate();
        this.status = updateDTO.status();
    }
}
