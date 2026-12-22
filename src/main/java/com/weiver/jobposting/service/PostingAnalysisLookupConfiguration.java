package com.weiver.jobposting.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class PostingAnalysisLookupConfiguration {

    @Bean
    @ConditionalOnMissingBean(PostingAnalysisStatusLookupClient.class)
    PostingAnalysisStatusLookupClient postingAnalysisStatusLookupClient() {
        return new NoOpPostingAnalysisStatusLookupClient();
    }
}
