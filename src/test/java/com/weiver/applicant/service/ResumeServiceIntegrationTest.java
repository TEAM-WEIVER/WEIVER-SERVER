package com.weiver.applicant.service;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.event.dto.ApplicantAnalysisRequestedData;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.dto.request.ResumeCreateRequestDTO;
import com.weiver.applicant.dto.request.ResumeProgressRequestDTO;
import com.weiver.applicant.dto.request.item.AwardItemRequestDTO;
import com.weiver.applicant.dto.request.item.CertificateItemRequestDTO;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.dto.request.post.WorkExperienceDetailDTO;
import com.weiver.applicant.dto.request.post.WorkExperienceRequestDTO;
import com.weiver.applicant.dto.request.put.AwardUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.AwardUpdateRequestDTO;
import com.weiver.applicant.dto.request.put.CertificateUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.CertificateUpdateRequestDTO;
import com.weiver.applicant.dto.request.put.EducationUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.EducationUpdateRequestDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateRequestDTO;
import com.weiver.applicant.dto.response.ResumeResponseDTO;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.applicant.repository.CertificateRepository;
import com.weiver.applicant.repository.EducationRepository;
import com.weiver.applicant.repository.ResumeRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.ResumeSource;
import com.weiver.applicant.type.Status;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.global.s3.service.S3Service;
import com.weiver.jobposting.dto.request.ApplicantJobPostingRequestDTO;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import com.weiver.jobposting.service.PostingAnalysisAttemptService;
import com.weiver.jobposting.service.PostingEditLockService;
import com.weiver.jobposting.service.ApplicantJobPostingService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 실제 PostgreSQL과 실제 #230 공고 서비스(ApplicantJobPostingService)로 이력서 서비스를 확인한다(V2·V3·V4·V5).
 * 테스트 트랜잭션을 끄고, 서비스 메서드마다 자기 트랜잭션으로 커밋한다.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        ResumeServiceIntegrationTest.TestConfig.class,
        ResumeService.class,
        ResumeItemService.class,
        ApplicantProvider.class,
        ApplicantJobPostingService.class,
        PostingEditLockService.class,
        PostingAnalysisAttemptService.class,
        EducationService.class,
        WorkExperienceService.class,
        AwardService.class,
        CertificateService.class,
        ApplicantAnalysisSnapshotService.class
})
class ResumeServiceIntegrationTest {

    private static final int THREADS = 8;

