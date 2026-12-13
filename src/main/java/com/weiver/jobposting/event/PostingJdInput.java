package com.weiver.jobposting.event;

import com.weiver.jobposting.domain.ApplicantJobPosting;

/** 등록·JD 변경 트랜잭션에서 전달하는 내부 입력. 외부 분석 요청은 #248에서 커밋 후 발행한다. */
public record PostingJdInput(
        Long postingId, String postingPublicId, Long applicantId, int jdVersion,
        String companyName, String positionName, String description
) {
    public static PostingJdInput from(ApplicantJobPosting posting) {
        return new PostingJdInput(posting.getJobPostingId(), posting.getPublicId(),
                posting.getApplicant().getApplicantId(), posting.getJdVersion(),
                posting.getCompanyName(), posting.getPositionName(), posting.getDescription());
    }
}
