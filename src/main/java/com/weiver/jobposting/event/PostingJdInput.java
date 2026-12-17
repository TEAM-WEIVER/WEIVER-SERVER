package com.weiver.jobposting.event;

import com.weiver.jobposting.domain.ApplicantJobPosting;

/** 공고 JD 분석 요청 data를 만드는 내부 입력. 요청은 '분석하기'(#265)에서만 커밋 후 발행한다. */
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