    @TestConfiguration
    @EnableJpaAuditing
    static class TestConfig {
        @Bean
        JPAQueryFactory jpaQueryFactory(EntityManager em) {
            return new JPAQueryFactory(em);
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @MockitoBean private S3Service s3Service;

    @Autowired private ResumeService resumeService;
    @Autowired private ResumeItemService resumeItemService;
    @Autowired private ApplicantJobPostingService applicantJobPostingService;
    @Autowired private EducationService educationService;
    @Autowired private WorkExperienceService workExperienceService;
    @Autowired private AwardService awardService;
    @Autowired private CertificateService certificateService;
    @Autowired private ApplicantAnalysisSnapshotService snapshotService;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private EducationRepository educationRepository;
    @Autowired private WorkExperienceRepository workExperienceRepository;
    @Autowired private CertificateRepository certificateRepository;
    @Autowired private AwardRepository awardRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    @AfterEach
    void tearDown() {
        educationRepository.deleteAllInBatch();
        workExperienceRepository.deleteAllInBatch();
        certificateRepository.deleteAllInBatch();
        awardRepository.deleteAllInBatch();
        resumeRepository.deleteAllInBatch();
        postingRepository.deleteAllInBatch();
        applicantRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("V2: 같은 구직자의 마스터 지연 생성이 동시에 일어나도 모두 성공하고 MASTER는 1행이다")
    void concurrentMasterLazyCreation_SingleMaster() throws Exception {
        // given
        String applicantId = applicant("concurrent-master@weiver.com");

        // when
        List<Object> results = runConcurrently(() ->
                resumeItemService.addEducation(ResumeScope.master(applicantId), education("학교", null, null)));

        // then
        assertThat(results).allMatch(result -> !(result instanceof Throwable));
        assertThat(count("SELECT COUNT(*) FROM resumes WHERE resume_type = 'MASTER'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(DISTINCT resume_id) FROM educations")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM educations")).isEqualTo(THREADS);
    }

    @Test
    @DisplayName("V2: 같은 공고의 이력서 생성이 동시에 일어나면 1건만 성공하고 나머지는 RESUME_ALREADY_EXISTS다")
    void concurrentApplicationCreation_OneWins() throws Exception {
        // given
        String applicantId = applicant("concurrent-app@weiver.com");
        String postingId = posting(applicantId, "회사 A");

        // when
        List<Object> results = runConcurrently(() -> resumeService.createApplicationResume(
                applicantId, postingId, new ResumeCreateRequestDTO(ResumeSource.EMPTY)));

        // then
        assertThat(results).filteredOn(ResumeResponseDTO.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(result -> !(result instanceof ResumeResponseDTO))
                .hasSize(THREADS - 1)
                .allSatisfy(result -> assertThat(result).isInstanceOf(BusinessException.class)
                        .extracting("code").isEqualTo(ErrorCode.RESUME_ALREADY_EXISTS));
        assertThat(count("SELECT COUNT(*) FROM resumes WHERE resume_type = 'APPLICATION'")).isEqualTo(1);
    }

    @Test
    @DisplayName("V3: 마스터 복사 중 마지막 항목 저장이 실패하면 공고별 이력서 헤더와 복사된 항목이 모두 롤백된다")
    void copyFailureOnLastItem_RollsBackHeaderAndItems() {
        // given
        String applicantId = applicant("rollback@weiver.com");
        String postingId = posting(applicantId, "회사 A");
        fillMaster(applicantId);
        resumeItemService.addAward(ResumeScope.master(applicantId),
                new AwardItemRequestDTO("LAST", "기관", LocalDate.of(2024, 6, 1), "마지막 수상"));
        // 공고별 이력서로 복사되는 'LAST' 수상(복사 순서상 마지막 항목)의 INSERT만 DB에서 실패시킨다.
        jdbcTemplate.execute("""
                CREATE OR REPLACE FUNCTION fail_last_award_copy() RETURNS trigger AS $$
                BEGIN
                    IF NEW.award_name = 'LAST' AND EXISTS (
                        SELECT 1 FROM resumes r WHERE r.resume_id = NEW.resume_id AND r.resume_type = 'APPLICATION') THEN
                        RAISE EXCEPTION 'injected copy failure';
                    END IF;
                    RETURN NEW;
                END $$ LANGUAGE plpgsql
                """);
        jdbcTemplate.execute("CREATE TRIGGER trg_fail_last_award_copy BEFORE INSERT ON awards "
                + "FOR EACH ROW EXECUTE FUNCTION fail_last_award_copy()");

        try {
            // when & then
            assertThatThrownBy(() -> resumeService.createApplicationResume(
                    applicantId, postingId, new ResumeCreateRequestDTO(ResumeSource.MASTER)))
                    .rootCause().hasMessageContaining("injected copy failure");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER trg_fail_last_award_copy ON awards");
            jdbcTemplate.execute("DROP FUNCTION fail_last_award_copy()");
        }

        assertThat(count("SELECT COUNT(*) FROM resumes WHERE resume_type = 'APPLICATION'")).isZero();
        for (String table : List.of("educations", "work_experiences", "certificates", "awards")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + " t JOIN resumes r ON r.resume_id = t.resume_id "
                    + "WHERE r.resume_type <> 'MASTER'")).as(table).isZero();
        }
        assertThat(count("SELECT COUNT(*) FROM awards")).isEqualTo(2);
        assertThatThrownBy(() -> resumeService.getApplicationResume(applicantId, postingId))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_NOT_FOUND);
    }

    @Test
    @DisplayName("V4: 마스터·A(MASTER 복사)·B(EMPTY)는 서로 독립이다: 복사본은 새 PK이고 한쪽 수정·삭제가 다른 쪽에 영향이 없다")
    void editsAreIndependentAcrossResumes() {
        // given
        String applicantId = applicant("independent@weiver.com");
        String postingA = posting(applicantId, "회사 A");
        String postingB = posting(applicantId, "회사 B");
        fillMaster(applicantId);
        ResumeResponseDTO master = resumeService.getMasterResume(applicantId);

        ResumeResponseDTO a = resumeService.createApplicationResume(applicantId, postingA,
                new ResumeCreateRequestDTO(ResumeSource.MASTER));
        ResumeResponseDTO b = resumeService.createApplicationResume(applicantId, postingB,
                new ResumeCreateRequestDTO(ResumeSource.EMPTY));

        // then: 복사본은 값이 같고 PK가 다르다
        assertThat(a.educations()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("educationId")
                .containsExactlyElementsOf(master.educations());
        assertThat(a.workExperiences()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("experienceId")
                .containsExactlyElementsOf(master.workExperiences());
        assertThat(a.certificates()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("certificateId")
                .containsExactlyElementsOf(master.certificates());
        assertThat(a.awards()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("awardId")
                .containsExactlyElementsOf(master.awards());
        assertThat(a.educations().get(0).educationId()).isNotEqualTo(master.educations().get(0).educationId());
        assertThat(a.awards().get(0).awardId()).isNotEqualTo(master.awards().get(0).awardId());
        assertThat(b.educations()).isEmpty();
        assertThat(b.awards()).isEmpty();

        // when: A 학력 수정, A 수상 삭제, 마스터 경력 수정
        ScopeIds ids = new ScopeIds(applicantId, postingA);
        resumeItemService.updateEducation(ids.a(), a.educations().get(0).educationId(),
                education("A만 바꾼 학교", "3.9", "4.3"));
        resumeItemService.deleteAward(ids.a(), a.awards().get(0).awardId());
        resumeItemService.updateExperience(ids.master(), master.workExperiences().get(0).experienceId(),
                experience("마스터만 바꾼 회사", EmploymentStatus.EMPLOYED, null));

        // then
        ResumeResponseDTO masterAfter = resumeService.getMasterResume(applicantId);
        ResumeResponseDTO aAfter = resumeService.getApplicationResume(applicantId, postingA);
        ResumeResponseDTO bAfter = resumeService.getApplicationResume(applicantId, postingB);
        assertThat(masterAfter.educations().get(0).schoolName()).isEqualTo("한양대");
        assertThat(masterAfter.awards()).hasSize(1);
        assertThat(masterAfter.workExperiences().get(0).companyName()).isEqualTo("마스터만 바꾼 회사");
        assertThat(aAfter.educations().get(0).schoolName()).isEqualTo("A만 바꾼 학교");
        assertThat(aAfter.educations().get(0).gpaScale()).isEqualTo(4.3);
        assertThat(aAfter.awards()).isEmpty();
        assertThat(aAfter.workExperiences().get(0).companyName()).isEqualTo("원래 회사");
        assertThat(bAfter.educations()).isEmpty();
        assertThat(bAfter.workExperiences()).isEmpty();

        // 마스터 항목 ID로 A를 고치면 404(다른 이력서 소속)
        assertThatThrownBy(() -> resumeItemService.updateEducation(ids.a(), master.educations().get(0).educationId(),
                education("x", null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.EDUCATION_NOT_FOUND);
    }

    @Test
    @DisplayName("V5: 기존 PUT은 마스터 항목만 지우고 공고별 이력서 항목은 남긴다. 공고별 항목 ID를 넣으면 EDUCATION_NOT_FOUND다")
    void legacyPut_TouchesMasterOnly() {
        // given
        String applicantId = applicant("legacy-put@weiver.com");
        String postingA = posting(applicantId, "회사 A");
        fillMaster(applicantId);
        ResumeResponseDTO a = resumeService.createApplicationResume(applicantId, postingA,
                new ResumeCreateRequestDTO(ResumeSource.MASTER));

        // when: 화면에 학력이 하나도 없다는 전체 덮어쓰기
        educationService.updateEducationInfo(applicantId, new EducationUpdateRequestDTO(List.of()));

        // then
        assertThat(resumeService.getMasterResume(applicantId).educations()).isEmpty();
        assertThat(resumeService.getApplicationResume(applicantId, postingA).educations()).hasSize(1);
        Long applicationEducationId = a.educations().get(0).educationId();
        assertThatThrownBy(() -> educationService.updateEducationInfo(applicantId, new EducationUpdateRequestDTO(List.of(
                new EducationUpdateDetailDTO(applicationEducationId, Degree.BACHELOR, "학교", "전공", 4.0,
                        YearMonth.of(2020, 3), YearMonth.of(2024, 2), Status.GRADUATED)))))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.EDUCATION_NOT_FOUND);
        assertThat(resumeService.getApplicationResume(applicantId, postingA).educations()).hasSize(1);
    }

    @Test
    @DisplayName("V5: 수상·자격증·경력 기존 PUT도 마스터 항목만 지우고 공고별 항목은 남기며, 공고별 항목 ID를 넣으면 종류별 NOT_FOUND다")
    void legacyPut_OtherKinds_TouchMasterOnly() {
        // given
        String applicantId = applicant("legacy-put-kinds@weiver.com");
        String postingA = posting(applicantId, "회사 A");
        fillMaster(applicantId);
        ResumeResponseDTO a = resumeService.createApplicationResume(applicantId, postingA,
                new ResumeCreateRequestDTO(ResumeSource.MASTER));
        Long awardId = a.awards().get(0).awardId();
        Long certificateId = a.certificates().get(0).certificateId();
        Long experienceId = a.workExperiences().get(0).experienceId();

        // when: 빈 목록 전체 덮어쓰기
        awardService.updateAwardInfo(applicantId, new AwardUpdateRequestDTO(List.of()));
        certificateService.updateCertificateInfo(applicantId, new CertificateUpdateRequestDTO(List.of()));
        workExperienceService.updateWorkExperienceInfo(applicantId, new WorkExperienceUpdateRequestDTO(List.of()));

        // then: (a) 마스터 항목만 삭제
        ResumeResponseDTO masterAfter = resumeService.getMasterResume(applicantId);
        assertThat(masterAfter.awards()).isEmpty();
        assertThat(masterAfter.certificates()).isEmpty();
        assertThat(masterAfter.workExperiences()).isEmpty();
        ResumeResponseDTO aAfter = resumeService.getApplicationResume(applicantId, postingA);
        assertThat(aAfter.awards()).extracting("awardId").containsExactly(awardId);
        assertThat(aAfter.certificates()).extracting("certificateId").containsExactly(certificateId);
        assertThat(aAfter.workExperiences()).extracting("experienceId").containsExactly(experienceId);

        // (b) 공고별 항목 ID를 넣으면 종류별 NOT_FOUND
        assertThatThrownBy(() -> awardService.updateAwardInfo(applicantId, new AwardUpdateRequestDTO(List.of(
                new AwardUpdateDetailDTO(awardId, LocalDate.of(2024, 1, 1), "상", "기관")))))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.AWARD_NOT_FOUND);
        assertThatThrownBy(() -> certificateService.updateCertificateInfo(applicantId, new CertificateUpdateRequestDTO(
                List.of(new CertificateUpdateDetailDTO(certificateId, LocalDate.of(2024, 1, 1), "자격증", "기관")))))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.CERTIFICATION_NOT_FOUND);
        assertThatThrownBy(() -> workExperienceService.updateWorkExperienceInfo(applicantId,
                new WorkExperienceUpdateRequestDTO(List.of(new WorkExperienceUpdateDetailDTO(experienceId, "회사",
                        LocalDate.of(2020, 1, 1), null, EmploymentType.FULL_TIME, "사원", "업무", true)))))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.EXPERIENCE_NOT_FOUND);
        ResumeResponseDTO aFinal = resumeService.getApplicationResume(applicantId, postingA);
        assertThat(aFinal.awards()).hasSize(1);
        assertThat(aFinal.certificates()).hasSize(1);
        assertThat(aFinal.workExperiences()).hasSize(1);
    }

    @Test
    @DisplayName("V5: 기존 경력 POST는 마스터에 쓰고 퇴사일로 재직 상태를 파생한다")
    void legacyPost_WritesMasterAndDerivesEmploymentStatus() {
        // given
        String applicantId = applicant("legacy-post@weiver.com");

        // when
        workExperienceService.saveWorkExperienceInfo(applicantId, new WorkExperienceRequestDTO(List.of(
                new WorkExperienceDetailDTO("재직 회사", LocalDate.of(2023, 1, 1), null, EmploymentType.FULL_TIME,
                        "사원", "업무", true),
                new WorkExperienceDetailDTO("퇴사 회사", LocalDate.of(2020, 1, 1), LocalDate.of(2022, 1, 1),
                        EmploymentType.PART_TIME, "알바", "업무", false))));

        // then
        ResumeResponseDTO master = resumeService.getMasterResume(applicantId);
        assertThat(master.workExperiences()).extracting("companyName", "employmentStatus")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("재직 회사", "EMPLOYED"),
                        org.assertj.core.groups.Tuple.tuple("퇴사 회사", "RESIGNED"));
        assertThat(count("SELECT COUNT(*) FROM resumes WHERE resume_type = 'MASTER'")).isEqualTo(1);
    }

    @Test
    @DisplayName("V5: 분석 스냅샷과 직급 조회는 마스터 항목만 읽고, 마스터가 없으면 빈 목록·null이다")
    void snapshotAndPosition_ReadMasterOnly() {
        // given
        String applicantId = applicant("snapshot@weiver.com");
        String postingA = posting(applicantId, "회사 A");
        String noMasterId = applicant("snapshot-no-master@weiver.com");
        fillMaster(applicantId);
        resumeService.createApplicationResume(applicantId, postingA, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        ScopeIds ids = new ScopeIds(applicantId, postingA);
        resumeItemService.addEducation(ids.a(), education("공고별 학교", null, null));
        resumeItemService.addExperience(ids.a(), experience("공고별 회사", EmploymentStatus.EMPLOYED, null));
        resumeItemService.addCertificate(ids.a(), new CertificateItemRequestDTO("공고별 자격증", LocalDate.now(), null, null));
        resumeItemService.addAward(ids.a(), new AwardItemRequestDTO("공고별 수상", "기관", LocalDate.now(), "설명"));

        // when
        ApplicantAnalysisRequestedData snapshot = inTransaction(() ->
                snapshotService.assemble(applicantRepository.findByPublicId(applicantId).orElseThrow(), 1));
        ApplicantAnalysisRequestedData empty = inTransaction(() ->
                snapshotService.assemble(applicantRepository.findByPublicId(noMasterId).orElseThrow(), 1));

        // then
        assertThat(snapshot.educations()).extracting("schoolName").containsExactly("한양대");
        assertThat(snapshot.experiences()).extracting("experienceName").containsExactly("원래 회사");
        assertThat(snapshot.certifications()).containsExactly("정보처리기사");
        assertThat(snapshot.awards()).extracting("awardName").containsExactly("최우수상");
        assertThat(workExperienceService.getPositionName(applicantId)).isEqualTo("사원");
        assertThat(empty.educations()).isEmpty();
        assertThat(empty.experiences()).isEmpty();
        assertThat(workExperienceService.getPositionName(noMasterId)).isNull();
        assertThat(count("SELECT COUNT(*) FROM resumes r JOIN applicants a ON a.applicant_id = r.applicant_id "
                + "WHERE a.public_id = '" + noMasterId + "'")).isZero();
    }

    @Test
    @DisplayName("#276: 마스터가 없어도 해당 없음을 저장하고, 학력 없이 완료하면 RESUME_INCOMPLETE이고 아무것도 바뀌지 않는다")
    void updateMasterProgress_LazyCreateAndIncomplete() {
        // given
        String applicantId = applicant("progress-lazy@weiver.com");

        // when & then
        assertThatThrownBy(() -> resumeService.updateMasterProgress(applicantId, progress(true, true, true, true)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESUME_INCOMPLETE);
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, false);

        resumeService.updateMasterProgress(applicantId, progress(true, true, false, false));
        assertProgress(resumeService.getMasterResume(applicantId), true, true, false, false);

        resumeItemService.addEducation(ResumeScope.master(applicantId), education("한양대", null, null));
        resumeService.updateMasterProgress(applicantId, progress(true, true, true, true));
        assertProgress(resumeService.getMasterResume(applicantId), true, true, true, true);
    }

    @Test
    @DisplayName("#276: 항목이 있는 섹션을 해당 없음으로 바꾸면 섹션마다 RESUME_SECTION_NOT_EMPTY다")
    void updateMasterProgress_SectionNotEmpty() {
        // given
        String applicantId = applicant("progress-not-empty@weiver.com");
        fillMaster(applicantId);

        // when & then
        for (ResumeProgressRequestDTO request : List.of(progress(true, false, false, false),
                progress(false, true, false, false), progress(false, false, true, false))) {
            assertThatThrownBy(() -> resumeService.updateMasterProgress(applicantId, request))
                    .isInstanceOf(BusinessException.class)
                    .extracting("code").isEqualTo(ErrorCode.RESUME_SECTION_NOT_EMPTY);
        }
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, false);
    }

    @Test
    @DisplayName("#276: 항목을 추가하면 그 섹션의 해당 없음만 풀리고, 마지막 학력을 지우면 작성 완료가 풀린다")
    void itemChanges_KeepProgressConsistent() {
        // given
        String applicantId = applicant("progress-items@weiver.com");
        ResumeScope master = ResumeScope.master(applicantId);
        Long first = resumeItemService.addEducation(master, education("한양대", null, null)).educationId();
        Long second = resumeItemService.addEducation(master, education("대학원", null, null)).educationId();
        resumeService.updateMasterProgress(applicantId, progress(true, true, true, true));

        // when & then
        resumeItemService.addExperience(master, experience("회사", EmploymentStatus.EMPLOYED, null));
        assertProgress(resumeService.getMasterResume(applicantId), false, true, true, true);
        resumeItemService.addCertificate(master, new CertificateItemRequestDTO("자격증", LocalDate.of(2024, 1, 1), null, null));
        assertProgress(resumeService.getMasterResume(applicantId), false, false, true, true);
        resumeItemService.addAward(master, new AwardItemRequestDTO("수상", "기관", LocalDate.of(2024, 1, 1), "설명"));
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, true);

        resumeItemService.deleteEducation(master, first);
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, true);
        resumeItemService.deleteEducation(master, second);
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, false);
    }

