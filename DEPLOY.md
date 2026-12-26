# Deploy

`main`에 push하면 GitHub Actions가 이미지를 빌드해 GHCR에 올리고, SSH로 서버에 접속해 `docker compose`로 재기동한다. 서버에서 직접 빌드하는 과정은 없고, 서버에는 git도 러너도 필요 없다.

## 흐름

1. `.github/workflows/deploy.yml` `build-and-push` job
   - Flutter 웹 빌드 (`front/`, `--dart-define=API_BASE_URL=<secret>`)
   - 빌드 결과를 `back/web-flutter/`에 스테이징
   - Docker 이미지 빌드 (context `./back`) 후 GHCR(`ghcr.io/<owner>/<repo>`, 소문자)로 push
2. `deploy` job (`needs: build-and-push`)
   - `deploy/docker-compose.yml`, `deploy/Caddyfile`, `deploy/backup.sh`, `deploy/backup-send.sh`를 서버의 `~/app/`로 복사
   - `docker compose pull app && docker compose up -d` — 앱 이미지만 새로 받고, 바뀐 컨테이너만 재시작

## 서버 구성 (`deploy/`)

한 대의 서버에서 컨테이너 다섯 개가 돈다. 호스트명, 도메인, 이미지 경로, 비밀값은 전부 서버의 `.env`에서 읽고 레포에는 값이 없다.

| 서비스 | 역할 |
|---|---|
| `caddy` | 80/443 수신, Let's Encrypt 인증서 자동 발급/갱신, `app`으로 프록시 |
| `app` | Spring Boot (Flutter 웹 정적 파일도 같이 서빙) |
| `db` | PostgreSQL 16 — 포트를 밖에 열지 않고 compose 내부망에서만 접근 |
| `backup` | 하루 한 번 DB 덤프, 최근 7개(일주일치) 보관 (`backup.sh`) |
| `backup-send` | 최신 덤프를 암호화해서 일주일에 한 번 디스코드로 전송 (`backup-send.sh`) |

메모리 1GB 서버를 기준으로 JVM 힙 256MB, 컨테이너별 메모리 상한, Postgres 설정을 줄여뒀다. 서버가 더 크면 `.env`의 `JAVA_OPTS`로 덮어쓴다.

## 최초 세팅 (서버, Ubuntu 기준)

**1. 스왑과 Docker**

메모리가 1GB면 스왑이 필요하다.

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile && echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

Docker(compose 플러그인 포함)를 설치하고, SSH 배포 계정이 `sudo` 없이 쓸 수 있게 한 뒤 다시 로그인한다.

```bash
sudo usermod -aG docker "$USER"
```

**2. 방화벽**

클라우드 보안 목록(Oracle이면 VCN Security List)과 서버 안쪽 방화벽(iptables 등) 두 곳에서 TCP 80, 443을 연다. 둘 중 하나만 열면 인증서 발급과 접속이 안 된다.

**3. 도메인**

도메인의 A 레코드를 서버의 고정 공인 IP로 건다. Caddy가 인증서를 발급하려면 이게 먼저 되어 있어야 한다.

**4. 앱 디렉터리와 `.env`**

```bash
mkdir -p ~/app
```

`~/app/.env`를 만들어 아래 값을 채운다.

| 키 | 용도 |
|---|---|
| `DOMAIN` | 사이트 도메인 (Caddy가 이 이름으로 인증서를 받는다) |
| `IMAGE` | `ghcr.io/<owner>/<repo>:latest` — **owner/repo는 소문자**여야 함 (대문자면 `docker pull`이 `invalid reference format`로 거부) |
| `DB_NAME`, `DB_USER`, `DB_PASSWORD` | Postgres 초기 DB와 계정. 앱도 같은 값으로 접속한다 |
| `JWT_SECRET`, `OWNER_AUTH_CODE` | 앱 런타임 필수 비밀값 |
| `JAVA_OPTS` (선택) | JVM 옵션. 없으면 compose의 기본값(1GB 서버용)을 쓴다 |
| `DISCORD_WEBHOOK_URL`, `BACKUP_PASSPHRASE` (선택) | 백업을 디스코드로 보낼 때 쓴다 (아래 "디스코드로 암호화 사본 보내기") |

