package com.weiver.applicant.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.LocalDate;

/**
 * 경력의 재직 상태.
 *
 * <p>값을 추가하면 운영(ddl-auto update)은 enum CHECK 제약을 고치지 않으므로 수동 DDL이 먼저 필요하다.
 */
@Getter
@RequiredArgsConstructor
public enum EmploymentStatus {
    EMPLOYED("재직중"),
    RESIGNED("퇴사");

    private final String description;

    /** 재직 상태를 입력받지 않는 기존 경로용: 퇴사일이 없으면 재직중, 있으면 퇴사. */
    public static EmploymentStatus fromEndDate(LocalDate endDate) {
        return endDate == null ? EMPLOYED : RESIGNED;
    }
}
