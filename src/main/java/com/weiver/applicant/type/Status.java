package com.weiver.applicant.type;


import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum Status {
    GRADUATED("졸업"),
    LEAVE_OF_ABSENCE("휴학"),
    GRADUATION_POSTPONED("졸업유예"),
    ACTIVE("재학"),
    // 운영 DB의 educations_status_check 제약은 ddl-auto가 고치지 않는다. 값을 추가하면 배포 전에 제약을 바꾼다(#276).
    GRADUATION_EXPECTED("졸업예정");

    private final String description;
}