**5. GHCR 로그인** (패키지가 private일 때만)

`read:packages` 권한의 토큰으로 한 번 로그인해 둔다.

```bash
docker login ghcr.io -u <github-username>
```

**6. 배포 전용 SSH 키**

내 개인 키와 분리해서 이 용도로만 쓰는 키를 만든다 (내 PC에서).

```bash
ssh-keygen -t ed25519 -f deploy_key -N ""
```

`deploy_key.pub`의 내용을 서버의 `~/.ssh/authorized_keys`에 한 줄 추가한다. 서버의 호스트 키는 아래 명령 출력을 그대로 시크릿에 넣는다.

```bash
ssh-keyscan -t ed25519 <서버 IP 또는 도메인>
```

**7. GitHub repo secrets**

Settings → Secrets and variables → Actions:

| 시크릿 | 값 |
|---|---|
| `API_BASE_URL` | 프론트가 호출할 API 주소, **`/api`로 끝나야 함** (예: `https://<도메인>/api`). 비어있으면 워크플로우가 빌드 전에 실패한다 |
| `DEPLOY_HOST` | 서버 IP 또는 도메인 |
| `DEPLOY_USER` | SSH 계정 (Ubuntu 이미지는 보통 `ubuntu`) |
| `DEPLOY_SSH_KEY` | 위에서 만든 `deploy_key`(개인 키) 파일의 전체 내용 |
| `DEPLOY_KNOWN_HOSTS` | `ssh-keyscan` 출력 |

`API_BASE_URL`은 Flutter 빌드에 박히므로 값을 바꾸면 반드시 다시 빌드해야 반영된다.

**8. GHCR 패키지 권한**

repo Settings → Actions → General → Workflow permissions → "Read and write permissions". 그래도 `denied: permission_denied: write_package`가 나면 `github.com/<owner>?tab=packages`에서 해당 패키지 → Package settings → Manage Actions access에 이 repo를 Write로 추가.

## DB 백업/복원

아래 명령은 모두 서버의 `~/app`에서 실행한다.

### 자동 백업

`backup` 컨테이너가 매일 새벽 4시(KST) 이후 한 번 덤프해서 `~/app/backups/db-YYYY-MM-DD.sql.gz`로 저장하고 최근 7개만 남긴다. 처음 띄울 때 백업이 하나도 없으면 바로 하나 만든다. 실패하면 10분 뒤 다시 시도하고, 실패한 덤프가 정상 파일을 덮어쓰지 않는다.

```bash
ls -lh backups/
```

```bash
docker compose logs --tail 20 backup
```

지금 바로 한 번 백업 (오늘 파일이 있으면 덮어쓴다):

```bash
docker compose exec backup bash /usr/local/bin/backup.sh once
```

### 서버 밖에 사본 두기

`backups/`는 서버 디스크에만 있으므로 서버를 잃으면 같이 사라진다. 아래의 디스코드 전송과 별개로, 가끔 내 PC로도 받아둔다 (PC에서 실행, 받은 파일에는 개인정보가 있으니 저장소 밖에 둔다).

```bash
scp -i <키 파일> "<계정>@<서버>:app/backups/*.sql.gz" <저장할 폴더>
```

### 디스코드로 암호화 사본 보내기

`backup-send` 컨테이너가 마지막 전송 성공 후 7일이 지나면 최신 덤프를 gpg(AES256)로 암호화해서 디스코드 웹훅으로 보낸다. 전송 기록이 없으면 바로 보낸다. 암호화한 파일이 원본으로 풀리는지 확인하지 못하면 보내지 않는다. 전송에 실패하면 1시간 뒤 다시 시도하고, 로컬 백업에는 영향이 없다. 새 덤프가 36시간 넘게 안 생기거나 파일이 첨부 한도(20MiB)를 넘으면 텍스트로 한 번 알린다. 컨테이너 자체나 서버가 죽으면 알림도 오지 않으니, 일주일 넘게 파일이 안 오면 직접 확인한다.

**설정** — `~/app/.env`에 두 줄을 넣는다. 둘 중 하나라도 없으면 전송만 건너뛴다. GitHub Secrets에는 넣지 않는다.

