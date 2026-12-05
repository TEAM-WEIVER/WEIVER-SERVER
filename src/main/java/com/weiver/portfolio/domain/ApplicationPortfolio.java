package com.weiver.portfolio.domain;

import com.weiver.global.common.BaseTimeEntity;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "application_portfolios")
public class ApplicationPortfolio extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "portfolio_id")
    private Long portfolioId;

    @Builder.Default
    @Column(name = "public_id", nullable = false, unique = true, updatable = false, length = 36)
    private String publicId = UUID.randomUUID().toString();

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_posting_id", nullable = false, unique = true, updatable = false)
    @ToString.Exclude
    private ApplicantJobPosting jobPosting;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "file_name", nullable = false, columnDefinition = "TEXT")
    private String fileName;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    @Column(name = "file_key", nullable = false, columnDefinition = "TEXT")
    private String fileKey;

    public void rename(String title) {
        this.title = title;
    }

    public void replaceFile(String fileName, long fileSize, String fileKey) {
        this.fileName = fileName;
        this.fileSize = fileSize;
        this.fileKey = fileKey;
    }
}