    @Test
    @DisplayName("#276: 기존 온보딩 PUT으로 마스터 항목을 넣거나 학력을 모두 지워도 해당 없음·작성 완료가 맞춰진다")
    void legacyPut_KeepsProgressConsistent() {
        // given
        String applicantId = applicant("progress-legacy@weiver.com");
        resumeItemService.addEducation(ResumeScope.master(applicantId), education("한양대", null, null));
        resumeService.updateMasterProgress(applicantId, progress(true, true, true, true));

        // when: 빈 목록 저장은 해당 없음을 바꾸지 않는다
        awardService.updateAwardInfo(applicantId, new AwardUpdateRequestDTO(List.of()));
        assertProgress(resumeService.getMasterResume(applicantId), true, true, true, true);

        awardService.updateAwardInfo(applicantId, new AwardUpdateRequestDTO(
                List.of(new AwardUpdateDetailDTO(null, LocalDate.of(2024, 1, 1), "상", "기관"))));
        certificateService.updateCertificateInfo(applicantId, new CertificateUpdateRequestDTO(
                List.of(new CertificateUpdateDetailDTO(null, LocalDate.of(2024, 1, 1), "자격증", "기관"))));
        workExperienceService.updateWorkExperienceInfo(applicantId, new WorkExperienceUpdateRequestDTO(
                List.of(new WorkExperienceUpdateDetailDTO(null, "회사", LocalDate.of(2020, 1, 1), null,
                        EmploymentType.FULL_TIME, "사원", "업무", true))));
        educationService.updateEducationInfo(applicantId, new EducationUpdateRequestDTO(List.of()));

        // then
        assertProgress(resumeService.getMasterResume(applicantId), false, false, false, false);
    }

