package com.weiver.matching.repository;

import com.querydsl.core.Tuple;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.StringExpression;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import com.weiver.analysis.type.CulturefitStyle;
import com.weiver.applicant.domain.QWorkExperience;
import com.weiver.applicant.type.ResumeType;
import com.weiver.matching.domain.MatchResult;
import com.weiver.matching.dto.request.ApplicantSearchCondition;
import com.weiver.matching.dto.response.ApplicantListResponseDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Optional;

import static com.weiver.matching.domain.QMatchResult.matchResult;
import static com.weiver.applicant.domain.QApplicant.applicant;
import static com.weiver.analysis.domain.QCultureReport.cultureReport;
import static com.weiver.analysis.domain.QTechnicalSkillReport.technicalSkillReport;
import static com.weiver.applicant.domain.QWorkExperience.workExperience;

@Repository
@RequiredArgsConstructor
public class MatchResultRepositoryImpl implements MatchResultRepositoryCustom {

    private static final String LIKE_ESCAPE = "!";

    private final JPAQueryFactory queryFactory;

    @Override
    public Page<ApplicantListResponseDTO> searchApplicants(ApplicantSearchCondition condition, Pageable pageable) {


        QWorkExperience weSub = new QWorkExperience("weSub");

        // 최근 직무는 마스터 이력서 경력만 본다(공고별 이력서 경력은 제외). 두 단계 모두 마스터로 제한한다.
        StringExpression recentPositionSubQuery = Expressions.asString(
                JPAExpressions.select(workExperience.position)
                        .from(workExperience)
                        .where(
                                workExperience.applicant.eq(applicant),
                                workExperience.resume.resumeType.eq(ResumeType.MASTER),
                                workExperience.experienceId.eq(
                                        JPAExpressions.select(weSub.experienceId.max())
                                                .from(weSub)
                                                .where(
                                                        weSub.applicant.eq(applicant),
                                                        weSub.resume.resumeType.eq(ResumeType.MASTER)
                                                )
                                )
                        )
        );

        // 엔티티 대신 응답에 필요한 컬럼만 조회한다. 지원자 컬럼도 기존 조인에서 함께 가져와 별도 IN 조회를 없앤다.
        List<Tuple> content = queryFactory
                .select(
                        applicant.publicId,
                        applicant.photoUrl,
                        applicant.name,
                        recentPositionSubQuery,
                        matchResult.skillScore,
                        cultureReport.culturefitStyles,
                        cultureReport.culturefitTag,
                        technicalSkillReport.skillTags
                )
                .from(matchResult)
                .join(matchResult.applicant, applicant)

                .join(cultureReport).on(cultureReport.applicant.eq(applicant))
                .join(technicalSkillReport).on(technicalSkillReport.applicant.eq(applicant))

                .where(
                        matchResult.jobPosting.jdId.eq(condition.jdId()),
                        keywordContains(condition.keyword()),
                        skillScoreGoe(condition.skillScoreMin()),
                        cultureStyleEq(condition.cultureStyle()),
                        techStacksContain(condition.techStacks())
                )
                .offset(pageable.getOffset())
                .limit(pageable.getPageSize())
                // 점수·생성 시각이 같아도 offset 페이징 순서가 흔들리지 않도록 유일 키(match_id)로 끝낸다.
                .orderBy(matchResult.skillScore.desc(), matchResult.createTime.desc(), matchResult.matchId.desc())
                .fetch();

        // Tuple/Q타입 매핑은 리포지토리 커스텀 계층 안에서만 처리하고, 서비스에는 응답 DTO만 노출한다.
        List<ApplicantListResponseDTO> responseContent = content.stream()
                .map(tuple -> ApplicantListResponseDTO.of(
                        tuple.get(applicant.publicId),
                        tuple.get(applicant.photoUrl),
                        tuple.get(applicant.name),
                        tuple.get(recentPositionSubQuery),
                        tuple.get(matchResult.skillScore),
                        tuple.get(cultureReport.culturefitStyles),
                        tuple.get(cultureReport.culturefitTag),
                        tuple.get(technicalSkillReport.skillTags)
                ))
                .toList();

        JPAQuery<Long> countQuery = queryFactory
                .select(matchResult.count())
                .from(matchResult)
                .join(matchResult.applicant, applicant)
                .join(cultureReport).on(cultureReport.applicant.eq(applicant))
                .join(technicalSkillReport).on(technicalSkillReport.applicant.eq(applicant))
                .where(
                        matchResult.jobPosting.jdId.eq(condition.jdId()),
                        keywordContains(condition.keyword()),
                        skillScoreGoe(condition.skillScoreMin()),
                        cultureStyleEq(condition.cultureStyle()),
                        techStacksContain(condition.techStacks())
                );

        return PageableExecutionUtils.getPage(responseContent, pageable, countQuery::fetchOne);
    }

    @Override
    public Optional<MatchResult> findMatchResultForContact(Long jdId, String applicantId, String companyId) {
        MatchResult result = queryFactory
                .selectFrom(matchResult)
                .where(
                        matchResult.jobPosting.jdId.eq(jdId),
                        matchResult.applicant.publicId.eq(applicantId),
                        matchResult.jobPosting.company.publicId.eq(companyId)
                )
                .fetchOne();

        return Optional.ofNullable(result);
    }

  
    /**
     * 동적 쿼리 메소드들 - 검색 조건이 없는 경우 null 반환하여 where 절에서 무시되도록 처리
     * */

    private BooleanExpression keywordContains(String keyword) {
        return StringUtils.hasText(keyword) ? applicant.name.contains(keyword) : null;
    }

    private BooleanExpression skillScoreGoe(Integer minScore) {
        return minScore != null ? matchResult.skillScore.goe(minScore) : null;
    }

    private BooleanExpression cultureStyleEq(String style) {
        if (!StringUtils.hasText(style)) return null;
        try {
            return cultureReport.culturefitStyles.eq(CulturefitStyle.valueOf(style));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private BooleanExpression techStacksContain(List<String> techStacks) {
        if (techStacks == null || techStacks.isEmpty()) return null;

        BooleanExpression expression = null;
        for (String stack : techStacks) {
            // JSONB 배열을 문자열로 바꿔 요소("...")를 대소문자 구분 없이 찾는다.
            // 소문자 변환은 양쪽 모두 DB의 lower()로 해서 Java와 DB의 대소문자 규칙 차이를 없앤다.
            BooleanExpression likeExpression = Expressions.booleanTemplate(
                    "lower(CAST({0} AS string)) like lower({1}) escape '" + LIKE_ESCAPE + "'",
                    technicalSkillReport.skillTags, "%\"" + toJsonElementLikeLiteral(stack) + "\"%");
            expression = (expression == null) ? likeExpression : expression.and(likeExpression);
        }
        return expression;
    }

    /**
     * 검색어를 jsonb 문자열 표기(\ → \\, " → \")에 맞춘 뒤
     * LIKE 특수문자(%, _)가 와일드카드로 동작하지 않게 이스케이프한다.
     */
    private static String toJsonElementLikeLiteral(String stack) {
        String jsonText = stack
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
        return jsonText
                .replace(LIKE_ESCAPE, LIKE_ESCAPE + LIKE_ESCAPE)
                .replace("%", LIKE_ESCAPE + "%")
                .replace("_", LIKE_ESCAPE + "_");
    }
}