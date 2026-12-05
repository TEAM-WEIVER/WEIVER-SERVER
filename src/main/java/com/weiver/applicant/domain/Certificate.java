package com.weiver.applicant.domain;


import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.put.CertificateUpdateDetailDTO;
import com.weiver.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;
import org.springframework.util.StringUtils;

import java.time.LocalDate;

@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Entity
@Table(name = "certificates")
public class Certificate extends BaseTimeEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "certificate_id")
    private Long certificateId;

    @Column(name = "certificate_name", nullable = false)
    private String certificateName; // 자격증명

    // 운영 컬럼은 배포 전 수동 DDL(DROP NOT NULL)로 NULL을 허용한다.
    @Column(name = "issuer")
    private String issuer;  // 발행처

    @Column(name = "score_or_grade", length = 50)
    private String scoreOrGrade;    // 점수 또는 등급

    @Column(name = "acquisition_date", columnDefinition = "DATE", nullable = false)
    private LocalDate acquisitionDate; // 취득 날짜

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
    public static Certificate create(Resume resume, CertificateItemRequestDTO dto) {
        Certificate certificate = Certificate.builder()
                .resume(resume)
                .applicant(resume.getApplicant())
                .build();
        certificate.update(dto);
        return certificate;
    }

    /** 이력서 항목 API용 한 칸 저장(항목 전체 값). 비어 있는 선택값은 빈 문자열이 아니라 NULL로 둔다. */
    public void update(CertificateItemRequestDTO dto) {
        this.certificateName = dto.certificateName();
        this.acquisitionDate = dto.acquisitionDate();
        this.issuer = blankToNull(dto.issuer());
        this.scoreOrGrade = blankToNull(dto.scoreOrGrade());
    }

    /** 다른 이력서로 모든 필드를 복사한 새 항목(PK 없음)을 만든다. */
    public Certificate copyTo(Resume target) {
        return Certificate.builder()
                .resume(target)
                .applicant(target.getApplicant())
                .certificateName(certificateName)
                .issuer(issuer)
                .scoreOrGrade(scoreOrGrade)
                .acquisitionDate(acquisitionDate)
                .build();
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    /**
     * 편의 메소드
     * */
    public void updateCertificate(CertificateUpdateDetailDTO updateDTO){
        this.certificateName = updateDTO.certificateName();
        this.issuer = updateDTO.issuer();
        this.acquisitionDate = updateDTO.acquisitionDate();
    }
}
