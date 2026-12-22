package com.weiver.jobposting.service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PostingLookupContextTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PostingAnalysisLookupConfiguration.class);

    @Test
    void registersFallbackWithoutTestDouble() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(PostingAnalysisStatusLookupClient.class);
            assertThat(context.getBean(PostingAnalysisStatusLookupClient.class))
                    .isInstanceOf(NoOpPostingAnalysisStatusLookupClient.class);
        });
    }

    @Test
    void usesConfiguredClientInsteadOfFallback() {
        PostingAnalysisStatusLookupClient configured = request -> {
            throw new AssertionError("빈 등록 중에는 외부 조회를 호출하지 않는다");
        };
        runner.withBean(PostingAnalysisStatusLookupClient.class, () -> configured)
                .run(context -> {
                    assertThat(context).hasSingleBean(PostingAnalysisStatusLookupClient.class);
                    assertThat(context.getBean(PostingAnalysisStatusLookupClient.class)).isSameAs(configured);
                });
    }
}
