package com.weiver.applicant.repository;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.dto.request.item.EducationItemRequestDTO;
import com.weiver.applicant.type.Degree;
import com.weiver.applicant.type.Status;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #276 배포 전 SQL 파일(docs/sql/applicant-276-resume-contract.sql)을 구버전 스키마에 실행해 검증한다. */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(ResumeContractSqlTest.TestConfig.class)
class ResumeContractSqlTest {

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
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private EducationRepository educationRepository;

    @Test
    @DisplayName("구버전 스키마에 두 번 실행해도 기존 행을 보존하고, 졸업예정 저장과 새 컬럼 기본값 false가 동작한다")
    void contractSql_UpgradesOldSchemaAndIsRepeatable() throws Exception {
        // given: 구버전 스키마로 되돌린다(졸업예정 없는 제약, 새 컬럼 없음)
        String sql = Files.readString(Path.of("docs/sql/applicant-276-resume-contract.sql"));
        Applicant applicant = applicantRepository.save(Applicant.builder().email("contract-sql@weiver.com").build());
        Resume master = resumeRepository.save(Resume.master(applicant));
        educationRepository.save(Education.create(master, education("기존 대학", Status.GRADUATION_POSTPONED)));
        jdbcTemplate.execute("""
                ALTER TABLE educations DROP CONSTRAINT educations_status_check;
                ALTER TABLE educations ADD CONSTRAINT educations_status_check
                    CHECK (status IN ('GRADUATED', 'LEAVE_OF_ABSENCE', 'GRADUATION_POSTPONED', 'ACTIVE'));
                ALTER TABLE resumes DROP COLUMN no_career_history, DROP COLUMN no_certificate_history,
                    DROP COLUMN no_award_history, DROP COLUMN completed;
                """);
        assertThatThrownBy(() -> educationRepository.save(
                Education.create(master, education("실패할 대학", Status.GRADUATION_EXPECTED))))
                .isInstanceOf(DataIntegrityViolationException.class);

        // when: 운영용 파일을 두 번 실행한다
        jdbcTemplate.execute(sql);
        jdbcTemplate.execute(sql);

        // then
        educationRepository.save(Education.create(master, education("졸업예정 대학", Status.GRADUATION_EXPECTED)));
        assertThat(educationRepository.findAllByResumeOrderByEducationIdAsc(master)).extracting(Education::getStatus)
                .containsExactly(Status.GRADUATION_POSTPONED, Status.GRADUATION_EXPECTED);
        Resume migrated = resumeRepository.findById(master.getResumeId()).orElseThrow();
        assertThat(migrated.isNoCareerHistory()).isFalse();
        assertThat(migrated.isNoCertificateHistory()).isFalse();
        assertThat(migrated.isNoAwardHistory()).isFalse();
        assertThat(migrated.isCompleted()).isFalse();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_name = 'resumes' AND data_type = 'boolean' AND is_nullable = 'NO' AND column_default = 'false'
                  AND column_name IN ('no_career_history', 'no_certificate_history', 'no_award_history', 'completed')
                """, Long.class)).isEqualTo(4L);
    }

    @Test
    @DisplayName("SQL의 상태 값 목록은 Status enum과 같다")
    void contractSql_AllowsEveryStatus() throws Exception {
        String sql = Files.readString(Path.of("docs/sql/applicant-276-resume-contract.sql"));

        for (Status status : Status.values()) {
            assertThat(sql).contains("'" + status.name() + "'");
        }
    }

    private EducationItemRequestDTO education(String school, Status status) {
        return new EducationItemRequestDTO(Degree.BACHELOR, school, "컴공", null, null,
                YearMonth.of(2022, 3), YearMonth.of(2027, 2), status);
    }
}
