package com.weiver.jobposting.type;

/**
 * 서류 분석 회신의 portfolio_status(pdf, none, unavailable) 원문을 바꾼 수신 판정용 내부 파싱 값.
 * 성공 회신을 인정할지 비교할 때만 쓰며 응답에 내보내지 않는다.
 */
public enum PostingPortfolioStatus {
    PDF("pdf"),
    NONE("none"),
    UNAVAILABLE("unavailable");

    private final String raw;

    PostingPortfolioStatus(String raw) {
        this.raw = raw;
    }

    /** 원문을 바꾼다. 값이 없거나 세 값이 아니면 null이다. */
    public static PostingPortfolioStatus fromRaw(String raw) {
        if (raw == null) {
            return null;
        }
        for (PostingPortfolioStatus status : values()) {
            if (status.raw.equals(raw)) {
                return status;
            }
        }
        return null;
    }
}
