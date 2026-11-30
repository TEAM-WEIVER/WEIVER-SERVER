package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.repository.ApplicantWithdrawalRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.domain.S3WithdrawalDeletion;
import com.weiver.global.s3.dto.S3ObjectLocation;
import com.weiver.global.s3.repository.S3WithdrawalDeletionRepository;
import com.weiver.global.speech.config.SpeechProperties;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.interview.dto.response.InterviewTurnDTO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Uri;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class ApplicantWithdrawalDataService {

    private static final String PORTFOLIO_PREFIX = "portfolios/";
    private static final Pattern UPLOADED_FILENAME = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[a-zA-Z0-9]+"
    );

    private final ApplicantWithdrawalRepository withdrawalRepository;
    private final S3WithdrawalDeletionRepository deletions;
    private final S3Client s3Client;
    private final String publicBucket;
    private final String privateBucket;
    private final String questionAudioDir;

    public ApplicantWithdrawalDataService(
            ApplicantWithdrawalRepository withdrawalRepository,
            S3WithdrawalDeletionRepository deletions,
            S3Client s3Client,
            SpeechProperties speechProperties,
            @Value("${spring.cloud.aws.s3.bucket.public}") String publicBucket,
            @Value("${spring.cloud.aws.s3.bucket.private}") String privateBucket
    ) {
        this.withdrawalRepository = withdrawalRepository;
        this.deletions = deletions;
        this.s3Client = s3Client;
        this.publicBucket = publicBucket;
        this.privateBucket = privateBucket;
        this.questionAudioDir = speechProperties.tts().s3Dir();
    }

    /**
     * 지원자 행을 잠그고 카카오 연결 행을 삭제한 탈퇴 트랜잭션에서 호출한다.
     * 계정 데이터 파기와 함께 S3 객체 위치를 커밋해 별도 작업에서 파기한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void purge(Applicant applicant) {
        Set<S3ObjectLocation> objects = new LinkedHashSet<>();
        addUploadedObject(objects, applicant.getPhotoUrl(), publicBucket, "profiles/");
        for (String portfolioUrl : withdrawalRepository.findPortfolioFileUrls(applicant)) {
            addUploadedObject(objects, portfolioUrl, privateBucket, PORTFOLIO_PREFIX);
        }
        for (ApplicantAnalysisSubmission submission : withdrawalRepository.findAnalysisSubmissions(applicant)) {
            addSubmittedPortfolio(objects, submission.getSnapshot());
        }
        for (InterviewSession session : withdrawalRepository.findInterviewSessions(applicant)) {
            addInterviewObjects(objects, session);
        }

        withdrawalRepository.deleteApplicantAndRelatedData(applicant);
        deletions.saveAll(objects.stream()
                .map(object -> S3WithdrawalDeletion.builder().bucket(object.bucket()).objectKey(object.key()).build())
                .toList());
    }

    private void addUploadedObject(Set<S3ObjectLocation> objects, String url, String bucket, String prefix) {
        if (!StringUtils.hasText(url)) {
            return;
        }

        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || !host.endsWith(".amazonaws.com") || uri.getUserInfo() != null) {
                throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
            }
            S3Uri s3Uri = s3Client.utilities().parseUri(uri);
            if (s3Uri.bucket().filter(bucket::equals).isEmpty()) {
                throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
            }
            objects.add(uploadedObject(bucket, prefix, s3Uri.key().orElse("")));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
    }

    private void addSubmittedPortfolio(Set<S3ObjectLocation> objects, Map<String, Object> snapshot) {
        if (!(snapshot.get("portfolio") instanceof Map<?, ?> portfolio)
                || portfolio.get("file") == null) {
            return;
        }
        // 제출 시점의 경로는 파일 교체 뒤에도 남아 있어 이전 버전을 찾는 데 사용한다.
        if (!(portfolio.get("file") instanceof Map<?, ?> file)
                || !privateBucket.equals(file.get("bucket"))
                || !(file.get("key") instanceof String key)) {
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
        objects.add(uploadedObject(privateBucket, PORTFOLIO_PREFIX, key));
    }

    private S3ObjectLocation uploadedObject(String bucket, String prefix, String key) {
        if (!key.startsWith(prefix) || !UPLOADED_FILENAME.matcher(key.substring(prefix.length())).matches()) {
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
        return new S3ObjectLocation(bucket, key);
    }

    private void addInterviewObjects(Set<S3ObjectLocation> objects, InterviewSession session) {
        if (StringUtils.hasText(session.getVideoUrl())) {
            // 현재 코드에 영상 업로드 규칙이 없어 저장 위치의 소유권을 검증할 수 없다.
            throw new BusinessException(ErrorCode.FAIL_DELETE_FILE);
        }
        String prefix = questionAudioDir + "/" + session.getInterviewSessionId() + "/";
        session.getTranscript().stream()
                .filter(Objects::nonNull)
                .map(InterviewTurnDTO::sequence)
                .filter(Objects::nonNull)
                .map(sequence -> new S3ObjectLocation(privateBucket, prefix + sequence + ".wav"))
                .forEach(objects::add);
    }
}
