-- #276 마스터 이력서 계약: 학적 상태 '졸업예정' 허용, 이력서 '해당 없음'·작성 완료 컬럼 추가
--
-- 1) resumes 컬럼 4개 추가
--    기존 행은 모두 false로 채운다. 이름·기본값은 Resume 엔티티(@ColumnDefault("false"), nullable = false)와 같아야 한다.
-- 2) educations.status 값 검사 제약 교체
--    Hibernate가 enum 값으로 만든 CHECK 제약(educations_status_check)은 ddl-auto: update가 고치지 않는다.
--    바꾸지 않으면 GRADUATION_EXPECTED 저장이 제약 위반으로 실패한다. 값 목록은 Status enum과 같아야 한다.
--
-- 한 트랜잭션으로 실행하므로 중간에 실패하면 모두 되돌아간다. 다시 실행해도 결과가 같다.

-- 잠금을 5초 안에 얻지 못하면 실패하고 되돌린다. 앱의 항목 쓰기와 같은 순서(resumes → educations)로 잠근다.

BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE resumes ADD COLUMN IF NOT EXISTS no_career_history boolean NOT NULL DEFAULT false;
ALTER TABLE resumes ADD COLUMN IF NOT EXISTS no_certificate_history boolean NOT NULL DEFAULT false;
ALTER TABLE resumes ADD COLUMN IF NOT EXISTS no_award_history boolean NOT NULL DEFAULT false;
ALTER TABLE resumes ADD COLUMN IF NOT EXISTS completed boolean NOT NULL DEFAULT false;

ALTER TABLE educations DROP CONSTRAINT IF EXISTS educations_status_check;
ALTER TABLE educations ADD CONSTRAINT educations_status_check CHECK (
    status IN ('GRADUATED', 'LEAVE_OF_ABSENCE', 'GRADUATION_POSTPONED', 'ACTIVE', 'GRADUATION_EXPECTED'));

COMMIT;
