package com.weiver.applicant.repository;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.type.ResumeType;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.repository.ApplicantJobPostingRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * resumes 테이블의 유일·CHECK 제약이 ddl-auto(create-drop)로 실제 PostgreSQL에 만들어지는지 확인한다(V1).
 * CHECK 위반은 정적 팩토리로 만들 수 없으므로 JDBC로 직접 넣는다.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(ResumeRepositoryTest.TestConfig.class)
class ResumeRepositoryTest {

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

    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("같은 구직자의 MASTER 이력서는 두 번째 저장에서 유일 제약으로 거부된다")
    void masterDuplicate_Rejected() {
        // given
        Applicant applicant = applicant("dup-master@weiver.com");
        resumeRepository.saveAndFlush(Resume.master(applicant));

        // when & then
        assertThatThrownBy(() -> resumeRepository.saveAndFlush(Resume.master(applicant)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("같은 공고의 APPLICATION 이력서는 두 번째 저장에서 유일 제약으로 거부된다")
    void applicationDuplicate_Rejected() {
        // given
        Applicant applicant = applicant("dup-app@weiver.com");
        ApplicantJobPosting posting = posting(applicant);
        resumeRepository.saveAndFlush(Resume.application(applicant, posting));

        // when & then
        assertThatThrownBy(() -> resumeRepository.saveAndFlush(Resume.application(applicant, posting)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("한 구직자가 MASTER 1벌과 서로 다른 공고의 APPLICATION 여러 벌을 가질 수 있다")
    void masterAndApplications_Coexist() {
        // given
        Applicant applicant = applicant("coexist@weiver.com");

        // when
        resumeRepository.saveAndFlush(Resume.master(applicant));
        resumeRepository.saveAndFlush(Resume.application(applicant, posting(applicant)));
        resumeRepository.saveAndFlush(Resume.application(applicant, posting(applicant)));

        // then
        assertThat(resumeRepository.count()).isEqualTo(3);
        assertThat(resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER)).isPresent();
    }

    @Test
    @DisplayName("다른 구직자의 MASTER 이력서는 서로 공존한다")
    void mastersOfDifferentApplicants_Coexist() {
        // given
        Applicant first = applicant("master-1@weiver.com");
        Applicant second = applicant("master-2@weiver.com");

        // when
        resumeRepository.saveAndFlush(Resume.master(first));
        resumeRepository.saveAndFlush(Resume.master(second));

        // then
        assertThat(resumeRepository.findByApplicantAndResumeType(first, ResumeType.MASTER)).isPresent();
        assertThat(resumeRepository.findByApplicantAndResumeType(second, ResumeType.MASTER)).isPresent();
    }

    @Test
    @DisplayName("CHECK: MASTER 이력서에 공고를 연결하면 거부된다")
    void check_MasterWithPosting_Rejected() {
        // given
        Applicant applicant = applicant("ck-1@weiver.com");
        ApplicantJobPosting posting = posting(applicant);

        // when & then
        assertThatThrownBy(() -> insertRaw(applicant.getApplicantId(), "MASTER", posting.getJobPostingId(), true))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_resumes_type_shape");
    }

    @Test
    @DisplayName("CHECK: 공고 없는 APPLICATION 이력서는 거부된다")
    void check_ApplicationWithoutPosting_Rejected() {
        // given
        Applicant applicant = applicant("ck-2@weiver.com");

        // when & then
        assertThatThrownBy(() -> insertRaw(applicant.getApplicantId(), "APPLICATION", null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_resumes_type_shape");
    }

    @Test
    @DisplayName("CHECK: master_flag가 유형과 맞지 않으면(MASTER에 NULL, APPLICATION에 TRUE) 거부된다")
    void check_FlagMismatch_Rejected() {
        // given
        Applicant applicant = applicant("ck-3@weiver.com");

        // when & then
        assertThatThrownBy(() -> insertRaw(applicant.getApplicantId(), "MASTER", null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_resumes_type_shape");
    }

    @Test
    @DisplayName("CHECK: APPLICATION 이력서에 master_flag TRUE를 넣으면 거부된다")
    void check_ApplicationWithMasterFlag_Rejected() {
        // given
        Applicant applicant = applicant("ck-4@weiver.com");
        ApplicantJobPosting posting = posting(applicant);

        // when & then
        assertThatThrownBy(() -> insertRaw(applicant.getApplicantId(), "APPLICATION", posting.getJobPostingId(), true))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_resumes_type_shape");
    }

    @Test
    @DisplayName("ON CONFLICT 마스터 생성은 두 번 실행해도 MASTER 1행만 남기고 트랜잭션을 깨지 않는다")
    void insertMasterIfAbsent_IsIdempotent() {
        // given
        Applicant applicant = applicant("on-conflict@weiver.com");

        // when
        int first = resumeRepository.insertMasterIfAbsent(applicant.getApplicantId(), LocalDateTime.now());
        int second = resumeRepository.insertMasterIfAbsent(applicant.getApplicantId(), LocalDateTime.now());

        // then
        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
        Resume master = resumeRepository.findByApplicantAndResumeType(applicant, ResumeType.MASTER).orElseThrow();
        assertThat(master.getMasterFlag()).isTrue();
        assertThat(master.getJobPosting()).isNull();
        assertThat(master.getCreateTime()).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM resumes WHERE applicant_id = ?", Long.class, applicant.getApplicantId()))
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("네 항목 테이블에 resume_id와 새 컬럼이 생기고 자격증 발급처는 NULL을 허용한다")
    void itemColumns_Created() {
        assertThat(column("educations", "resume_id")).isEqualTo("bigint|YES");
        assertThat(column("work_experiences", "resume_id")).isEqualTo("bigint|YES");
        assertThat(column("certificates", "resume_id")).isEqualTo("bigint|YES");
        assertThat(column("awards", "resume_id")).isEqualTo("bigint|YES");
        assertThat(column("educations", "gpa_scale")).isEqualTo("numeric|YES");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT numeric_precision || ',' || numeric_scale FROM information_schema.columns
                WHERE table_name = 'educations' AND column_name = 'gpa_scale'
                """, String.class)).isEqualTo("2,1");
        assertThat(column("work_experiences", "employment_status")).isEqualTo("character varying|YES");
        assertThat(column("certificates", "issuer")).isEqualTo("character varying|YES");
        assertThat(column("certificates", "score_or_grade")).isEqualTo("character varying|YES");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT character_maximum_length FROM information_schema.columns
                WHERE table_name = 'certificates' AND column_name = 'score_or_grade'
                """, Integer.class)).isEqualTo(50);
        assertThat(column("awards", "description")).isEqualTo("text|YES");
    }

    private String column(String table, String column) {
        return jdbcTemplate.queryForObject("""
                SELECT data_type || '|' || is_nullable FROM information_schema.columns
                WHERE table_name = ? AND column_name = ?
                """, String.class, table, column);
    }

    private void insertRaw(Long applicantId, String type, Long postingId, Boolean flag) {
        jdbcTemplate.update("""
                INSERT INTO resumes (applicant_id, resume_type, job_posting_id, master_flag, create_time, update_time)
                VALUES (?, ?, ?, ?, now(), now())
                """, applicantId, type, postingId, flag);
    }

    private Applicant applicant(String email) {
        return applicantRepository.saveAndFlush(Applicant.builder().email(email).build());
    }

    private ApplicantJobPosting posting(Applicant applicant) {
        return postingRepository.saveAndFlush(ApplicantJobPosting.builder()
                .applicant(applicant)
                .companyName("회사")
                .positionName("백엔드")
                .description("공고 내용")
                .build());
    }
}
