package com.weiver.essay.domain;

import com.weiver.global.common.BaseTimeEntity;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.List;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "applicant_job_posting_essays")
public class ApplicantJobPostingEssay extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "essay_id")
    private Long essayId;

    @ToString.Exclude
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_posting_id", nullable = false, unique = true, updatable = false)
    private ApplicantJobPosting jobPosting;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "draft_items", columnDefinition = "jsonb")
    private List<ApplicationEssayItem> draftItems;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "final_items", columnDefinition = "jsonb")
    private List<ApplicationEssayItem> finalItems;

    public void saveDraft(List<ApplicationEssayItem> items) {
        this.draftItems = List.copyOf(items);
    }

    public void saveFinal(List<ApplicationEssayItem> items) {
        this.finalItems = List.copyOf(items);
        this.draftItems = null;
    }
}
