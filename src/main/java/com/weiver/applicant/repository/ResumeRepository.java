package com.weiver.applicant.repository;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.type.ResumeType;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface ResumeRepository extends JpaRepository<Resume, Long> {

    /** MASTER는 유일 제약으로 구직자당 1벌이다. APPLICATION 조회에는 쓰지 않는다. */
    Optional<Resume> findByApplicantAndResumeType(Applicant applicant, ResumeType resumeType);

    /**
     * 마스터를 바꾸거나 복사할 때 쓴다. 마스터 행을 잠가 항목 쓰기와 '해당 없음'·작성 완료 저장을 직렬화한다(#276).
     * 잠금 뒤의 값을 읽도록 그 트랜잭션에서 마스터를 처음 읽는 조회여야 한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select r from Resume r
            where r.applicant = :applicant and r.resumeType = com.weiver.applicant.type.ResumeType.MASTER
            """)
    Optional<Resume> findMasterForUpdate(@Param("applicant") Applicant applicant);

    Optional<Resume> findByJobPosting(ApplicantJobPosting jobPosting);

    boolean existsByJobPosting(ApplicantJobPosting jobPosting);

    /**
     * 마스터 지연 생성용. 이미 있으면(동시 생성 포함) 유일 제약 충돌을 DO NOTHING으로 흡수해 트랜잭션을 깨지 않는다.
     * 다른 트랜잭션이 같은 행을 넣는 중이면 그 트랜잭션이 끝날 때까지 기다린다. 넣은 행 수(0 또는 1)를 돌려준다.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO resumes (applicant_id, resume_type, job_posting_id, master_flag, create_time, update_time)
            VALUES (:applicantId, 'MASTER', NULL, TRUE, :now, :now)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertMasterIfAbsent(@Param("applicantId") Long applicantId, @Param("now") LocalDateTime now);
}
