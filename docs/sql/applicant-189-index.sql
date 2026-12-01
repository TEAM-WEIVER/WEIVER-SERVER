-- #189 work_experiences 최근 직무 조회 인덱스
--
-- 지원자 목록(MatchResultRepositoryImpl.searchApplicants)의 최근 직무 서브쿼리는
-- applicant_id 조건과 MAX(experience_id)를 지원자 행마다 실행한다.
-- 엔티티에는 applicant_id 인덱스 선언이 없었다. 운영 DB의 실제 인덱스는 배포 문서의 사전 확인 쿼리로 먼저 확인한다.
--
-- CREATE INDEX CONCURRENTLY는 트랜잭션 안에서 실행할 수 없다.
-- BEGIN/COMMIT으로 감싸거나 psql의 -1(--single-transaction) 옵션으로 실행하지 않는다.
-- 인덱스 이름은 WorkExperience 엔티티의 @Index와 같아야 한다. 이름이 같으면 ddl-auto=update가 다시 만들지 않는다.

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_work_experiences_applicant_experience
    ON work_experiences (applicant_id, experience_id);
