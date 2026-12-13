package com.weiver.jobposting.domain;

import com.fasterxml.jackson.annotation.JsonAlias;

import java.util.List;

/** AI의 결과 필드만 저장한다. 직군과 직무는 개발 외 직군도 포함한다. */
public record PostingJdResult(
        String job, String role, ExperienceLevel experienceLevel, List<String> responsibilities,
        List<Requirement> requirements, List<Technology> techStack, List<CultureSignal> cultureSignals
) {
    public record ExperienceLevel(String type, @JsonAlias("min_years") Integer minYears) {}
    public record Requirement(@JsonAlias("requirement_id") String requirementId, String kind,
                              String text, List<String> skills) {}
    public record Technology(String skill, String level) {}
    public record CultureSignal(String text, String source, @JsonAlias("source_url") String sourceUrl) {}
}
