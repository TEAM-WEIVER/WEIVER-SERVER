package com.weiver.applicant.type;

/**
 * 이력서 유형. MASTER는 구직자당 1벌(기본 이력서), APPLICATION은 지원 공고당 1벌이다.
 *
 * <p>값을 추가하면 운영(ddl-auto update)은 enum CHECK 제약을 고치지 않으므로 수동 DDL이 먼저 필요하다.
 */
public enum ResumeType {
    MASTER,
    APPLICATION
}
