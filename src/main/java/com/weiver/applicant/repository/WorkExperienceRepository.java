package com.weiver.applicant.repository;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface WorkExperienceRepository extends JpaRepository<WorkExperience, Long> {

    /** 입사일은 월 단위라 같은 값이 흔하다. 나중에 넣은 항목을 앞에 두어 순서를 고정한다(#276). */
    @Query("select w from WorkExperience w where w.resume = :resume order by w.startDate desc, w.experienceId desc")
    List<WorkExperience> findAllByResumeOrderByStartDateDesc(@Param("resume") Resume resume);

    boolean existsByResume(Resume resume);

    /** 항목은 항상 이력서와 함께 찾는다. 다른 이력서 소속이면 비어 있다. */
    Optional<WorkExperience> findByExperienceIdAndResume(Long experienceId, Resume resume);

    /** 구직자의 마스터 이력서 경력(입사일 내림차순). 마스터가 없으면 빈 목록이다. */
    @Query("""
            select w from WorkExperience w
            where w.applicant = :applicant and w.resume.resumeType = com.weiver.applicant.type.ResumeType.MASTER
            order by w.startDate desc, w.experienceId desc
            """)
    List<WorkExperience> findAllInMasterByApplicantOrderByStartDateDesc(@Param("applicant") Applicant applicant);

    @Query("""
            select count(w) > 0 from WorkExperience w
            where w.applicant = :applicant and w.resume.resumeType = com.weiver.applicant.type.ResumeType.MASTER
            """)
    boolean existsInMasterByApplicant(@Param("applicant") Applicant applicant);
}
