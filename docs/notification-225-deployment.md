# #225 병합 전 컬럼 추가 절차

## 병합 전에 실행

`main`에 병합하면 `deploy.yml`이 운영 서버에 바로 배포한다. 그래서 이 SQL은 **PR을 병합하기 전에** 운영 DB에서
실행하고 검증까지 끝낸다.

[컬럼 추가 SQL](sql/notification-225-match-count.sql)은 `notifications.match_count`를 `NOT NULL DEFAULT 1`로 추가한다.
기존 알림은 1건으로 채워진다. 읽지 않은 알림 중에 같은 `(jd_id, match_id)` 중복이 없으면 지금까지의 집계 결과는
바뀌지 않는다(아래 검증 쿼리로 확인한다).

새 버전은 이 컬럼이 있어야 알림을 저장하고 공고 목록의 `newApplicantCount`를 계산한다. 엔티티에도 같은 기본값을
선언해 두었지만(`@ColumnDefault("1")`), 기동 시점의 `ddl-auto: update`에 기대지 않고 이 SQL로 먼저 추가한다.
`ddl-auto: update`는 기존 컬럼의 기본값과 NOT NULL 차이를 고치지 않으므로, 아래 검증이 정의 불일치를 막는 유일한 확인이다.

### 실행 기록

- 운영 DB: PR 작성자가 **병합 전에 실행하고 검증을 마쳤다**(`is_nullable = NO`, `column_default = 1` 확인).
- 다른 환경(개발 DB 등)에 배포할 때는 아래 절차를 같은 순서로 따른다.

### 실행 책임과 시점

- 실행 책임: 해당 환경에 배포하기 전, DB 변경 권한 보유자가 SQL 실행과 검증 결과 기록을 맡는다.
- 실행 시점: **PR 병합(배포) 전**. 구버전이 실행 중이어도 된다. 구버전은 이 컬럼을 모르지만, 기본값이 있으므로 알림 저장이 계속 된다.
- `ADD COLUMN`은 테이블을 다시 쓰지 않아도 짧게 ACCESS EXCLUSIVE 잠금을 잡는다. 오래 걸리는 트랜잭션이 있으면 그 뒤에서
  기다리며 다른 쿼리를 막을 수 있으니, 필요하면 `SET lock_timeout = '5s';`를 먼저 실행하고 실패하면 다시 시도한다.
- 실행 방법(서버): 대상 DB와 `search_path`를 확인한 뒤 실행한다.
  `sudo docker exec -i weiver-postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < docs/sql/notification-225-match-count.sql`
  또는 DB 클라이언트에서 SQL 한 줄을 실행한다. 접속 정보는 로그나 PR에 남기지 않는다.

### 검증

```sql
-- data_type = integer, is_nullable = NO, column_default = 1 이어야 한다.
SELECT table_schema, column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'notifications' AND column_name = 'match_count';

-- 새 버전 배포 전에는 0이어야 한다(기존 알림은 모두 기본값 1).
SELECT count(*) FROM notifications WHERE match_count <> 1;

-- 0행이어야 한다. 행이 나오면 그 공고의 newApplicantCount가 배포 뒤 늘어나므로 PR에 기록하고 확인받는다.
SELECT jd_id, match_id, count(*) FROM notifications
WHERE is_read = false
GROUP BY jd_id, match_id
HAVING count(*) > 1;
```

### 되돌리기

- **앱만 되돌릴 때:** 컬럼을 남겨 둔다. 구버전은 이 컬럼을 모르고, 기본값 덕분에 알림 저장이 그대로 된다.
- **컬럼까지 지울 때:** 반드시 구버전으로 되돌린 **뒤에** `ALTER TABLE notifications DROP COLUMN IF EXISTS match_count;`를
  실행한다. 새 버전이 실행 중일 때 지우면 알림 목록 조회와 스케줄러의 알림 저장이 실패한다.
