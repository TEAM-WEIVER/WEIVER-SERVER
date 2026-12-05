package com.weiver.applicant.domain;

import com.weiver.applicant.type.ResumeType;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.ApplicantJobPosting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResumeTest {

    @Test
    @DisplayName("마스터 팩토리는 MASTER 유형, 공고 없음, master_flag TRUE로 만든다")
    void master_HasMasterShape() {
        // given
        Applicant applicant = Applicant.builder().email("a@weiver.com").build();

        // when
        Resume resume = Resume.master(applicant);

        // then
        assertThat(resume.getResumeType()).isEqualTo(ResumeType.MASTER);
        assertThat(resume.getJobPosting()).isNull();
        assertThat(resume.getMasterFlag()).isTrue();
        assertThat(resume.getApplicant()).isSameAs(applicant);
    }

    @Test
    @DisplayName("공고별 팩토리는 APPLICATION 유형, 공고 연결, master_flag NULL로 만든다")
    void application_HasApplicationShape() {
        // given
        Applicant applicant = Applicant.builder().email("a@weiver.com").build();
        ApplicantJobPosting posting = ApplicantJobPosting.builder().applicant(applicant).build();

        // when
        Resume resume = Resume.application(applicant, posting);

        // then
        assertThat(resume.getResumeType()).isEqualTo(ResumeType.APPLICATION);
        assertThat(resume.getJobPosting()).isSameAs(posting);
        assertThat(resume.getMasterFlag()).isNull();
    }

    @Test
    @DisplayName("공고 소유자와 다른 구직자로 공고별 이력서를 만들면 JOB_POSTING_NOT_FOUND로 거부한다")
    void application_RejectsForeignPosting() {
        // given
        Applicant owner = Applicant.builder().email("owner@weiver.com").build();
        Applicant other = Applicant.builder().email("other@weiver.com").build();
        ReflectionTestUtils.setField(owner, "applicantId", 1L);
        ReflectionTestUtils.setField(other, "applicantId", 2L);
        ApplicantJobPosting posting = ApplicantJobPosting.builder().applicant(owner).build();

        // when & then
        assertThatThrownBy(() -> Resume.application(other, posting))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.JOB_POSTING_NOT_FOUND);
    }
}