```bash
DISCORD_WEBHOOK_URL='<디스코드 채널 설정 > 연동 > 웹후크에서 복사한 URL>'
BACKUP_PASSPHRASE='<길고 무작위인 암호>'
```

- 작은따옴표로 감싼다. 감싸지 않으면 `$`가 든 값을 compose가 바꿔 버린다. 암호에 작은따옴표는 쓰지 않는다. `openssl rand -base64 32`로 만들면 안전하다.
- **`BACKUP_PASSPHRASE`는 서버 밖(비밀번호 관리자 등)에도 반드시 보관한다.** 서버를 잃으면 `.env`도 같이 사라지고, 암호 없이는 받은 파일을 풀 수 없다.
- 암호를 바꿔도 이전에 보낸 파일은 이전 암호로만 풀린다.
- 웹훅 URL을 아는 사람은 그 채널에 글을 쓸 수 있다. 채널은 나만 보게 두고, URL이 새면 웹훅을 다시 만든다.

값을 넣거나 바꾼 뒤에는 컨테이너를 다시 만들어야 읽는다 (`restart`로는 안 된다).

```bash
docker compose up -d backup-send
```

```bash
docker compose logs --tail 20 backup-send
```

**지금 바로 보내기** — 7일을 기다리지 않는다. 최신 덤프를 보내므로, 방금 상태를 보내려면 먼저 백업한다.

```bash
docker compose exec backup bash /usr/local/bin/backup.sh once
```

```bash
docker compose exec backup-send bash /usr/local/bin/backup-send.sh once
```

마지막 전송 성공 시각은 `backups/.discord-last-success`에 남는다.

**받은 파일 복호화와 복원** — 디스코드에서 `db-YYYY-MM-DD.sql.gz.gpg`를 내려받아 서버의 `~/app`에 올린다 (PC에서 실행).

```bash
scp -i <키 파일> <받은 파일> "<계정>@<서버>:app/"
```

서버에서 복호화한다. 암호를 물어보면 `BACKUP_PASSPHRASE`를 입력한다.

```bash
gpg --pinentry-mode loopback --output db.sql.gz --decrypt db-YYYY-MM-DD.sql.gz.gpg
```

서버를 새로 만든 경우에는 "최초 세팅"을 마치고 한 번 배포해서 `db`가 뜬 상태에서 한다. 앱을 멈추고 복원한 뒤 다시 켠다.

```bash
docker compose stop app
```

```bash
gunzip -c db.sql.gz | docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" "$POSTGRES_DB"'
```

```bash
docker compose start app
```

복원을 확인한 뒤 풀어 놓은 `db.sql.gz`는 지운다 (암호화되지 않은 개인정보).

### 복원

자동 백업은 `--clean --if-exists`로 만들어서 기존 데이터를 덮어쓴다. 앱을 멈추고, 한 트랜잭션으로 복원한다(중간에 실패하면 아무것도 바뀌지 않는다).

```bash
docker compose stop app
```

```bash
gunzip -c backups/db-YYYY-MM-DD.sql.gz | docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" "$POSTGRES_DB"'
```

```bash
docker compose start app
```

**직원 계정 이전(아래 절) 전에 만든 백업**은 그대로 복원되지 않는다(`workers` 테이블이 걸려서 아무것도 바뀌지 않고 실패한다). 앱을 멈춘 뒤 먼저 `workers`를 지우고 복원한다. 새 버전을 계속 쓰려면 복원 후 이전 SQL을 다시 실행한다.

```bash
docker compose exec db sh -c 'psql -U "$POSTGRES_USER" "$POSTGRES_DB" -c "DROP TABLE IF EXISTS workers CASCADE"'
```

다른 서버의 덤프를 가져올 때는 `pg_dump --no-owner --no-privileges`로 받으면 계정 이름이 달라도 복원이 된다.

## DB 스키마 정리 (초대코드 제거 후 한 번)

이 프로젝트는 마이그레이션 도구 없이 `ddl-auto: update`만 쓰는데, 이 설정은 **컬럼을 지워주지 않는다.** 초대코드 기능을 없애면서 엔티티에서 `inviteCode`가 빠졌지만 DB의 `workplaces.invite_code`는 `NOT NULL`로 남아 있어서, 그대로 두면 **새 근무지를 만들 때 오류가 난다**(이미 있는 근무지는 영향 없음). 새 버전을 **배포한 뒤에** 한 번 실행한다. 배포 전에 지우면 옛 버전 앱이 그 컬럼을 읽다가 깨진다.

