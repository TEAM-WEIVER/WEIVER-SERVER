package com.weiver.matching.repository;

import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.applicant.type.EmploymentType;
import com.weiver.company.domain.Company;
import com.weiver.company.type.*;
import com.weiver.jobposting.domain.JobPosting;
import com.weiver.jobposting.type.JobPostingStatus;
import com.weiver.matching.domain.MatchResult;
import com.weiver.matching.dto.request.ApplicantSearchCondition;
import com.weiver.matching.dto.response.ApplicantListResponseDTO;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
// 목록 조회가 실행하는 SQL 수를 검증하기 위해 Hibernate 통계를 켠다.
@DataJpaTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.properties.hibernate.session.events.log=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({MatchResultRepositoryTest.QueryDslTestConfig.class, MatchResultRepositoryImpl.class})
class MatchResultRepositoryTest {

    @TestConfiguration
    @EnableJpaAuditing
    static class QueryDslTestConfig {
        @Bean
        public JPAQueryFactory jpaQueryFactory(EntityManager em) {
            return new JPAQueryFactory(em);
        }
    }

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Qualifier("matchResultRepositoryImpl")
    @Autowired
    private MatchResultRepositoryCustom matchResultRepositoryCustom;

    @Autowired
    private EntityManager em;

    private JobPosting testJobPosting;
    private JobPosting otherJobPosting;

    @BeforeEach
    void setUp() {
        // 회사 세팅
        Company dummyCompany = Company.builder()
                .loginId("testCompany123")
                .password("encodedPassword")
                .companyType(CompanyType.STARTUP)
                .companyName("테스트 회사")
                .employeeNum(50)
                .companyCeoName("김대표")
                .foundedYear(LocalDate.of(2020, 1, 1))
                .avgSale(100)
                .address("경기도 안산시 상록구 한양대학로 55")
                .cultureDescription("자율적이고 수평적인 문화입니다.")
                .directionDescription("글로벌 서비스 진출을 목표로 합니다.")
                .workPace(WorkPace.FAST_EXECUTION)
                .decisionMaking(DecisionMaking.TEAM_CONSENSUS)
                .roleDefinition(RoleDefinition.CLEAR_RESPONSIBILITY)
                .operationStyle(OperationStyle.STABILITY_ORIENTED)
                .build();
        em.persist(dummyCompany);

        // 공고 세팅
        testJobPosting = JobPosting.builder()
                .company(dummyCompany)
                .title("백엔드 개발자 채용 (테스트용)")
                .jobCategory("IT/개발")
                .detailedJob("Spring Boot 백엔드 개발")
                .deadline(LocalDate.now().plusDays(10))
                .status(JobPostingStatus.ACTIVE)
                .build();
        em.persist(testJobPosting);

        // 지원자 1 세팅
        Applicant app1 = Applicant.builder()
                .publicId("pub-1")
                .name("이현우")
                .email("lee@test.com")
                .password("password123!")
                .phoneNumber("010-1234-5678")
                .build();
        em.persist(app1);

        MatchResult mr1 = MatchResult.builder()
                .jobPosting(testJobPosting)
                .applicant(app1)
                .skillScore(95f)
                .build();
        ReflectionTestUtils.setField(mr1, "createTime", LocalDateTime.now());
        em.persist(mr1);

        em.persist(CultureReport.builder().applicant(app1).culturefitStyles(CulturefitStyle.INCLUSIVE_INNOVATOR).build());
        em.persist(TechnicalSkillReport.builder().applicant(app1).skillTags(List.of("Java", "Spring Boot", "Redis")).build());

        Resume app1Master = Resume.master(app1);
        em.persist(app1Master);
        em.persist(WorkExperience.builder()
                .applicant(app1)
                .resume(app1Master)
                .companyName("A 스타트업")
                .employmentType(EmploymentType.INTERN)
                .isRecognized(false)
                .position("백엔드 주니어")
                .startDate(LocalDate.of(2022, 1, 1))
                .endDate(LocalDate.of(2023, 12, 31))
                .build());

        em.persist(WorkExperience.builder()
                .applicant(app1)
                .resume(app1Master)
                .companyName("B 중견기업")
                .position("백엔드 시니어")
                .employmentType(EmploymentType.CONTRACT)
                .isRecognized(false)
                .startDate(LocalDate.of(2024, 1, 1))
                .endDate(LocalDate.of(2025, 12, 31))
                .build());

        // 지원자 2 세팅
        Applicant app2 = Applicant.builder()
                .publicId("pub-2")
                .name("홍길동")
                .email("hong@test.com")
                .password("password123!")
                .phoneNumber("010-1111-2222")
                .build();
        em.persist(app2);

        MatchResult mr2 = MatchResult.builder()
                .jobPosting(testJobPosting)
                .applicant(app2)
                .skillScore(80f)
                .build();
        ReflectionTestUtils.setField(mr2, "createTime", LocalDateTime.now().minusDays(1));
        em.persist(mr2);

        em.persist(CultureReport.builder().applicant(app2).culturefitStyles(CulturefitStyle.STRATEGIC_GUARDIAN).build());
        em.persist(TechnicalSkillReport.builder().applicant(app2).skillTags(List.of("React", "TypeScript")).build());

        // 지원자 3 세팅
        otherJobPosting = JobPosting.builder()
                .company(dummyCompany)
                .title("프론트엔드 개발자 채용 (노이즈 데이터)")
                .jobCategory("IT/개발")
                .detailedJob("React 프론트엔드 개발")
                .deadline(LocalDate.now().plusDays(5))
                .status(JobPostingStatus.ACTIVE)
                .build();
        em.persist(otherJobPosting);

        Applicant app3 = Applicant.builder()
                .publicId("pub-3")
                .name("김철수")
                .email("kim@test.com")
                .password("password123!")
                .phoneNumber("010-3333-4444")
                .build();
        em.persist(app3);

        MatchResult mr3 = MatchResult.builder()
                .jobPosting(otherJobPosting)
                .applicant(app3)
                .skillScore(90f)
                .build();
        ReflectionTestUtils.setField(mr3, "createTime", LocalDateTime.now());
        em.persist(mr3);

        em.flush();
        em.clear();
    }

