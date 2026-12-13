package com.weiver.jobposting.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.essay.domain.ApplicationEssayItem;
import com.weiver.global.security.util.TokenHashUtil;
import com.weiver.jobposting.domain.PostingDocumentSnapshot;
import com.weiver.portfolio.dto.response.ApplicationPortfolioFileDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * 공고별 이력서·최종 자기소개서·PDF 위치를 제출본으로 조립하고, 비교용 해시를 계산한다.
 *
 * <p>이력서 항목은 종류마다 PK 순으로 담고 자기소개서는 저장된 문항 순서를 그대로 쓴다. 그래서 같은 서류면
 * 조회 순서와 상관없이 같은 제출본과 같은 해시가 나온다.
 */
@Service
@RequiredArgsConstructor
public class PostingDocumentSnapshotService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    /** 해시 입력 직렬화 전용. 전역 ObjectMapper 설정에 영향받지 않게 따로 둔다. */
    private static final ObjectMapper HASH_MAPPER = JsonMapper.builder().build();

    private final EducationRepository educationRepository;
    private final WorkExperienceRepository workExperienceRepository;
    private final CertificateRepository certificateRepository;
    private final AwardRepository awardRepository;
    private final ObjectMapper objectMapper;

    public PostingDocumentSnapshot assemble(Resume resume, List<ApplicationEssayItem> finalEssay,
                                            ApplicationPortfolioFileDTO portfolio) {
        return new PostingDocumentSnapshot(
                sortedById(educationRepository.findAllByResumeOrderByEducationIdAsc(resume),
                        Education::getEducationId).stream().map(this::toEducation).toList(),
                sortedById(workExperienceRepository.findAllByResumeOrderByStartDateDesc(resume),
                        WorkExperience::getExperienceId).stream().map(this::toExperience).toList(),
                sortedById(certificateRepository.findAllByResumeOrderByCertificateIdAsc(resume),
                        Certificate::getCertificateId).stream().map(Certificate::getCertificateName).toList(),
                sortedById(awardRepository.findAllByResumeOrderByAwardIdAsc(resume),
                        Award::getAwardId).stream().map(this::toAward).toList(),
                finalEssay.stream()
                        .map(item -> new PostingDocumentSnapshot.EssayData(item.question(), item.answer()))
                        .toList(),
                portfolio == null ? null : toPortfolio(portfolio)
        );
    }

    /** jsonb에 저장할 형태. 날짜는 전역 ObjectMapper 설정대로 ISO 문자열이 된다. */
    public Map<String, Object> toDocument(PostingDocumentSnapshot snapshot) {
        return objectMapper.convertValue(snapshot, MAP_TYPE);
    }

    public PostingDocumentSnapshot fromDocument(Map<String, Object> document) {
        return objectMapper.convertValue(document, PostingDocumentSnapshot.class);
    }

    /**
     * 저장 형태의 SHA-256(소문자 hex). 모든 깊이의 맵 키를 사전순으로 정렬해 직렬화한다.
     * 제출본에는 버전·요청 ID·시각·서명 URL이 없으므로 서류 내용과 PDF 객체만 해시에 들어간다.
     */
    public String contentHash(Map<String, Object> document) {
        try {
            return TokenHashUtil.sha256(HASH_MAPPER.writeValueAsString(sortKeys(document)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("posting document snapshot is not serializable", e);
        }
    }

    private static Object sortKeys(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((key, nested) -> sorted.put(String.valueOf(key), sortKeys(nested)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(PostingDocumentSnapshotService::sortKeys).toList();
        }
        return value;
    }

    private static <T> List<T> sortedById(List<T> items, Function<T, Long> id) {
        return items.stream()
                .sorted(Comparator.comparing(id, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private PostingDocumentSnapshot.EducationData toEducation(Education education) {
        return new PostingDocumentSnapshot.EducationData(
                education.getDegree() != null ? education.getDegree().name() : null,
                education.getSchoolName(),
                education.getMajor(),
                education.getStatus() != null ? education.getStatus().name() : null);
    }

    private PostingDocumentSnapshot.ExperienceData toExperience(WorkExperience experience) {
        return new PostingDocumentSnapshot.ExperienceData(
                experience.getCompanyName(),
                experience.getPosition(),
                experience.getEmploymentType() != null ? experience.getEmploymentType().name() : null,
                experience.getStartDate(),
                experience.getEndDate(),
                experience.getDuties());
    }

    private PostingDocumentSnapshot.AwardData toAward(Award award) {
        return new PostingDocumentSnapshot.AwardData(award.getAwardName(), award.getIssuer(), award.getAwardDate());
    }

    private PostingDocumentSnapshot.PortfolioData toPortfolio(ApplicationPortfolioFileDTO file) {
        return new PostingDocumentSnapshot.PortfolioData(
                file.portfolioPublicId(),
                PostingDocumentSnapshot.PortfolioFileData.of(
                        file.location().bucket(), file.location().key(), file.fileName(), file.fileSize()));
    }
}