아래 명령은 `docker-compose.yml`이 있는 서버의 `~/app`에서 실행한다. 다른 폴더에서 실행하면 `no configuration file provided`가 난다.

```bash
cd ~/app
docker compose exec db sh -c 'psql -U "$POSTGRES_USER" "$POSTGRES_DB" -c "ALTER TABLE workplaces DROP COLUMN IF EXISTS invite_code"'
```

선택 사항 — 직원 셀프 출퇴근이 남긴 옛 활동 로그(`CLOCK_IN`/`CLOCK_OUT`)를 지운다. 안 지워도 앱은 정상 동작한다(조회가 전부 `RECORD_*`로 좁혀져 있다).

```bash
echo "DELETE FROM work_logs WHERE action IN ('CLOCK_IN', 'CLOCK_OUT')" | docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" "$POSTGRES_DB"'
```

**이 변경 이전에 만든 백업을 복원하면** `invite_code` 컬럼이 되살아난다. 복원 후 위 `ALTER TABLE`을 다시 실행해라.

## 직원 계정 이전 (한 번)

직원을 로그인 계정(`users`)에서 근무지별 이름(`workers`)으로 옮기는 버전부터는 `deploy/migrate-workers.sql`을 한 번 실행해야 한다. **직원 계정 행을 삭제하므로 백업 없이는 되돌릴 수 없다.** 이전하지 않은 DB에서는 새 앱이 `DB migration required` 로그를 남기고 기동하지 않으므로, push한 뒤 SQL을 실행할 때까지 사이트가 내려가 있다. 명령은 모두 서버의 `~/app`에서 실행한다.

1. **push 하기 전에** 백업하고, 7일 순환에 지워지지 않게 사본을 따로 둔다.

```bash
docker compose exec backup bash /usr/local/bin/backup.sh once
```

```bash
cp "$(ls -t backups/db-*.sql.gz | head -1)" ~/pre-workers.sql.gz
```

2. `main`에 push하고 Actions 배포가 끝나기를 기다린다. 이전 SQL 파일도 이때 `~/app`에 올라온다.

3. 기동에 실패해 재시작을 반복 중인 앱을 먼저 멈춘 뒤 이전한다. 한 트랜잭션이라 중간에 실패하면 아무것도 바뀌지 않는다.

```bash
docker compose stop app
```

```bash
docker compose exec -T db sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" "$POSTGRES_DB" -f -' < migrate-workers.sql
```

마지막에 `owners`, `workers`, `members`, `records`, `wage_total` 표가 나오면 성공이다.

4. 앱을 다시 띄우고 확인한다.

```bash
docker compose start app
```

```bash
docker compose logs --tail 30 app
```

되돌리려면: 앱을 멈추고 위 "복원" 절대로 `workers`를 지운 뒤 `~/pre-workers.sql.gz`를 복원하고, 이 변경 커밋을 revert해서 push한다. 이상이 없으면 사본(개인정보 포함)은 나중에 지운다.

이전 규칙: 직원 id는 그대로 유지된다. 한 직원이 여러 근무지에 있었으면 두 번째 근무지부터 새 id를 받는다. 한 근무지에 같은 이름이 둘이면 뒤쪽 이름에 `(아이디)`가 붙는다. 어느 근무지에도 소속과 기록이 없는 직원 계정은 그냥 삭제된다. 옛 `CLOCK_IN`/`CLOCK_OUT` 로그도 함께 삭제된다.

## 수동 재배포와 확인

서버에서 직접 (`~/app`):

```bash
docker compose pull app && docker compose up -d
```

로그 확인:

```bash
docker compose logs -f app
```

GitHub Actions 재실행: Actions 탭 → 해당 워크플로우 run → Re-run jobs.

`Caddyfile`은 배포 때 파일만 덮어쓰고 Caddy는 자동으로 다시 읽지 않는다. 내용을 바꿨다면 서버에서 `docker compose restart caddy`를 실행한다.
