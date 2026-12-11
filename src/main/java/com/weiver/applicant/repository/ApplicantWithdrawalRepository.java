package com.weiver.applicant.repository;

import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAgreement;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.essay.domain.EssayAnswer;
import com.weiver.inquiry.domain.Inquiry;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.matching.domain.MatchResult;
import com.weiver.portfolio.domain.Portfolio;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class ApplicantWithdrawalRepository {

    private static final List<Class<?>> APPLICANT_RECORDS = List.of(
            MatchResult.class, InterviewSession.class, CultureReport.class, TechnicalSkillReport.class,
            ApplicantAnalysisSubmission.class, Portfolio.class, EssayAnswer.class, Education.class,
            Award.class, Certificate.class, WorkExperience.class, Inquiry.class, ApplicantAgreement.class
    );

    private final EntityManager entityManager;

    public List<String> findPortfolioFileUrls(Applicant applicant) {
        return entityManager.createQuery("""
                select p.fileKey from Portfolio p
                where p.applicant = :applicant and p.fileKey is not null
                """, String.class)
                .setParameter("applicant", applicant)
                .getResultList();
    }

    public List<InterviewSession> findInterviewSessions(Applicant applicant) {
        return entityManager.createQuery("""
                select s from InterviewSession s where s.applicant = :applicant
                """, InterviewSession.class)
                .setParameter("applicant", applicant)
                .getResultList();
    }

    public List<ApplicantAnalysisSubmission> findAnalysisSubmissions(Applicant applicant) {
        return entityManager.createQuery("""
                select s from ApplicantAnalysisSubmission s where s.applicant = :applicant
                """, ApplicantAnalysisSubmission.class)
                .setParameter("applicant", applicant)
                .getResultList();
    }

    public void deleteApplicantAndRelatedData(Applicant applicant) {
        // 먼저 호출자가 삭제한 카카오 연결을 DB에 반영한다.
        entityManager.flush();
        deleteRelatedData("""
                delete from Notification n where n.matchResult in
                    (select m from MatchResult m where m.applicant = :applicant)
                """, applicant);
        deleteRelatedData("""
                delete from InterviewErrorReport r where r.interviewSession in
                    (select s from InterviewSession s where s.applicant = :applicant)
                """, applicant);
        deleteRelatedData("""
                delete from DetailAnalysisReport r where r.applicant = :applicant or r.interviewSession in
                    (select s from InterviewSession s where s.applicant = :applicant)
                """, applicant);

        for (Class<?> record : APPLICANT_RECORDS) {
            deleteRelatedData("delete from " + record.getSimpleName() + " r where r.applicant = :applicant", applicant);
        }

        // 일괄 삭제한 자식이 영속성 컨텍스트에 있을 수 있어 부모도 일괄 삭제한다.
        deleteRelatedData("delete from Applicant a where a = :applicant", applicant);
        entityManager.clear();
    }

    private void deleteRelatedData(String query, Applicant applicant) {
        entityManager.createQuery(query).setParameter("applicant", applicant).executeUpdate();
    }
}
