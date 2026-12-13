package com.weiver.jobposting.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.essay.domain.ApplicationEssayItem;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;
import com.weiver.portfolio.dto.response.ApplicationPortfolioFileDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PostingDocumentSnapshotServiceTest {

    private final EducationRepository educations = mock(EducationRepository.class);
    private final WorkExperienceRepository experiences = mock(WorkExperienceRepository.class);
    private final CertificateRepository certificates = mock(CertificateRepository.class);
    private final AwardRepository awards = mock(AwardRepository.class);
    private final PostingDocumentSnapshotService service = new PostingDocumentSnapshotService(
            educations, experiences, certificates, awards,
            new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));

    @Test
    @DisplayName("이력서 항목은 조회 순서와 상관없이 PK 순으로 담아 같은 해시를 만든다")
    void ordersResumeItemsById() {
        Resume resume = mock(Resume.class);
        when(educations.findAllByResumeOrderByEducationIdAsc(any())).thenReturn(List.of());
        when(experiences.findAllByResumeOrderByStartDateDesc(any())).thenReturn(List.of());
        when(awards.findAllByResumeOrderByAwardIdAsc(any())).thenReturn(List.of());
        Certificate first = Certificate.builder().certificateId(1L).certificateName("정보처리기사").build();
        Certificate second = Certificate.builder().certificateId(2L).certificateName("SQLD").build();

        when(certificates.findAllByResumeOrderByCertificateIdAsc(any())).thenReturn(List.of(second, first));
        PostingDocumentSnapshot reversed = service.assemble(resume, essay("답변"), pdf("portfolios/a.pdf"));
        when(certificates.findAllByResumeOrderByCertificateIdAsc(any())).thenReturn(List.of(first, second));
        PostingDocumentSnapshot ordered = service.assemble(resume, essay("답변"), pdf("portfolios/a.pdf"));

        assertThat(reversed.certifications()).containsExactly("정보처리기사", "SQLD");
        assertThat(hash(reversed)).isEqualTo(hash(ordered));
    }

    @Test
    @DisplayName("해시는 맵 키 순서에 영향받지 않고 서류나 PDF 객체가 바뀌면 달라진다")
    void hashesContentOnly() {
        Map<String, Object> document = service.toDocument(snapshot("답변", "portfolios/a.pdf"));
        Map<String, Object> reordered = new LinkedHashMap<>();
        List<String> keys = List.copyOf(document.keySet());
        for (int i = keys.size() - 1; i >= 0; i--) {
            reordered.put(keys.get(i), document.get(keys.get(i)));
        }

        assertThat(service.contentHash(reordered)).isEqualTo(service.contentHash(document)).matches("[0-9a-f]{64}");
        assertThat(service.contentHash(service.toDocument(snapshot("고친 답변", "portfolios/a.pdf"))))
                .isNotEqualTo(service.contentHash(document));
        assertThat(service.contentHash(service.toDocument(snapshot("답변", "portfolios/b.pdf"))))
                .isNotEqualTo(service.contentHash(document));
    }

    @Test
    @DisplayName("저장 형태에서 제출본을 그대로 되살린다")
    void roundTripsDocument() {
        PostingDocumentSnapshot snapshot = snapshot("답변", "portfolios/a.pdf");

        assertThat(service.fromDocument(service.toDocument(snapshot))).isEqualTo(snapshot);
        assertThat(snapshot.portfolioObjectKey()).isEqualTo("portfolios/a.pdf");
    }

    private String hash(PostingDocumentSnapshot snapshot) {
        return service.contentHash(service.toDocument(snapshot));
    }

    private PostingDocumentSnapshot snapshot(String answer, String key) {
        return new PostingDocumentSnapshot(List.of(), List.of(), List.of("정보처리기사"), List.of(),
                List.of(new PostingDocumentSnapshot.EssayData("지원 동기", answer)),
                new PostingDocumentSnapshot.PortfolioData("portfolio-1",
                        PostingDocumentSnapshot.PortfolioFileData.of("bucket", key, "a.pdf", 10L)));
    }

    private List<ApplicationEssayItem> essay(String answer) {
        return List.of(new ApplicationEssayItem("지원 동기", answer));
    }

    private ApplicationPortfolioFileDTO pdf(String key) {
        return new ApplicationPortfolioFileDTO("portfolio-1", new S3ObjectLocation("bucket", key), "a.pdf",
                "application/pdf", 10L);
    }
}