    @Test
    @DisplayName("조건 없음: 해당 공고의 모든 지원자가 점수 내림차순으로 조회된다.")
    void searchApplicants_NoCondition_ReturnsAllForJd() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .build();
        Pageable pageable = PageRequest.of(0, 10);

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, pageable);

        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent().get(0).applicantName()).isEqualTo("이현우");
    }

    @Test
    @DisplayName("엣지케이스(이름/점수): 키워드 부분 일치와 최소 점수 필터링이 정상 동작한다.")
    void searchApplicants_WithKeywordAndMinScore() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .keyword("현우")
                .skillScoreMin(90)
                .build();
        Pageable pageable = PageRequest.of(0, 10);

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, pageable);

        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getContent().get(0).applicantName()).isEqualTo("이현우");
    }

    @Test
    @DisplayName("엣지케이스(JSONB): 기술 스택 다중 선택 시 AND 조건으로 모두 포함된 지원자만 조회된다.")
    void searchApplicants_WithTechStacks_AND_Condition() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .techStacks(List.of("Java", "Spring Boot"))
                .build();
        Pageable pageable = PageRequest.of(0, 10);

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, pageable);

        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getContent().get(0).applicantName()).isEqualTo("이현우");
    }

    @Test
    @DisplayName("엣지케이스(서브쿼리): 경력이 2개면 가장 최신 직무를, 경력이 없으면 null을 반환한다.")
    void searchApplicants_SubQuery_LatestPosition() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .build();
        Pageable pageable = PageRequest.of(0, 10);

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, pageable);

        List<ApplicantListResponseDTO> content = result.getContent();

        String position1 = content.get(0).position();
        assertThat(position1).isEqualTo("백엔드 시니어");

        String position2 = content.get(1).position();
        assertThat(position2).isNull();
    }

    @Test
    @DisplayName("최근 직무 서브쿼리는 마스터 이력서 경력만 본다: 더 나중에 저장된 공고별 이력서 경력은 무시한다.")
    void searchApplicants_SubQuery_UsesMasterResumeOnly() {
        // given: 지원자 1(pub-1)에게 공고별 이력서와 그 경력을 마스터 경력보다 나중(더 큰 ID)에 저장한다.
        Applicant app1 = em.createQuery("select a from Applicant a where a.publicId = 'pub-1'", Applicant.class)
                .getSingleResult();
        ApplicantJobPosting posting = ApplicantJobPosting.builder()
                .applicant(app1).companyName("지원 회사").positionName("지원 직무").description("내용").build();
        em.persist(posting);
        Resume application = Resume.application(app1, posting);
        em.persist(application);
        em.persist(WorkExperience.builder()
                .applicant(app1)
                .resume(application)
                .companyName("공고별 회사")
                .position("공고별 직무")
                .employmentType(EmploymentType.FULL_TIME)
                .isRecognized(true)
                .startDate(LocalDate.of(2025, 1, 1))
                .build());
        // 마스터 없이 공고별 이력서 경력만 있는 지원자 2(pub-2)
        Applicant app2 = em.createQuery("select a from Applicant a where a.publicId = 'pub-2'", Applicant.class)
                .getSingleResult();
        ApplicantJobPosting posting2 = ApplicantJobPosting.builder()
                .applicant(app2).companyName("지원 회사").positionName("지원 직무").description("내용").build();
        em.persist(posting2);
        Resume application2 = Resume.application(app2, posting2);
        em.persist(application2);
        em.persist(WorkExperience.builder()
                .applicant(app2)
                .resume(application2)
                .companyName("공고별 회사")
                .position("공고별 직무")
                .employmentType(EmploymentType.FULL_TIME)
                .isRecognized(true)
                .startDate(LocalDate.of(2025, 1, 1))
                .build());
        em.flush();
        em.clear();

        // when
        List<ApplicantListResponseDTO> content = matchResultRepositoryCustom.searchApplicants(
                ApplicantSearchCondition.builder().jdId(testJobPosting.getJdId()).build(), PageRequest.of(0, 10))
                .getContent();

        // then
        assertThat(content.get(0).position()).isEqualTo("백엔드 시니어");
        assertThat(content.get(1).position()).isNull();
    }

    @Test
    @DisplayName("엣지케이스(Enum): 잘못된 CultureStyle 문자열이 들어오면 무시하고 전체를 반환한다.")
    void searchApplicants_InvalidCultureStyle_Ignored() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .cultureStyle("UNKNOWN_STYLE")
                .build();
        Pageable pageable = PageRequest.of(0, 10);

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, pageable);

        assertThat(result.getTotalElements()).isEqualTo(2);
    }

    @Test
    @DisplayName("프로젝션: 엔티티 대신 컬럼만 조회해도 응답 필드가 모두 채워진다.")
    void searchApplicants_Projection_MapsAllFields() {
        JobPosting mappingJobPosting = persistJobPosting("프로젝션 매핑 검증 공고");
        Applicant mapped = Applicant.builder()
                .publicId("pub-map")
                .name("박매핑")
                .email("map@test.com")
                .password("password123!")
                .phoneNumber("010-5555-6666")
                .photoUrl("https://cdn.example.com/profile/map.png")
                .build();
        em.persist(mapped);
        em.persist(MatchResult.builder().jobPosting(mappingJobPosting).applicant(mapped).skillScore(77.5f).build());
        em.persist(CultureReport.builder()
                .applicant(mapped)
                .culturefitStyles(CulturefitStyle.STRATEGIC_GUARDIAN)
                .culturefitTag(List.of("팀워크", "리더십"))
                .build());
        em.persist(TechnicalSkillReport.builder().applicant(mapped).skillTags(List.of("Kotlin", "Kafka")).build());
        Resume mappedMaster = Resume.master(mapped);
        em.persist(mappedMaster);
        em.persist(WorkExperience.builder()
                .applicant(mapped)
                .resume(mappedMaster)
                .companyName("C 기업")
                .position("데이터 엔지니어")
                .employmentType(EmploymentType.CONTRACT)
                .isRecognized(false)
                .startDate(LocalDate.of(2023, 1, 1))
                .endDate(LocalDate.of(2024, 12, 31))
                .build());
        em.flush();
        em.clear();

        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(mappingJobPosting.getJdId())
                .build();

        List<ApplicantListResponseDTO> content =
                matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(0, 10)).getContent();

        assertThat(content).containsExactly(new ApplicantListResponseDTO(
                "pub-map",
                "https://cdn.example.com/profile/map.png",
                "박매핑",
                "데이터 엔지니어",
                77.5f,
                CulturefitStyle.STRATEGIC_GUARDIAN.getDescription(),
                List.of("팀워크", "리더십"),
                List.of("Kotlin", "Kafka")
        ));
    }

    @Test
    @DisplayName("프로젝션: 지원자 컬럼을 목록 쿼리 조인에서 함께 가져와 지원자 IN 조회가 추가로 나가지 않는다.")
    void searchApplicants_Projection_NoExtraApplicantQuery() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .build();
        Statistics statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        // 첫 페이지 결과(2건)가 size(10)보다 적어 count 쿼리는 생략되므로, 목록 쿼리 1개만 실행되어야 한다.
        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(0, 10));

        assertThat(result.getContent()).extracting(ApplicantListResponseDTO::publicId).containsExactly("pub-1", "pub-2");
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
        assertThat(statistics.getEntityLoadCount()).isZero();
    }

    @Test
    @DisplayName("정렬: 점수와 생성 시각이 같으면 match_id 내림차순으로 정렬되어 페이지 사이에 중복·누락이 없다.")
    void searchApplicants_TieBreakByMatchId() {
        JobPosting tieJobPosting = persistJobPosting("정렬 동점 검증 공고");
        persistMatchedApplicant(tieJobPosting, "tie-1", "동점일", 70f);
        persistMatchedApplicant(tieJobPosting, "tie-2", "동점이", 70f);
        persistMatchedApplicant(tieJobPosting, "tie-3", "동점삼", 70f);
        em.flush();
        // 감사(auditing)가 create_time을 덮어쓰므로 저장 후 같은 값으로 맞춘다.
        int updated = em.createNativeQuery("update match_results set create_time = :createTime where jd_id = :jdId")
                .setParameter("createTime", LocalDateTime.of(2026, 1, 1, 0, 0))
                .setParameter("jdId", tieJobPosting.getJdId())
                .executeUpdate();
        em.clear();
        // 전제(점수·생성 시각 모두 동점)가 깨지면 createTime만으로도 순서가 맞아 테스트가 무의미해진다.
        assertThat(updated).isEqualTo(3);

        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(tieJobPosting.getJdId())
                .build();

        List<String> all = matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(0, 10))
                .getContent().stream().map(ApplicantListResponseDTO::publicId).toList();
        List<String> firstPage = matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(0, 2))
                .getContent().stream().map(ApplicantListResponseDTO::publicId).toList();
        List<String> secondPage = matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(1, 2))
                .getContent().stream().map(ApplicantListResponseDTO::publicId).toList();

        assertThat(all).containsExactly("tie-3", "tie-2", "tie-1");
        assertThat(firstPage).containsExactly("tie-3", "tie-2");
        assertThat(secondPage).containsExactly("tie-1");
    }

    @Test
    @DisplayName("기술 스택: 대소문자만 다른 검색어로도 저장된 태그를 찾는다.")
    void searchApplicants_TechStacks_CaseInsensitive() {
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .techStacks(List.of("java", "SPRING BOOT"))
                .build();

        Page<ApplicantListResponseDTO> result = matchResultRepositoryCustom.searchApplicants(condition, PageRequest.of(0, 10));

        assertThat(result.getContent()).extracting(ApplicantListResponseDTO::publicId).containsExactly("pub-1");
    }

    @Test
    @DisplayName("기술 스택: 검색어의 %, _는 LIKE 와일드카드로 동작하지 않는다.")
    void searchApplicants_TechStacks_EscapesLikeWildcards() {
        ApplicantSearchCondition percent = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .techStacks(List.of("%"))
                .build();
        ApplicantSearchCondition underscore = ApplicantSearchCondition.builder()
                .jdId(testJobPosting.getJdId())
                .techStacks(List.of("Jav_"))
                .build();

        assertThat(matchResultRepositoryCustom.searchApplicants(percent, PageRequest.of(0, 10)).getContent()).isEmpty();
        assertThat(matchResultRepositoryCustom.searchApplicants(underscore, PageRequest.of(0, 10)).getContent()).isEmpty();
    }

    @Test
    @DisplayName("기술 스택: jsonb 문자열 표기로 바뀌는 \\, \"와 LIKE 이스케이프 문자 !가 든 태그도 대소문자 구분 없이 정확히 찾는다.")
    void searchApplicants_TechStacks_JsonAndEscapeCharacters() {
        JobPosting escapeJobPosting = persistJobPosting("이스케이프 검증 공고");
        Applicant special = Applicant.builder()
                .publicId("pub-esc")
                .name("특수문자")
                .email("esc@test.com")
                .password("password123!")
                .phoneNumber("010-7777-8888")
                .build();
        em.persist(special);
        em.persist(MatchResult.builder().jobPosting(escapeJobPosting).applicant(special).skillScore(60f).build());
        em.persist(CultureReport.builder().applicant(special).culturefitStyles(CulturefitStyle.INCLUSIVE_INNOVATOR).build());
        em.persist(TechnicalSkillReport.builder().applicant(special).skillTags(List.of("C\\", "a\"b", "x!y")).build());
        em.flush();
        em.clear();

        for (String stack : List.of("c\\", "A\"B", "X!Y")) {
            ApplicantSearchCondition found = ApplicantSearchCondition.builder()
                    .jdId(escapeJobPosting.getJdId())
                    .techStacks(List.of(stack))
                    .build();
            assertThat(matchResultRepositoryCustom.searchApplicants(found, PageRequest.of(0, 10)).getContent())
                    .as("검색어 %s", stack)
                    .extracting(ApplicantListResponseDTO::publicId)
                    .containsExactly("pub-esc");
        }

        // 요소 경계(따옴표)를 넘거나 일부만 같은 값은 찾지 않는다.
        for (String stack : List.of("C", "a", "x!", "!y", "b\", \"x")) {
            ApplicantSearchCondition notFound = ApplicantSearchCondition.builder()
                    .jdId(escapeJobPosting.getJdId())
                    .techStacks(List.of(stack))
                    .build();
            assertThat(matchResultRepositoryCustom.searchApplicants(notFound, PageRequest.of(0, 10)).getContent())
                    .as("검색어 %s", stack)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("인덱스: 최근 직무 서브쿼리가 work_experiences (applicant_id, experience_id) 인덱스를 쓸 수 있다.")
    void workExperienceIndex_UsableByLatestPositionSubQuery() {
        String indexDef = (String) em.createNativeQuery(
                        "select indexdef from pg_indexes " +
                                "where tablename = 'work_experiences' " +
                                "and indexname = 'idx_work_experiences_applicant_experience'")
                .getSingleResult();
        assertThat(indexDef).contains("(applicant_id, experience_id)");

        // 테스트 데이터가 적어 플래너가 seq scan을 고르므로, 인덱스를 쓸 수 있는지만 확인하려고 seq scan을 끈다.
        em.createNativeQuery("select set_config('enable_seqscan', 'off', true)").getSingleResult();
        // searchApplicants가 만드는 것과 같은 상관 서브쿼리 형태(지원자 행마다 마스터 이력서의 최근 직무 조회)로 확인한다.
        // Hibernate가 생성하는 SQL과 같게 두 단계 모두 resumes 조인 + MASTER 조건을 둔다.
        @SuppressWarnings("unchecked")
        List<String> plan = em.createNativeQuery(
                        "explain select a.applicant_id, (" +
                                "select we.position from work_experiences we " +
                                "join resumes r1 on r1.resume_id = we.resume_id " +
                                "where we.applicant_id = a.applicant_id and r1.resume_type = 'MASTER' " +
                                "and we.experience_id = (" +
                                "select max(ws.experience_id) from work_experiences ws " +
                                "join resumes r2 on r2.resume_id = ws.resume_id " +
                                "where ws.applicant_id = a.applicant_id and r2.resume_type = 'MASTER')) " +
                                "from applicants a")
                .getResultList();

        assertThat(String.join("\n", plan)).contains("idx_work_experiences_applicant_experience");
    }

    private JobPosting persistJobPosting(String title) {
        JobPosting jobPosting = JobPosting.builder()
                .company(testJobPosting.getCompany())
                .title(title)
                .jobCategory("IT/개발")
                .detailedJob("Spring Boot 백엔드 개발")
                .deadline(LocalDate.now().plusDays(10))
                .status(JobPostingStatus.ACTIVE)
                .build();
        em.persist(jobPosting);
        return jobPosting;
    }

    private void persistMatchedApplicant(JobPosting jobPosting, String publicId, String name, float skillScore) {
        Applicant matched = Applicant.builder()
                .publicId(publicId)
                .name(name)
                .email(publicId + "@test.com")
                .password("password123!")
                .phoneNumber("010-0000-0000")
                .build();
        em.persist(matched);
        em.persist(MatchResult.builder().jobPosting(jobPosting).applicant(matched).skillScore(skillScore).build());
        em.persist(CultureReport.builder().applicant(matched).culturefitStyles(CulturefitStyle.INCLUSIVE_INNOVATOR).build());
        em.persist(TechnicalSkillReport.builder().applicant(matched).skillTags(List.of("Java")).build());
    }
}