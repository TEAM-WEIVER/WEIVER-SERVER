package com.weiver.analysis.type;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.Optional;

@Getter
@RequiredArgsConstructor
public enum CulturefitStyle {
    AGGRESSIVE_INNOVATOR("공격적 혁신가",
            "명확한 목표가 주어지면 스스로 실행 방식을 설계하고, 빠르게 행동해 결과를 만들어내는 지원자입니다. "
                    + "기존 방식에 머무르기보다 새로운 해결책을 시도하며, 도전적인 목표와 성과가 분명한 환경에서 높은 몰입도를 보입니다."),
    INCLUSIVE_INNOVATOR("포용적 혁신가",
            "새로운 시도에 열려 있으면서도 함께 일하는 사람을 먼저 살피는 지원자입니다. "
                    + "구성원의 의견을 모아 변화의 방향을 함께 정하고 협력을 이끌어내며, 서로 존중하며 자율적으로 일하는 환경에서 높은 몰입도를 보입니다."),
    STRATEGIC_GUARDIAN("전략적 수호자",
            "정해진 체계와 기준 안에서 효율을 높이는 방법을 찾아 성과로 연결하는 지원자입니다. "
                    + "계획을 세워 위험을 관리하며 꾸준히 목표를 달성하고, 역할과 성과 기준이 분명한 환경에서 높은 몰입도를 보입니다."),
    STEADY_SUPPORTER("안정적 조력가",
            "조직의 질서를 지키며 구성원 간의 화합을 돕는 지원자입니다. "
                    + "맡은 역할을 책임감 있게 수행하고 동료를 세심하게 지원하며, 안정적이고 서로 신뢰하는 환경에서 높은 몰입도를 보입니다.");

    /** 스타일 이름(화면 표기). AI가 보낸 값과 대조할 때도 쓴다. */
    private final String description;

    /**
     * 리포트 화면의 스타일 설명문(#274). 공격적 혁신가는 Figma 문구, 나머지 3개는 AI 성향 타입 정의를 바탕으로 쓴 초안이다.
     * 디자이너·기획 확인 후 확정한다.
     */
    private final String summary;

    /** AI가 보낸 컬처핏 스타일 값을 enum 이름 또는 한글 설명으로 찾는다. 없으면 빈 값이다. */
    public static Optional<CulturefitStyle> fromNameOrDescription(String value) {
        return Arrays.stream(values())
                .filter(style -> style.name().equals(value) || style.getDescription().equals(value))
                .findFirst();
    }
}
