package com.weiver.jobposting.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;

/** 여러 서버에서 같은 지연 요청을 조회하더라도 유효한 조회 ID는 하나만 유지한다. */
@Repository
@RequiredArgsConstructor
public class PostingAnalysisCheckRepository {

    private static final String KEY_PREFIX = "posting:analysis:check:";
    private final StringRedisTemplate redis;

    public boolean reserve(String stage, String originalId, String checkId, Duration ttl) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(generateKey(stage, originalId), checkId, ttl));
    }

    public boolean matches(String stage, String originalId, String checkId) {
        return checkId.equals(redis.opsForValue().get(generateKey(stage, originalId)));
    }

    private String generateKey(String stage, String originalId) {
        return KEY_PREFIX + stage + ":" + originalId;
    }
}