    @Test
    @DisplayName("#276: 마스터를 불러온 공고별 이력서는 해당 없음만 복사하고 작성 완료는 false다. 빈 이력서는 모두 false다")
    void createApplicationResume_CopiesNoHistoryOnly() {
        // given
        String applicantId = applicant("progress-copy@weiver.com");
        String postingA = posting(applicantId, "회사 A");
        String postingB = posting(applicantId, "회사 B");
        resumeItemService.addEducation(ResumeScope.master(applicantId), education("한양대", null, null));
        resumeService.updateMasterProgress(applicantId, progress(true, false, true, true));

        // when
        resumeService.createApplicationResume(applicantId, postingA, new ResumeCreateRequestDTO(ResumeSource.MASTER));
        resumeService.createApplicationResume(applicantId, postingB, new ResumeCreateRequestDTO(ResumeSource.EMPTY));
        resumeItemService.addExperience(new ScopeIds(applicantId, postingA).a(),
                experience("공고별 회사", EmploymentStatus.EMPLOYED, null));

        // then: 공고별 항목 추가는 그 이력서의 값만 바꾼다
        assertProgress(resumeService.getApplicationResume(applicantId, postingA), false, false, true, false);
        assertProgress(resumeService.getApplicationResume(applicantId, postingB), false, false, false, false);
        assertProgress(resumeService.getMasterResume(applicantId), true, false, true, true);
    }

