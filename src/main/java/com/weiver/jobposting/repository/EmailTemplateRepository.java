package com.weiver.jobposting.repository;

import com.weiver.jobposting.domain.EmailTemplate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;


@Repository
public interface EmailTemplateRepository extends JpaRepository<EmailTemplate, Long>, EmailTemplateRepositoryCustom {

    // 배너 정리 전에 DB가 그 배너를 참조하는지 확인한다(커밋 뒤 단계에서 난 예외로 참조 중인 파일을 지우지 않기 위함).
    boolean existsByEmailBannerUrl(String emailBannerUrl);
}
