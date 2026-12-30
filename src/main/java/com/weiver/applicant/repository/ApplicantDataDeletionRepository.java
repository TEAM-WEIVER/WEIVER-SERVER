package com.weiver.applicant.repository;

import com.weiver.analysis.domain.CultureReport;
import com.weiver.analysis.domain.DetailAnalysisReport;
import com.weiver.analysis.domain.TechnicalSkillReport;
import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.ApplicantAgreement;
import com.weiver.applicant.domain.ApplicantAnalysisSubmission;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Education;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.auth.domain.ApplicantKakaoAccount;
import com.weiver.essay.domain.ApplicantJobPostingEssay;
import com.weiver.essay.domain.EssayAnswer;
import com.weiver.inquiry.domain.Inquiry;
import com.weiver.interview.domain.InterviewErrorReport;
import com.weiver.interview.domain.InterviewSession;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import com.weiver.jobposting.domain.PostingAnalysisAttempt;
import com.weiver.jobposting.domain.PostingDocumentAnalysis;
import com.weiver.jobposting.domain.PostingDocumentSubmission;
import com.weiver.jobposting.domain.PostingJdAnalysis;
import com.weiver.matching.domain.MatchResult;
import com.weiver.portfolio.domain.ApplicationPortfolio;
import com.weiver.portfolio.domain.Portfolio;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 탈퇴한 지원자의 데이터를 여러 컨텍스트에 걸쳐 지우는 쿼리 모음. {@code ApplicantDataDeletionService}만 쓴다. */
@Repository
@RequiredArgsConstructor
public class ApplicantDataDeletionRepository {

    private static final String OWNED = "e.applicant = :applicant";
    private static final String OWNED_POSTINGS =
            "(SELECT p.jobPostingId FROM ApplicantJobPosting p WHERE p.applicant = :applicant)";
    private static final String OWNED_SESSIONS =
            "(SELECT s.interviewId FROM InterviewSession s WHERE s.applicant = :applicant)";

    private record Deletion(Class<?> entity, String condition) {
    }

    /** 외래 키에 걸리지 않도록 하위 데이터부터 지우는 순서다. 지원자를 참조하는 엔티티를 만들면 여기에 추가한다. */
    private static final List<Deletion> DELETIONS = List.of(
            new Deletion(PostingAnalysisAttempt.class, "e.postingId IN " + OWNED_POSTINGS),
            new Deletion(PostingDocumentAnalysis.class, "e.jobPosting.jobPostingId IN " + OWNED_POSTINGS),
            new Deletion(PostingDocumentSubmission.class, "e.jobPosting.jobPostingId IN " + OWNED_POSTINGS),
            new Deletion(PostingJdAnalysis.class, "e.posting.jobPostingId IN " + OWNED_POSTINGS),
            new Deletion(ApplicationPortfolio.class, "e.jobPosting.jobPostingId IN " + OWNED_POSTINGS),
            new Deletion(ApplicantJobPostingEssay.class, "e.jobPosting.jobPostingId IN " + OWNED_POSTINGS),
            new Deletion(InterviewErrorReport.class, "e.interviewSession.interviewId IN " + OWNED_SESSIONS),
            new Deletion(DetailAnalysisReport.class, OWNED),
            new Deletion(InterviewSession.class, OWNED),
            new Deletion(Education.class, OWNED),
            new Deletion(WorkExperience.class, OWNED),
            new Deletion(Certificate.class, OWNED),
            new Deletion(Award.class, OWNED),
            new Deletion(Resume.class, OWNED),
            new Deletion(ApplicantJobPosting.class, OWNED),
            new Deletion(ApplicantAnalysisSubmission.class, OWNED),
            new Deletion(EssayAnswer.class, OWNED),
            new Deletion(Portfolio.class, OWNED),
            new Deletion(TechnicalSkillReport.class, OWNED),
            new Deletion(CultureReport.class, OWNED),
            new Deletion(MatchResult.class, OWNED),
            new Deletion(Inquiry.class, OWNED),
            new Deletion(ApplicantAgreement.class, OWNED),
            new Deletion(ApplicantKakaoAccount.class, OWNED),
            new Deletion(Applicant.class, "e = :applicant")
    );

    private final EntityManager entityManager;

    /** 숨긴 공고까지 모두 잠근다. 서류 제출과 포트폴리오 교체도 공고 행을 잠그므로, 겹치면 한쪽이 끝난 뒤에 진행한다. */
    public void lockPostings(Applicant applicant) {
        entityManager.createQuery("SELECT p FROM ApplicantJobPosting p WHERE p.applicant = :applicant "
                        + "ORDER BY p.jobPostingId", ApplicantJobPosting.class)
                .setParameter("applicant", applicant)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
    }

    public List<String> findPortfolioUrls(Applicant applicant) {
        return find("SELECT p.fileKey FROM Portfolio p WHERE p.applicant = :applicant", String.class, applicant);
    }

    public List<String> findApplicationPortfolioUrls(Applicant applicant) {
        return find("SELECT p.fileKey FROM ApplicationPortfolio p WHERE p.jobPosting.applicant = :applicant",
                String.class, applicant);
    }

    /** 서류 제출본이 가리키는 PDF의 객체 키. URL이 아니다. */
    public List<String> findSubmittedPortfolioKeys(Applicant applicant) {
        return find("SELECT s.portfolioFileKey FROM PostingDocumentSubmission s WHERE s.jobPosting.applicant = :applicant",
                String.class, applicant);
    }

    public List<ApplicantAnalysisSubmission> findAnalysisSubmissions(Applicant applicant) {
        return find("SELECT s FROM ApplicantAnalysisSubmission s WHERE s.applicant = :applicant",
                ApplicantAnalysisSubmission.class, applicant);
    }

    public List<InterviewSession> findInterviewSessions(Applicant applicant) {
        return find("SELECT s FROM InterviewSession s WHERE s.applicant = :applicant", InterviewSession.class, applicant);
    }

    /**
     * 지원자 행까지 모두 지우고 테이블별 삭제 건수를 돌려준다.
     *
     * <p>벌크 삭제는 영속성 컨텍스트를 거치지 않는다. 먼저 밀린 변경을 반영하고 끝나면 비워, 이미 지운 행을
     * 커밋할 때 다시 UPDATE하지 않게 한다. 호출한 뒤 {@code applicant}는 준영속 상태다.
     */
    public Map<String, Integer> deleteAll(Applicant applicant) {
        entityManager.flush();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Deletion deletion : DELETIONS) {
            int count = entityManager.createQuery("DELETE FROM " + deletion.entity().getSimpleName() + " e WHERE "
                            + deletion.condition())
                    .setParameter("applicant", applicant)
                    .executeUpdate();
            counts.put(deletion.entity().getAnnotation(Table.class).name(), count);
        }
        entityManager.clear();
        return counts;
    }

    private <T> List<T> find(String query, Class<T> type, Applicant applicant) {
        return entityManager.createQuery(query, type).setParameter("applicant", applicant).getResultList();
    }
}
