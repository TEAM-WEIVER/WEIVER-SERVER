-- #225 알림에 새 매칭 건수 컬럼 추가
--
-- 공고별 "새로운 지원자 수"(newApplicantCount)를 읽지 않은 알림의 match_count 합으로 계산한다.
-- 이전 알림은 매칭 건수를 저장하지 않았으므로 기본값 1(알림 1건 = 1)로 채운다. 지금까지의 집계 결과와 같다.
--
-- PostgreSQL 11 이상에서 상수 기본값을 가진 컬럼 추가는 테이블을 다시 쓰지 않고 바로 끝난다.
-- 컬럼 이름·기본값은 Notification 엔티티(@ColumnDefault("1"), nullable = false)와 같아야 한다.

ALTER TABLE notifications ADD COLUMN IF NOT EXISTS match_count integer NOT NULL DEFAULT 1;
