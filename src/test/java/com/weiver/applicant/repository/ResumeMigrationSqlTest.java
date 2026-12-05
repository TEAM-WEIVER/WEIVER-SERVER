package com.weiver.applicant.repository;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.dto.request.item.WorkExperienceItemRequestDTO;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.EmploymentStatus;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.applicant.type.Status;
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
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #231 운영 이관 SQL(R8)을 실제 PostgreSQL에서 검증한다(V8).
 *
 * <p>아래 상수가 운영에서 실행할 SQL 원문이다. 순서: 배포 전 {@link #PRE_DEPLOY_DDL} → 새 버전 배포(ddl-auto update가
 * resumes 테이블과 resume_id 등 새 컬럼을 만든다) → {@link #ROW_COUNT_SQL}로 건수 기록 → {@link #BACKFILL_SQL}
 * → {@link #VERIFY_SQL}(모든 violations 0) → {@link #ROW_COUNT_SQL}로 건수 대조 → {@link #CONSTRAINT_DDL}.
 * BACKFILL_SQL은 재실행해도 결과가 같다.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(ResumeMigrationSqlTest.TestConfig.class)
class ResumeMigrationSqlTest {

    /** 배포 전 선행 DDL: 자격증 발급처를 선택값으로 바꾼다(ddl-auto update는 NOT NULL을 풀지 않는다). */
    static final String PRE_DEPLOY_DDL = """
            ALTER TABLE certificates ALTER COLUMN issuer DROP NOT NULL;
            """;

    /** 이관 전후 테이블별 건수. 이관 전후 결과가 같아야 한다. */
    static final String ROW_COUNT_SQL = """
            SELECT 'awards' AS table_name, COUNT(*) AS row_count FROM awards
            UNION ALL SELECT 'certificates', COUNT(*) FROM certificates
            UNION ALL SELECT 'educations', COUNT(*) FROM educations
            UNION ALL SELECT 'work_experiences', COUNT(*) FROM work_experiences
            ORDER BY table_name;
            """;

    /** 이관 본문(1~3단계). 한 트랜잭션으로 실행하며 재실행해도 결과가 같다. */
    static final String BACKFILL_SQL = """
            -- (1) 이관할 항목(resume_id IS NULL)이 하나라도 있는 구직자에게 MASTER 헤더를 만든다. 이미 있으면 건너뛴다.
            INSERT INTO resumes (applicant_id, resume_type, job_posting_id, master_flag, create_time, update_time)
            SELECT a.applicant_id, 'MASTER', NULL, TRUE, LOCALTIMESTAMP, LOCALTIMESTAMP
            FROM applicants a
            WHERE EXISTS (SELECT 1 FROM educations t WHERE t.applicant_id = a.applicant_id AND t.resume_id IS NULL)
               OR EXISTS (SELECT 1 FROM work_experiences t WHERE t.applicant_id = a.applicant_id AND t.resume_id IS NULL)
               OR EXISTS (SELECT 1 FROM certificates t WHERE t.applicant_id = a.applicant_id AND t.resume_id IS NULL)
               OR EXISTS (SELECT 1 FROM awards t WHERE t.applicant_id = a.applicant_id AND t.resume_id IS NULL)
            ON CONFLICT DO NOTHING;

            -- (2) resume_id가 비어 있는 항목을 같은 구직자의 MASTER에 연결한다.
            UPDATE educations t SET resume_id = r.resume_id
            FROM resumes r
            WHERE t.resume_id IS NULL AND r.applicant_id = t.applicant_id AND r.resume_type = 'MASTER';

            UPDATE work_experiences t SET resume_id = r.resume_id
            FROM resumes r
            WHERE t.resume_id IS NULL AND r.applicant_id = t.applicant_id AND r.resume_type = 'MASTER';

            UPDATE certificates t SET resume_id = r.resume_id
            FROM resumes r
            WHERE t.resume_id IS NULL AND r.applicant_id = t.applicant_id AND r.resume_type = 'MASTER';

            UPDATE awards t SET resume_id = r.resume_id
            FROM resumes r
            WHERE t.resume_id IS NULL AND r.applicant_id = t.applicant_id AND r.resume_type = 'MASTER';

            -- (3) 재직 상태가 비어 있는 경력은 퇴사일로 파생한다(퇴사일 없음 = 재직중).
            UPDATE work_experiences
            SET employment_status = CASE WHEN end_date IS NULL THEN 'EMPLOYED' ELSE 'RESIGNED' END
            WHERE employment_status IS NULL;
            """;

    /** (4) 대조 쿼리. 모든 행의 violations가 0이어야 (5)로 넘어간다. */
    static final String VERIFY_SQL = """
            SELECT 'awards.resume_id_null' AS check_name, COUNT(*) AS violations FROM awards WHERE resume_id IS NULL
            UNION ALL SELECT 'certificates.resume_id_null', COUNT(*) FROM certificates WHERE resume_id IS NULL
            UNION ALL SELECT 'educations.resume_id_null', COUNT(*) FROM educations WHERE resume_id IS NULL
            UNION ALL SELECT 'work_experiences.resume_id_null', COUNT(*) FROM work_experiences WHERE resume_id IS NULL
            UNION ALL SELECT 'awards.applicant_mismatch', COUNT(*)
                FROM awards t JOIN resumes r ON r.resume_id = t.resume_id WHERE t.applicant_id <> r.applicant_id
            UNION ALL SELECT 'certificates.applicant_mismatch', COUNT(*)
                FROM certificates t JOIN resumes r ON r.resume_id = t.resume_id WHERE t.applicant_id <> r.applicant_id
            UNION ALL SELECT 'educations.applicant_mismatch', COUNT(*)
                FROM educations t JOIN resumes r ON r.resume_id = t.resume_id WHERE t.applicant_id <> r.applicant_id
            UNION ALL SELECT 'work_experiences.applicant_mismatch', COUNT(*)
                FROM work_experiences t JOIN resumes r ON r.resume_id = t.resume_id WHERE t.applicant_id <> r.applicant_id
            UNION ALL SELECT 'work_experiences.employment_status_null', COUNT(*)
                FROM work_experiences WHERE employment_status IS NULL
            UNION ALL SELECT 'resumes.duplicate_master', COUNT(*)
                FROM (SELECT applicant_id FROM resumes WHERE resume_type = 'MASTER'
                      GROUP BY applicant_id HAVING COUNT(*) > 1) d;
            """;

    /** (5) 대조가 모두 0이면 네 항목 테이블의 resume_id에 NOT NULL을 건다. */
    static final String CONSTRAINT_DDL = """
            ALTER TABLE educations ALTER COLUMN resume_id SET NOT NULL;
            ALTER TABLE work_experiences ALTER COLUMN resume_id SET NOT NULL;
            ALTER TABLE certificates ALTER COLUMN resume_id SET NOT NULL;
            ALTER TABLE awards ALTER COLUMN resume_id SET NOT NULL;
            """;

    private static final List<String> ITEM_TABLES = List.of("educations", "work_experiences", "certificates", "awards");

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

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ApplicantRepository applicantRepository;
    @Autowired private ApplicantJobPostingRepository postingRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private EducationRepository educationRepository;
    @Autowired private WorkExperienceRepository workExperienceRepository;

    @Test
    @DisplayName("V8: 레거시 항목을 마스터로 이관하고, 기존 마스터·공고별 이력서는 보존하며, 제약 DDL 성공 후 재실행해도 변화가 없다")
    void migration_BackfillsVerifiesConstrainsAndIsRerunnable() {
        // given: 레거시 형태 행(resume_id NULL, employment_status NULL)과 이미 이력서를 쓰는 구직자를 섞는다.
        Applicant legacyAll = applicant("legacy-all@weiver.com");
        insertLegacyEducation(legacyAll, "레거시 대학");
        insertLegacyExperience(legacyAll, "재직 회사", null, null);
        insertLegacyExperience(legacyAll, "퇴사 회사", LocalDate.of(2022, 1, 31), null);
        insertLegacyCertificate(legacyAll, "정보처리기사");
        insertLegacyAward(legacyAll, "레거시 수상");

        Applicant legacyAwardOnly = applicant("legacy-award@weiver.com");
        insertLegacyAward(legacyAwardOnly, "수상만 있음");

        Applicant noItems = applicant("no-items@weiver.com");

        // 이미 마스터와 공고별 이력서를 쓰는 구직자 + 같은 구직자의 레거시 행
        Applicant existing = applicant("existing@weiver.com");
        Resume existingMaster = resumeRepository.save(Resume.master(existing));
        educationRepository.save(Education.create(existingMaster, education("마스터 대학")));
        Resume existingApplication = resumeRepository.save(Resume.application(existing, posting(existing)));
        educationRepository.save(Education.create(existingApplication, education("공고별 대학")));
        workExperienceRepository.save(WorkExperience.create(existingApplication, new WorkExperienceItemRequestDTO(
                "공고별 회사", "사원", EmploymentType.FULL_TIME, EmploymentStatus.EMPLOYED,
                LocalDate.of(2024, 1, 1), null, "업무", true)));
        insertLegacyEducation(existing, "레거시 대학 2");
        // 이미 재직 상태가 있는 행은 퇴사일과 무관하게 그대로 둔다.
        insertLegacyExperience(existing, "상태 있는 레거시", LocalDate.of(2021, 1, 1), "EMPLOYED");

        // 공고별 이력서만 있고 레거시 행이 없는 구직자: 마스터를 만들지 않는다.
        Applicant applicationOnly = applicant("application-only@weiver.com");
        Resume onlyApplication = resumeRepository.save(Resume.application(applicationOnly, posting(applicationOnly)));
        educationRepository.save(Education.create(onlyApplication, education("공고별만")));

        List<Map<String, Object>> countsBefore = jdbcTemplate.queryForList(ROW_COUNT_SQL);
        Map<String, List<Map<String, Object>>> valuesBefore = itemValues();

        // when
        jdbcTemplate.execute(PRE_DEPLOY_DDL);
        jdbcTemplate.execute(BACKFILL_SQL);

        // then: 대조 쿼리 전부 0, 건수·값 보존
        assertThat(jdbcTemplate.queryForList(VERIFY_SQL))
                .allSatisfy(row -> assertThat(((Number) row.get("violations")).longValue())
                        .as(String.valueOf(row.get("check_name"))).isZero())
                .hasSize(10);
        assertThat(jdbcTemplate.queryForList(ROW_COUNT_SQL)).isEqualTo(countsBefore);
        assertThat(itemValues()).isEqualTo(valuesBefore);

        assertThat(masterIds(legacyAll)).hasSize(1);
        assertThat(masterIds(legacyAwardOnly)).hasSize(1);
        assertThat(masterIds(noItems)).isEmpty();
        assertThat(masterIds(applicationOnly)).isEmpty();
        assertThat(masterIds(existing)).containsExactly(existingMaster.getResumeId());

        // 레거시 행은 자기 구직자의 마스터에, 기존 공고별 이력서 항목은 원래 이력서에 남는다.
        assertThat(resumeIdOf("educations", "school_name", "레거시 대학 2")).isEqualTo(existingMaster.getResumeId());
        assertThat(resumeIdOf("educations", "school_name", "공고별 대학")).isEqualTo(existingApplication.getResumeId());
        assertThat(resumeIdOf("educations", "school_name", "공고별만")).isEqualTo(onlyApplication.getResumeId());
        assertThat(resumeIdOf("educations", "school_name", "레거시 대학")).isEqualTo(masterIds(legacyAll).get(0));
        assertThat(resumeIdOf("awards", "award_name", "수상만 있음")).isEqualTo(masterIds(legacyAwardOnly).get(0));

        assertThat(statusOf("재직 회사")).isEqualTo("EMPLOYED");
        assertThat(statusOf("퇴사 회사")).isEqualTo("RESIGNED");
        assertThat(statusOf("상태 있는 레거시")).isEqualTo("EMPLOYED");
        assertThat(statusOf("공고별 회사")).isEqualTo("EMPLOYED");

        // (5) 제약 DDL이 성공한다.
        jdbcTemplate.execute(CONSTRAINT_DDL);
        for (String table : ITEM_TABLES) {
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT is_nullable FROM information_schema.columns
                    WHERE table_name = ? AND column_name = 'resume_id'
                    """, String.class, table)).as(table).isEqualTo("NO");
        }

        // 재실행해도 변화가 없다.
        List<Map<String, Object>> resumesBefore = jdbcTemplate.queryForList("SELECT * FROM resumes ORDER BY resume_id");
        Map<String, List<Map<String, Object>>> linkedBefore = itemRows();
        jdbcTemplate.execute(PRE_DEPLOY_DDL);
        jdbcTemplate.execute(BACKFILL_SQL);
        jdbcTemplate.execute(CONSTRAINT_DDL);
        assertThat(jdbcTemplate.queryForList("SELECT * FROM resumes ORDER BY resume_id")).isEqualTo(resumesBefore);
        assertThat(itemRows()).isEqualTo(linkedBefore);
        assertThat(jdbcTemplate.queryForList(VERIFY_SQL))
                .allSatisfy(row -> assertThat(((Number) row.get("violations")).longValue()).isZero());
    }

    /** 이관이 바꾸면 안 되는 값(resume_id·employment_status 제외 전체 컬럼). */
    private Map<String, List<Map<String, Object>>> itemValues() {
        return Map.of(
                "educations", jdbcTemplate.queryForList("""
                        SELECT education_id, applicant_id, degree, school_name, major, gpa, gpa_scale,
                               start_date, end_date, status, create_time, update_time
                        FROM educations ORDER BY education_id
                        """),
                "work_experiences", jdbcTemplate.queryForList("""
                        SELECT experience_id, applicant_id, company_name, position, employment_type, start_date,
                               end_date, duties, is_recognized, create_time, update_time
                        FROM work_experiences ORDER BY experience_id
                        """),
                "certificates", jdbcTemplate.queryForList("""
                        SELECT certificate_id, applicant_id, certificate_name, issuer, score_or_grade,
                               acquisition_date, create_time, update_time
                        FROM certificates ORDER BY certificate_id
                        """),
                "awards", jdbcTemplate.queryForList("""
                        SELECT award_id, applicant_id, award_name, issuer, award_date, description,
                               create_time, update_time
                        FROM awards ORDER BY award_id
                        """));
    }

    private Map<String, List<Map<String, Object>>> itemRows() {
        return Map.of(
                "educations", jdbcTemplate.queryForList("SELECT * FROM educations ORDER BY education_id"),
                "work_experiences", jdbcTemplate.queryForList("SELECT * FROM work_experiences ORDER BY experience_id"),
                "certificates", jdbcTemplate.queryForList("SELECT * FROM certificates ORDER BY certificate_id"),
                "awards", jdbcTemplate.queryForList("SELECT * FROM awards ORDER BY award_id"));
    }

    private List<Long> masterIds(Applicant applicant) {
        return jdbcTemplate.queryForList(
                "SELECT resume_id FROM resumes WHERE applicant_id = ? AND resume_type = 'MASTER'",
                Long.class, applicant.getApplicantId());
    }

    private Long resumeIdOf(String table, String column, String value) {
        return jdbcTemplate.queryForObject(
                "SELECT resume_id FROM " + table + " WHERE " + column + " = ?", Long.class, value);
    }

    private String statusOf(String companyName) {
        return jdbcTemplate.queryForObject(
                "SELECT employment_status FROM work_experiences WHERE company_name = ?", String.class, companyName);
    }

    private void insertLegacyEducation(Applicant applicant, String school) {
        jdbcTemplate.update("""
                INSERT INTO educations (applicant_id, degree, school_name, major, gpa, start_date, end_date, status,
                                        create_time, update_time)
                VALUES (?, 'BACHELOR', ?, '컴퓨터공학', 3.80, DATE '2018-03-01', DATE '2022-02-01', 'GRADUATED',
                        TIMESTAMP '2025-01-01 10:00:00', TIMESTAMP '2025-01-02 10:00:00')
                """, applicant.getApplicantId(), school);
    }

    private void insertLegacyExperience(Applicant applicant, String company, LocalDate endDate, String status) {
        jdbcTemplate.update("""
                INSERT INTO work_experiences (applicant_id, company_name, position, employment_type, start_date, end_date,
                                              duties, is_recognized, employment_status, create_time, update_time)
                VALUES (?, ?, '사원', 'FULL_TIME', DATE '2020-01-01', ?, '업무', TRUE, ?,
                        TIMESTAMP '2025-01-01 10:00:00', NULL)
                """, applicant.getApplicantId(), company, endDate, status);
    }

    private void insertLegacyCertificate(Applicant applicant, String name) {
        jdbcTemplate.update("""
                INSERT INTO certificates (applicant_id, certificate_name, issuer, acquisition_date, create_time, update_time)
                VALUES (?, ?, '한국산업인력공단', DATE '2023-05-01', TIMESTAMP '2025-01-01 10:00:00', NULL)
                """, applicant.getApplicantId(), name);
    }

    private void insertLegacyAward(Applicant applicant, String name) {
        jdbcTemplate.update("""
                INSERT INTO awards (applicant_id, award_name, issuer, award_date, create_time, update_time)
                VALUES (?, ?, '학교', DATE '2022-11-01', TIMESTAMP '2025-01-01 10:00:00', NULL)
                """, applicant.getApplicantId(), name);
    }

    private Applicant applicant(String email) {
        return applicantRepository.save(Applicant.builder().email(email).build());
    }

    private ApplicantJobPosting posting(Applicant applicant) {
        return postingRepository.save(ApplicantJobPosting.builder()
                .applicant(applicant).companyName("회사").positionName("백엔드").description("내용").build());
    }

    private EducationItemRequestDTO education(String school) {
        return new EducationItemRequestDTO(Degree.BACHELOR, school, "전공", null, null,
                YearMonth.of(2020, 3), null, Status.ACTIVE);
    }
}
