package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.repository.ApplicantDataDeletionRepository;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.service.S3Service;
import com.weiver.global.speech.config.SpeechProperties;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import com.weiver.interview.service.InterviewQuestionVoiceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 탈퇴한 지원자의 DB 데이터와 S3 파일을 지운다(#216). 탈퇴 경로가 늘어도 삭제는 이 서비스 하나로 한다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApplicantDataDeletionService {

    private final ApplicantDataDeletionRepository deletionRepository;
    private final S3Service s3Service;
    private final SpeechProperties speechProperties;

    /**
     * 지원자를 참조하는 모든 행과 지원자 행을 호출자의 트랜잭션에서 지우고, S3 파일은 커밋된 뒤에 지운다.
     * 롤백되면 S3를 부르지 않는다. 호출자는 지원자 행을 잠근 상태여야 한다.
     *
     * <p>S3 삭제에 실패하면 로그만 남는다. 행을 이미 지웠으므로 그 로그가 파일을 찾을 유일한 단서다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteAll(Applicant applicant) {
        deletionRepository.lockPostings(applicant);
        Set<S3ObjectLocation> files = collectFiles(applicant);
        Map<String, Integer> deletedRows = deletionRepository.deleteAll(applicant);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.info("탈퇴 데이터 삭제 완료. rows={}, files={}", deletedRows, files.size());
                files.forEach(s3Service::deleteFileQuietly);
            }
        });
    }

    /** 같은 파일을 여러 행이 가리킬 수 있어 버킷과 키로 중복을 없앤다. */
    private Set<S3ObjectLocation> collectFiles(Applicant applicant) {
        Set<S3ObjectLocation> files = new LinkedHashSet<>();
        addUrl(files, "applicants.photo_url", applicant.getPhotoUrl());
        deletionRepository.findPortfolioUrls(applicant)
                .forEach(url -> addUrl(files, "portfolios.file_key", url));
        deletionRepository.findApplicationPortfolioUrls(applicant)
                .forEach(url -> addUrl(files, "application_portfolios.file_key", url));
        deletionRepository.findSubmittedPortfolioKeys(applicant).stream()
                .filter(StringUtils::hasText)
                .forEach(key -> files.add(s3Service.privateObjectLocation(key)));
        deletionRepository.findAnalysisSubmissions(applicant)
                .forEach(submission -> addSnapshotPortfolio(files, submission));
        deletionRepository.findInterviewSessions(applicant)
                .forEach(session -> addQuestionVoices(files, session));
        return files;
    }

    private void addUrl(Set<S3ObjectLocation> files, String source, String url) {
        if (!StringUtils.hasText(url)) {
            return;
        }
        s3Service.resolveObjectLocation(url).ifPresentOrElse(files::add,
                () -> log.warn("탈퇴 지원자의 파일 주소를 해석하지 못함, 수동 정리 필요. source={}, value={}", source, url));
    }

    /** 공통 포트폴리오를 교체하면 이전 PDF의 위치는 제출 스냅샷에만 남는다. */
    private void addSnapshotPortfolio(Set<S3ObjectLocation> files, ApplicantAnalysisSubmission submission) {
        if (!(submission.getSnapshot().get("portfolio") instanceof Map<?, ?> portfolio)
                || !(portfolio.get("file") instanceof Map<?, ?> file)) {
            return;
        }
        if (file.get("bucket") instanceof String bucket && file.get("key") instanceof String key) {
            files.add(new S3ObjectLocation(bucket, key));
        } else {
            log.warn("탈퇴 지원자의 파일 주소를 해석하지 못함, 수동 정리 필요. "
                    + "source=applicant_analysis_submissions.snapshot, bucket={}, key={}", file.get("bucket"), file.get("key"));
        }
    }

    /** 음성을 만들지 못한 질문의 키도 들어간다. 없는 객체를 지우는 S3 요청은 성공한다. */
    private void addQuestionVoices(Set<S3ObjectLocation> files, InterviewSession session) {
        session.getTranscript().stream()
                .filter(Objects::nonNull)
                .map(InterviewTurnDTO::sequence)
                .map(sequence -> InterviewQuestionVoiceService.objectKey(
                        speechProperties.tts().s3Dir(), session.getInterviewSessionId(), sequence))
                .map(s3Service::privateObjectLocation)
                .forEach(files::add);
    }
}
