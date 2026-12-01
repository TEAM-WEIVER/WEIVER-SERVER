# #189 배포 전 인덱스 생성 절차

## 배포 전에 실행

새 버전을 기동하기 전에 [인덱스 생성 SQL](sql/applicant-189-index.sql)을 운영 DB에서 실행하고,
아래 검증에서 `indisvalid = true`를 확인한다. **확인하기 전에는 새 버전을 기동하지 않는다.**

이 SQL은 `work_experiences (applicant_id, experience_id)` 인덱스를 `CREATE INDEX CONCURRENTLY`로 만든다.
`CONCURRENTLY`로 만들면 생성하는 동안에도 `work_experiences` 쓰기가 막히지 않는다.

엔티티에도 같은 이름의 `@Index`가 선언돼 있다. Hibernate의 `ddl-auto: update`는 인덱스를 **이름으로만**
비교하므로, 이름이 같은 인덱스가 이미 있으면 다시 만들지 않는다. SQL을 실행하지 않고 기동하면
`ddl-auto`가 같은 인덱스를 일반 `CREATE INDEX`로 만들고, 생성이 끝날 때까지 `work_experiences` 쓰기가 잠긴다.
이를 피하려고 배포 전에 미리 만든다.

### 실행 책임과 시점

- 실행 책임: 이 변경을 배포하는 **DB 변경 권한 보유자**가 SQL 실행과 검증 결과 기록을 맡는다.
- 실행 시점: **새 버전 기동 전**. 구버전이 실행 중이어도 된다. 쓰기를 멈출 필요가 없다.
- `CONCURRENTLY`는 실행 시점에 진행 중인 다른 트랜잭션이 끝날 때까지 기다린다. 오래 걸리는 트랜잭션이 있으면
  그만큼 늦게 끝난다.

### 실행 순서

1. 대상 DB와 `search_path`를 확인하고 실행자를 배포 기록에 남긴다.
2. 사전 확인: `work_experiences`의 기존 인덱스를 조회한다. 이름이 다르지만 `(applicant_id, experience_id)`로
   시작하는 인덱스가 이미 있으면 SQL을 실행하지 말고 담당자와 확인한다. 같은 역할의 인덱스가 둘이 되기 때문이다.
3. `psql -v ON_ERROR_STOP=1 -f docs/sql/applicant-189-index.sql`로 실행한다.
   `-1`(`--single-transaction`)을 붙이지 않는다. `CONCURRENTLY`는 트랜잭션 안에서 실패한다.
   접속 대상과 인증 정보는 배포 환경에서 따로 지정하고, 로그나 PR에 비밀값을 남기지 않는다.
4. 아래 검증 결과를 배포 기록에 남긴다.
5. `indisvalid = true`를 확인한 뒤 새 버전을 기동한다.

```sql
-- 사전 확인: 기존 인덱스 목록
SELECT indexname, indexdef FROM pg_indexes WHERE tablename = 'work_experiences';
```

### 검증

```sql
-- 인덱스 정의가 (applicant_id, experience_id)여야 한다.
SELECT indexname, indexdef FROM pg_indexes
WHERE tablename = 'work_experiences'
  AND indexname = 'idx_work_experiences_applicant_experience';

-- indisvalid = true여야 한다.
SELECT indisvalid FROM pg_index
WHERE indexrelid = 'idx_work_experiences_applicant_experience'::regclass;
```

### 실패했을 때

`CONCURRENTLY` 생성이 중간에 실패하면 인덱스가 `INVALID` 상태(`indisvalid = false`)로 남는다.

- 이 상태는 `ddl-auto: update`로 **복구되지 않는다.** 이름이 같은 인덱스가 있으므로 Hibernate가 생성을 건너뛰고,
  쓸 수 없는 인덱스가 쓰기 비용만 늘린다.
- `IF NOT EXISTS` 때문에 SQL을 다시 실행해도 아무 일도 일어나지 않는다.

아래처럼 지운 뒤 SQL을 다시 실행하고, 검증을 통과한 뒤 새 버전을 기동한다.

```sql
DROP INDEX CONCURRENTLY IF EXISTS idx_work_experiences_applicant_experience;
```

### 되돌리기

인덱스만 추가하므로 데이터 변경은 없다. 인덱스를 남겨 둬도 조회 결과에는 영향이 없고 쓰기 비용만 조금 든다.

지워야 한다면 **순서를 지킨다.**

1. 엔티티의 `@Index` 선언을 제거한 버전을 먼저 배포한다.
2. 그다음 위 `DROP INDEX CONCURRENTLY`를 실행한다.

순서를 바꾸면, 인덱스를 지운 뒤 `@Index`가 남은 버전이 다시 기동될 때 `ddl-auto`가 쓰기를 잠그는
일반 `CREATE INDEX`로 인덱스를 다시 만든다.
