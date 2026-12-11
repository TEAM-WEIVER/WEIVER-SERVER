-- 실패 원인을 해결한 뒤 운영자가 psql에서 실행한다.
-- 변수 없이 실행하면 최근 실패 목록만 조회한다. 재등록은 목록에서 확인한 id와 실패 시각이 모두 필요하다.
\set ON_ERROR_STOP on
\if :{?expected_failed_at}
UPDATE kakao_unlink_receipts
SET failed_at = NULL, failure_code = NULL
WHERE id = :'id'::bigint
  AND failed_at = :'expected_failed_at'::timestamptz
  AND failure_code IS NOT NULL
RETURNING id;
\else
SELECT id, failed_at, failure_code
FROM kakao_unlink_receipts
WHERE failed_at IS NOT NULL
ORDER BY failed_at DESC, id DESC
LIMIT 50;
\endif
