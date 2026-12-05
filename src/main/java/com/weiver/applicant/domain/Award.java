package com.weiver.applicant.domain;

import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.put.AwardUpdateDetailDTO;
import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "awards")
public class Award extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "award_id")
    private Long awardId;

    @Column(name = "award_name", nullable = false)
    private String awardName; // 대회, 상훈명

    @Column(name = "issuer")
    private String issuer; // 발행 기관

    @Column(name = "award_date", columnDefinition = "DATE", nullable = false)
    private LocalDate awardDate; // 수상 날짜

    @Column(name = "description", columnDefinition = "TEXT")
    private String description; // 수상 설명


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
    public static Award create(Resume resume, AwardItemRequestDTO dto) {
        Award award = Award.builder()
                .resume(resume)
                .applicant(resume.getApplicant())
                .build();
        award.update(dto);
        return award;
    }

    /** 이력서 항목 API용 한 칸 저장(항목 전체 값). */
    public void update(AwardItemRequestDTO dto) {
        this.awardName = dto.awardName();
        this.issuer = dto.issuer();
        this.awardDate = dto.awardDate();
        this.description = dto.description();
    }

    /** 다른 이력서로 모든 필드를 복사한 새 항목(PK 없음)을 만든다. */
    public Award copyTo(Resume target) {
        return Award.builder()
                .resume(target)
                .applicant(target.getApplicant())
                .awardName(awardName)
                .issuer(issuer)
                .awardDate(awardDate)
                .description(description)
                .build();
    }

    /**
     * 편의 메소드
     * */
    public void updateAward(AwardUpdateDetailDTO updateDTO){
        this.awardDate = updateDTO.awardDate();
        this.awardName = updateDTO.awardName();
        this.issuer = updateDTO.issuer();
    }
}
