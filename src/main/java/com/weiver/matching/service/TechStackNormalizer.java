package com.weiver.matching.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 기업이 입력한 기술 스택 검색어를 AI 서버가 저장한 표준 태그명으로 맞춘다.
 *
 * <p>AI 서버는 태그를 저장하기 전에 별칭 사전으로 표준명을 정하고(예: "스프링부트" → "Spring Boot"),
 * 사전에 없는 값은 title-case로 저장한다. 검색어도 같은 사전으로 표준명으로 바꿔야 같은 태그를 찾을 수 있다.
 * 대소문자 차이는 리포지토리 검색 조건이 무시하므로 여기서는 별칭만 해석한다.
 *
 * <p>별칭 사전은 AI 저장소(TEAM-WEIVER/AI)의 {@code models/skill_graph.py} {@code aliases}를
 * 커밋 64aff65 기준으로 복제했다. AI 사전이 바뀌면 이 목록도 함께 바꿔야 한다.
 */
public final class TechStackNormalizer {

    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("pytorch", "PyTorch"),
            Map.entry("파이토치", "PyTorch"),
            Map.entry("aws s3", "Amazon S3"),
            Map.entry("s3", "Amazon S3"),
            Map.entry("aws", "AWS"),
            Map.entry("아마존웹서비스", "AWS"),
            Map.entry("msa", "Microservice Architecture"),
            Map.entry("spring boot", "Spring Boot"),
            Map.entry("스프링부트", "Spring Boot"),
            Map.entry("java", "Java"),
            Map.entry("딥러닝", "Deep Learning"),
            Map.entry("머신러닝", "Machine Learning"),
            Map.entry("ml", "Machine Learning")
    );

    private TechStackNormalizer() {
    }

    /**
     * 앞뒤 공백을 지우고 별칭을 표준명으로 바꾼다. 공백뿐인 검색어는 뺀다.
     * 대소문자만 다른 중복 검색어는 하나로 합친다(검색 조건이 대소문자를 무시하므로 결과는 같다).
     */
    public static List<String> normalize(List<String> techStacks) {
        if (techStacks == null || techStacks.isEmpty()) {
            return techStacks;
        }

        Map<String, String> normalized = new LinkedHashMap<>();
        for (String techStack : techStacks) {
            if (techStack == null || techStack.isBlank()) {
                continue;
            }
            // AI 정규화(Python strip)와 같게 전각 공백 등 Unicode 공백까지 지운다.
            String trimmed = techStack.strip();
            String canonical = ALIASES.getOrDefault(trimmed.toLowerCase(Locale.ROOT), trimmed);
            normalized.putIfAbsent(canonical.toLowerCase(Locale.ROOT), canonical);
        }
        return List.copyOf(normalized.values());
    }
}