    @Test
    @DisplayName("#276: 마스터 쓰기는 앞선 쓰기가 끝날 때까지 기다려, 커밋 전 경력 추가를 놓치고 해당 없음을 저장하지 않는다")
    void masterWrites_AreSerialized() throws Exception {
        // given: 경력을 추가했지만 아직 커밋하지 않은 트랜잭션
        String applicantId = applicant("progress-race@weiver.com");
        ResumeScope master = ResumeScope.master(applicantId);
        resumeItemService.addEducation(master, education("한양대", null, null));
        resumeService.updateMasterProgress(applicantId, progress(true, true, true, true));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> waiting = new ArrayList<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                resumeItemService.addExperience(master, experience("회사", EmploymentStatus.EMPLOYED, null));

                // when: 그사이 해당 없음 저장과 자격증 추가가 들어온다
                waiting.add(executor.submit(() ->
                        resumeService.updateMasterProgress(applicantId, progress(true, true, true, true))));
                waiting.add(executor.submit(() -> resumeItemService.addCertificate(master,
                        new CertificateItemRequestDTO("자격증", LocalDate.of(2024, 1, 1), null, null))));
                for (Future<?> future : waiting) {
                    assertThatThrownBy(() -> future.get(1, TimeUnit.SECONDS))
                            .isInstanceOf(java.util.concurrent.TimeoutException.class);
                }
            });

            // then: 커밋된 경력을 보고 거부하고, 자격증 추가는 경력의 '해당 없음'을 되살리지 않는다
            assertThatThrownBy(() -> waiting.get(0).get(20, TimeUnit.SECONDS))
                    .cause().isInstanceOf(BusinessException.class)
                    .extracting("code").isEqualTo(ErrorCode.RESUME_SECTION_NOT_EMPTY);
            waiting.get(1).get(20, TimeUnit.SECONDS);
            assertProgress(resumeService.getMasterResume(applicantId), false, false, true, true);
        } finally {
            executor.shutdownNow();
        }
    }

    private ResumeProgressRequestDTO progress(boolean noCareer, boolean noCertificate, boolean noAward, boolean completed) {
        return new ResumeProgressRequestDTO(noCareer, noCertificate, noAward, completed);
    }

    private void assertProgress(ResumeResponseDTO resume, boolean noCareer, boolean noCertificate, boolean noAward,
                                boolean completed) {
        assertThat(List.of(resume.noCareerHistory(), resume.noCertificateHistory(), resume.noAwardHistory(),
                resume.completed())).containsExactly(noCareer, noCertificate, noAward, completed);
    }

    private record ScopeIds(String applicantId, String postingId) {
        ResumeScope master() {
            return ResumeScope.master(applicantId);
        }

        ResumeScope a() {
            return ResumeScope.application(applicantId, postingId);
        }
    }

    private void fillMaster(String applicantId) {
        ResumeScope master = ResumeScope.master(applicantId);
        resumeItemService.addEducation(master, education("한양대", "4.10", "4.5"));
        resumeItemService.addExperience(master, experience("원래 회사", EmploymentStatus.RESIGNED, YearMonth.of(2023, 12)));
        resumeItemService.addCertificate(master, new CertificateItemRequestDTO("정보처리기사", LocalDate.of(2023, 5, 1), null, "합격"));
        resumeItemService.addAward(master, new AwardItemRequestDTO("최우수상", "학교", LocalDate.of(2022, 11, 1), "해커톤 1위"));
    }

    private EducationItemRequestDTO education(String school, String gpa, String scale) {
        return new EducationItemRequestDTO(Degree.BACHELOR, school, "컴퓨터공학",
                gpa == null ? null : new BigDecimal(gpa), scale == null ? null : new BigDecimal(scale),
                YearMonth.of(2019, 3), YearMonth.of(2023, 2), Status.GRADUATED);
    }

    private WorkExperienceItemRequestDTO experience(String company, EmploymentStatus status, YearMonth endDate) {
        return new WorkExperienceItemRequestDTO(company, "사원", EmploymentType.FULL_TIME, status,
                YearMonth.of(2023, 1), endDate, "백엔드 개발", null);
    }

    private String applicant(String email) {
        return applicantRepository.save(Applicant.builder().email(email).build()).getPublicId();
    }

    /** 실제 #230 등록 서비스로 공고를 만든다. */
    private String posting(String applicantId, String companyName) {
        return applicantJobPostingService.create(applicantId,
                new ApplicantJobPostingRequestDTO(companyName, "백엔드", "공고 내용", null)).postingPublicId();
    }

    private long count(String sql) {
        return jdbcTemplate.queryForObject(sql, Long.class);
    }

    private <T> T inTransaction(java.util.function.Supplier<T> work) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template.execute(status -> work.get());
    }

    /** 같은 작업을 THREADS개 스레드에서 동시에 시작한다. 결과 또는 던진 예외를 모은다. */
    private List<Object> runConcurrently(Callable<?> task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        return task.call();
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }
}
