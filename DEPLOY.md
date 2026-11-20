# Deploy

`main`에 push하면 GitHub Actions가 이미지를 빌드해 GHCR에 올리고, SSH로 서버에 접속해 `docker compose`로 재기동한다. 서버에서 직접 빌드하는 과정은 없고, 서버에는 git도 러너도 필요 없다.

## 흐름

1. `.github/workflows/deploy.yml` `build-and-push` job
   - Flutter 웹 빌드 (`front/`, `--dart-define=API_BASE_URL=<secret>`)
   - 빌드 결과를 `back/web-flutter/`에 스테이징
   - Docker 이미지 빌드 (context `./back`) 후 GHCR(`ghcr.io/<owner>/<repo>`, 소문자)로 push
2. `deploy` job (`needs: build-and-push`)
   - `deploy/docker-compose.yml`, `deploy/Caddyfile`을 서버의 `~/app/`로 복사
   - `docker compose pull app && docker compose up -d` — 앱 이미지만 새로 받고, 바뀐 컨테이너만 재시작

## 서버 구성 (`deploy/`)

한 대의 서버에서 컨테이너 세 개가 돈다. 호스트명, 도메인, 이미지 경로, 비밀값은 전부 서버의 `.env`에서 읽고 레포에는 값이 없다.

| 서비스 | 역할 |
|---|---|
| `caddy` | 80/443 수신, Let's Encrypt 인증서 자동 발급/갱신, `app`으로 프록시 |
| `app` | Spring Boot (Flutter 웹 정적 파일도 같이 서빙) |
| `db` | PostgreSQL 16 — 포트를 밖에 열지 않고 compose 내부망에서만 접근 |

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

백업:

```bash
docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB"' > backup.sql
```

복원 (빈 DB에, 앱을 띄우기 전에):

```bash
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" "$POSTGRES_DB"' < backup.sql
```

`~/app`에서 실행한다. 다른 서버에서 덤프를 가져올 때는 `pg_dump --no-owner --no-privileges`로 받으면 계정 이름이 달라도 복원이 된다.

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
