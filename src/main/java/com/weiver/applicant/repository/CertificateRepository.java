package com.weiver.applicant.repository;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Certificate;
import com.weiver.applicant.domain.Resume;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CertificateRepository extends JpaRepository<Certificate, Long> {

    List<Certificate> findAllByResumeOrderByCertificateIdAsc(Resume resume);

    boolean existsByResume(Resume resume);

    /** 항목은 항상 이력서와 함께 찾는다. 다른 이력서 소속이면 비어 있다. */
    Optional<Certificate> findByCertificateIdAndResume(Long certificateId, Resume resume);

    /** 구직자의 마스터 이력서 항목. 마스터가 없으면 빈 목록이다. */
    @Query("""
            select c from Certificate c
            where c.applicant = :applicant and c.resume.resumeType = com.weiver.applicant.type.ResumeType.MASTER
            """)
    List<Certificate> findAllInMasterByApplicant(@Param("applicant") Applicant applicant);

    @Query("""
            select count(c) > 0 from Certificate c
            where c.applicant = :applicant and c.resume.resumeType = com.weiver.applicant.type.ResumeType.MASTER
            """)
    boolean existsInMasterByApplicant(@Param("applicant") Applicant applicant);
}
