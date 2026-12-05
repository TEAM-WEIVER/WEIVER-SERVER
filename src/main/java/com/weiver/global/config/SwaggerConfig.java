package com.weiver.global.config;

import com.weiver.jobposting.controller.JobPostingController;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@OpenAPIDefinition(
        info = @Info(
                title = "WEIVER API",
                description = "WEIVER Server API Documentation",
                version = "v1"
        )
)
@SecurityScheme(
        name = "bearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT",
        in = SecuritySchemeIn.HEADER
)
@Configuration
public class SwaggerConfig {

        @Bean
        public OpenAPI openAPI() {
                return new OpenAPI()
                        .servers(List.of(
                                new Server().url("https://api.weiverai.com").description("Production Server")
                        ));
        }

        @Bean
        public OpenApiCustomizer separateCompanyJobPostingPaths() {
                return api -> api.getPaths().remove("/api/job-postings/{jdId}");
        }

        @Bean
        public GroupedOpenApi weiverApi(OpenApiCustomizer separateCompanyJobPostingPaths) {
                return GroupedOpenApi.builder()
                        .group("weiver")
                        .addOpenApiCustomizer(separateCompanyJobPostingPaths)
                        .build();
        }

        @Bean
        public GroupedOpenApi companyJobPostingApi() {
                return GroupedOpenApi.builder()
                        .group("company-job-postings")
                        .addOpenApiMethodFilter(method -> method.getDeclaringClass() == JobPostingController.class)
                        .build();
        }
}
