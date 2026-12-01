package com.weiver.matching.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TechStackNormalizerTest {

    @Test
    @DisplayName("성공: 한글·소문자 별칭은 AI 사전의 표준명으로 바뀐다.")
    void normalize_ResolvesAliasesToCanonicalNames() {
        // when
        List<String> result = TechStackNormalizer.normalize(List.of("스프링부트", "JAVA", "msa", "파이토치"));

        // then
        assertThat(result).containsExactly("Spring Boot", "Java", "Microservice Architecture", "PyTorch");
    }

    @Test
    @DisplayName("성공: 사전에 없는 검색어는 앞뒤 공백만 지우고 그대로 둔다.")
    void normalize_KeepsUnknownTermsTrimmed() {
        // when
        List<String> result = TechStackNormalizer.normalize(List.of("  react ", "Kotlin"));

        // then
        assertThat(result).containsExactly("react", "Kotlin");
    }

    @Test
    @DisplayName("엣지케이스: 공백뿐인 검색어는 빼고, 대소문자·별칭만 다른 중복은 처음 값 하나로 합친다.")
    void normalize_RemovesBlankAndDuplicates() {
        // when
        List<String> result = TechStackNormalizer.normalize(Arrays.asList(" ", null, "java", "Java", "React", "react"));

        // then
        assertThat(result).containsExactly("Java", "React");
    }

    @Test
    @DisplayName("엣지케이스: null이나 빈 목록은 그대로 돌려준다.")
    void normalize_ReturnsNullOrEmptyAsIs() {
        // when & then
        assertThat(TechStackNormalizer.normalize(null)).isNull();
        assertThat(TechStackNormalizer.normalize(List.of())).isEmpty();
    }

    @Test
    @DisplayName("엣지케이스: 전각 공백 같은 Unicode 공백도 지운 뒤 별칭을 해석한다.")
    void normalize_StripsUnicodeWhitespace() {
        // when
        List<String> result = TechStackNormalizer.normalize(List.of("스프링부트　"));

        // then
        assertThat(result).containsExactly("Spring Boot");
    }

    // AI 저장소 models/skill_graph.py aliases(커밋 64aff65)와 같아야 한다. 사전을 바꾸면 이 목록도 함께 바꾼다.
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "pytorch, PyTorch",
            "파이토치, PyTorch",
            "aws s3, Amazon S3",
            "s3, Amazon S3",
            "aws, AWS",
            "아마존웹서비스, AWS",
            "msa, Microservice Architecture",
            "spring boot, Spring Boot",
            "스프링부트, Spring Boot",
            "java, Java",
            "딥러닝, Deep Learning",
            "머신러닝, Machine Learning",
            "ml, Machine Learning"
    })
    @DisplayName("성공: AI 별칭 사전 13개가 모두 같은 표준명으로 바뀐다.")
    void normalize_MatchesAiAliasDictionary(String alias, String canonical) {
        // when
        List<String> result = TechStackNormalizer.normalize(List.of(alias));

        // then
        assertThat(result).containsExactly(canonical);
    }
}
