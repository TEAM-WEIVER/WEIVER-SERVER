package com.weiver.jobposting.event.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.weiver.jobposting.domain.PostingJdAnalysis.JdStatus;
import com.weiver.jobposting.domain.PostingJdResult;

import org.springframework.util.StringUtils;

import java.util.List;

public record PostingJdAnalysisCompletedData(
        @JsonProperty("applicant_id") Long applicantId,
        @JsonProperty("posting_public_id") String postingPublicId,
        @JsonProperty("jd_version") Integer jdVersion,
        Outcome outcome,
        Failure error,
        @JsonProperty("jd_status") JdStatus jdStatus,
        String job,
        String role,
        @JsonProperty("experience_level") PostingJdResult.ExperienceLevel experienceLevel,
        List<String> responsibilities,
        List<PostingJdResult.Requirement> requirements,
        @JsonProperty("tech_stack") List<PostingJdResult.Technology> techStack,
        @JsonProperty("culture_signals") List<PostingJdResult.CultureSignal> cultureSignals
) {
    public enum Outcome { SUCCEEDED, FAILED }
    public record Failure(String stage, String code) {}

    public boolean hasResult() {
        return StringUtils.hasText(job) || StringUtils.hasText(role)
                || (experienceLevel != null && (StringUtils.hasText(experienceLevel.type())
                    || experienceLevel.minYears() != null))
                || (responsibilities != null && responsibilities.stream().anyMatch(StringUtils::hasText))
                || (requirements != null && requirements.stream().anyMatch(r -> r != null && StringUtils.hasText(r.text())))
                || (techStack != null && techStack.stream().anyMatch(t -> t != null && StringUtils.hasText(t.skill())))
                || (cultureSignals != null && cultureSignals.stream().anyMatch(c -> c != null && StringUtils.hasText(c.text())));
    }

    public PostingJdResult result() {
        return new PostingJdResult(job, role, experienceLevel, responsibilities, requirements, techStack, cultureSignals);
    }
}
