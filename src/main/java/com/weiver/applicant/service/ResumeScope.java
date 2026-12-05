package com.weiver.applicant.service;

import java.util.Objects;

/**
 * 항목 쓰기 대상 이력서. 마스터면 postingPublicId가 null이고, 공고별이면 그 공고의 이력서다.
 * 컨트롤러가 경로에 따라 만들고 {@link ResumeItemService}가 실제 이력서로 해석한다.
 */
public record ResumeScope(String applicantPublicId, String postingPublicId) {

    public ResumeScope {
        Objects.requireNonNull(applicantPublicId);
    }

    public static ResumeScope master(String applicantPublicId) {
        return new ResumeScope(applicantPublicId, null);
    }

    public static ResumeScope application(String applicantPublicId, String postingPublicId) {
        return new ResumeScope(applicantPublicId, Objects.requireNonNull(postingPublicId));
    }

    public boolean isMaster() {
        return postingPublicId == null;
    }
}
