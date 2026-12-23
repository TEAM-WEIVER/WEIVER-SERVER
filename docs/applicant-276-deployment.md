# #276 병합 전 스키마 변경 절차

## 병합 전에 실행

`main`에 병합하면 `deploy.yml`이 운영 서버에 바로 배포한다. 그래서 이 SQL은 **PR을 병합하기 전에** 운영 DB에서
실행하고 검증까지 끝낸다.

[스키마 변경 SQL](sql/applicant-276-resume-contract.sql)은 두 가지를 바꾼다.

| 변경 | 이유 |
| --- | --- |
| `educations_status_check` 제약에 `GRADUATION_EXPECTED` 추가 | Hibernate가 만든 enum 검사 제약은 `ddl-auto: update`가 고치지 않는다. 바꾸지 않으면 '졸업예정' 저장이 실패한다 |
| `resumes`에 `no_career_history`, `no_certificate_history`, `no_award_history`, `completed` 추가 (`NOT NULL DEFAULT false`) | 새 버전이 이력서를 읽고 쓸 때 필요하다. `ddl-auto: update`에 기대지 않고 먼저 추가한다 |

경력 날짜(`work_experiences.start_date`, `end_date`)는 `DATE` 컬럼을 그대로 쓰고 그달 1일로 저장하므로 바꾸지 않는다.

### 실행 기록

- 운영 DB: **미실행**. 실행하면 날짜·실행자·검증 결과를 여기에 적는다.
- 다른 환경(개발 DB 등)에 배포할 때도 아래 절차를 같은 순서로 따른다.

### 실행 책임과 시점

- 실행 책임: 해당 환경에 배포하기 전, DB 변경 권한 보유자가 SQL 실행과 검증 결과 기록을 맡는다.
- 실행 시점: **PR 병합(배포) 전**. 구버전이 실행 중이어도 된다. 구버전은 새 컬럼을 모르지만 기본값이 있어 이력서 저장이
  계속 되고, 기존 상태 값 4개는 새 제약에서도 모두 허용된다.
- `ALTER TABLE`은 짧게 ACCESS EXCLUSIVE 잠금을 잡고, 제약을 다시 만들 때 `educations` 전체를 한 번 검사한다. SQL 안에
  `lock_timeout` 5초를 걸어 두었으므로, 오래 걸리는 트랜잭션이 있으면 실패하고 전부 되돌아간다. 그때는 다시 실행한다.
- 실행 방법(서버): 대상 DB와 `search_path`를 확인한 뒤 실행한다.
  `sudo docker exec -i weiver-postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < docs/sql/applicant-276-resume-contract.sql`
  접속 정보는 로그나 PR에 남기지 않는다.

### 실행 전 확인과 실행 후 검증

첫 번째 조회는 실행 전에도 한다. `status`를 제한하는 제약의 이름이 `educations_status_check`가 아니면 SQL이 옛 제약을
지우지 못하므로, 실행하지 말고 이름부터 확인한다.

```sql
-- educations의 CHECK 제약 전체. 실행 후에는 status를 제한하는 제약이 educations_status_check 하나뿐이고
-- 그 안에 GRADUATION_EXPECTED가 있어야 한다.
SELECT conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid = 'educations'::regclass AND contype = 'c';

-- 4행, data_type = boolean, is_nullable = NO, column_default = false 이어야 한다.
SELECT column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'resumes'
  AND column_name IN ('no_career_history', 'no_certificate_history', 'no_award_history', 'completed');
```

### 되돌리기

- **앱만 되돌릴 때:** 스키마는 그대로 둔다. 구버전은 새 컬럼을 모르고, 새 제약은 기존 값을 모두 허용한다.
  단, 새 버전에서 저장한 '졸업예정' 학력은 구버전이 읽지 못해 조회가 실패한다. 되돌리기 전에 아래로 확인하고 처리 방법을 정한다.
  `SELECT count(*) FROM educations WHERE status = 'GRADUATION_EXPECTED';`
- **컬럼까지 지울 때:** 반드시 구버전으로 되돌린 **뒤에** 컬럼을 지운다. 새 버전이 실행 중일 때 지우면 이력서 조회가 실패한다.
