#!/usr/bin/env bash
# 최신 DB 덤프를 gpg(AES256, 암호문구 방식)로 암호화해서 일주일에 한 번 디스코드 웹훅으로 보낸다.
# 덤프는 backup.sh가 만들고, 여기서는 /backups를 읽어서 보내기만 한다. 컨테이너를 따로 둔 것은
# postgres 이미지에 curl이 없기 때문이고, 전송이 실패하거나 멈춰도 백업 루프에는 영향이 없다.
#   backup-send.sh        계속 돌면서 마지막 전송 성공 후 7일이 지났으면 보낸다 (실패하면 1시간 뒤 재시도)
#   backup-send.sh once   지금 바로 한 번 보내고 끝낸다
# 덤프에는 비밀번호 해시와 개인정보가 있다 — 암호화하고 복호화까지 확인한 파일만 보낸다.
# 웹훅 URL과 암호문구는 로그와 프로세스 인자에 남기지 않는다 (set -x 금지).
# 전체를 main 함수로 감싼 이유: 배포가 이 파일을 덮어써도 실행 중인 bash가 반쯤 바뀐
# 파일을 읽지 않게 한다.
set -u

main() {
  DIR="${BACKUP_DIR:-/backups}"
  INTERVAL="${SEND_INTERVAL_SECONDS:-604800}"     # 7일
  RETRY="${SEND_RETRY_SECONDS:-3600}"             # 실패 후 다음 시도까지
  CHECK="${SEND_CHECK_SECONDS:-600}"
  STALE="${STALE_DUMP_SECONDS:-129600}"           # 36시간 넘게 새 덤프가 없으면 덤프 실패로 본다
  MAX_BYTES="${DISCORD_MAX_BYTES:-20971520}"      # 디스코드 기본 첨부 한도 20MiB

  # .env를 Windows에서 고치면 줄 끝에 CR이 붙을 수 있다.
  URL="${DISCORD_WEBHOOK_URL:-}"; URL="${URL%$'\r'}"
  PASS="${BACKUP_PASSPHRASE:-}"; PASS="${PASS%$'\r'}"
  unset DISCORD_WEBHOOK_URL BACKUP_PASSPHRASE     # curl/gpg의 환경변수로 물려주지 않는다

  # 상태는 파일이 기준이다. 파일을 못 쓸 때(디스크 가득 등)만 메모리에 둬서 같은 요청을 반복하지 않는다.
  MEM_SUCCESS=0
  MEM_FAILURE=0
  declare -gA MEM_NOTIFIED=()

  local missing=""
  [ -n "$URL" ] || missing="DISCORD_WEBHOOK_URL"
  [ -n "$PASS" ] || missing="${missing:+$missing, }BACKUP_PASSPHRASE"
  if [ -n "$missing" ]; then
    log "설정 없음($missing) — 디스코드 전송을 건너뛴다. 로컬 백업에는 영향 없음."
    [ "${1:-}" = "once" ] && return 1
    # 종료하면 restart 정책 때문에 계속 재시작한다. 값을 넣으면 컨테이너가 다시 만들어진다.
    exec sleep infinity
  fi
  case "$URL" in
    *[\"\\[:space:]]*)
      log "DISCORD_WEBHOOK_URL에 공백이나 따옴표가 있다 — 전송을 건너뛴다."
      [ "${1:-}" = "once" ] && return 1
      exec sleep infinity ;;
  esac

  if [ "${1:-}" = "once" ]; then
    (
      flock -w 600 9 || { log "다른 전송이 끝나지 않는다."; exit 1; }
      send_latest
    ) 9>"$DIR/.discord-lock"
    return
  fi

  log "전송 대기 시작 (간격 ${INTERVAL}초)"
  while true; do
    { flock -n 9 && cycle; } 9>"$DIR/.discord-lock"
    sleep "$CHECK"
  done
}

log() { echo "[backup-send] $(date '+%F %T') $*"; }

# 상태 파일: 내용은 epoch 초. 없거나 깨졌으면 0.
read_time() {
  local v=""
  [ -f "$DIR/$1" ] && v="$(cat "$DIR/$1")"
  [[ "$v" =~ ^[0-9]+$ ]] && echo "$v" || echo 0
}

write_time() {
  { date +%s > "$DIR/$1.tmp" && mv -f "$DIR/$1.tmp" "$DIR/$1"; } && return 0
  log "상태 파일을 쓰지 못했다: $1"
  return 1
}

later() { [ "$1" -gt "$2" ] && echo "$1" || echo "$2"; }

recently_failed() {
  local last
  last="$(later "$(read_time .discord-last-failure)" "$MEM_FAILURE")"
  [ $(( $(date +%s) - last )) -lt "$RETRY" ]
}

record_failure() {
  write_time .discord-last-failure || MEM_FAILURE="$(date +%s)"
}

# gzip 검사를 통과하는 가장 최신 덤프. backup.sh가 만드는 이름만 본다(.tmp 제외).
latest_dump() {
  local files=("$DIR"/db-????-??-??.sql.gz) i
  for (( i=${#files[@]}-1; i>=0; i-- )); do
    if [ -f "${files[i]}" ] && gzip -t "${files[i]}" 2>/dev/null; then
      echo "${files[i]}"
      return 0
    fi
  done
  return 1
}

# 웹훅 URL은 인자 대신 표준입력(curl 설정)으로 넘긴다. HTTP 상태코드를 출력한다.
# curl의 오류 메시지는 URL이 섞일 수 있어 버리고 종료코드만 남긴다.
discord_post() {
  local code rc
  code="$(printf 'url = "%s"\n' "$URL" \
    | curl --config - --silent --output /dev/null --write-out '%{http_code}' \
        --url-query wait=true --connect-timeout 20 --max-time 300 "$@" 2>/dev/null)"
  rc=$?
  [ "$rc" -eq 0 ] || log "curl 실패 (종료코드 $rc)" >&2
  echo "${code:-000}"
  [ "$rc" -eq 0 ] && [[ "$code" == 2?? ]]
}

# 문제당 한 번만 텍스트로 알린다. 해결되면 clear_notice로 지워 다음 번에 다시 알린다.
notify_once() {
  local key="$1" text="$2" code
  [ -f "$DIR/.discord-notified-$key" ] && return 0
  [ -n "${MEM_NOTIFIED[$key]:-}" ] && return 0
  recently_failed && return 0
  if code="$(discord_post --form-string "payload_json={\"content\":\"$text\"}")"; then
    write_time ".discord-notified-$key" || MEM_NOTIFIED[$key]=1
    log "알림 전송: $key"
  else
    record_failure
    log "알림 전송 실패 (HTTP $code)"
  fi
}

clear_notice() {
  unset "MEM_NOTIFIED[$1]"
  rm -f "$DIR/.discord-notified-$1"
}

# $1을 $2로 암호화하고, 다시 풀어서 원본과 같은지 확인한다.
encrypt() {
  local src="$1" dst="$2" home rc
  home="$(mktemp -d)" || return 1
  gpg_run "$home" --symmetric --cipher-algo AES256 --compress-algo none --output "$dst" "$src" \
    && [ -s "$dst" ] \
    && gpg_run "$home" --decrypt "$dst" | cmp -s - "$src"
  rc=$?
  GNUPGHOME="$home" gpgconf --kill gpg-agent >/dev/null 2>&1
  rm -rf "$home"
  return "$rc"
}

gpg_run() {
  local home="$1"
  shift
  GNUPGHOME="$home" gpg --batch --no-tty --quiet --no-symkey-cache \
    --pinentry-mode loopback --passphrase-fd 3 "$@" 3<<<"$PASS"
}

send_latest() {
  local dump work rc
  if ! dump="$(latest_dump)"; then
    log "보낼 덤프가 없다."
    return 1
  fi
  work="$(mktemp -d)" || return 1
  send_dump "$dump" "$work"
  rc=$?
  rm -rf "$work"
  return "$rc"
}

send_dump() {
  local dump="$1" work="$2" name day size human enc code
  name="$(basename "$dump")"
  day="${name#db-}"; day="${day%.sql.gz}"
  enc="$work/$name.gpg"

  # 전송 중에 backup.sh가 같은 날짜 파일을 덮어써도 영향이 없게 복사해서 쓴다.
  if ! cp "$dump" "$work/$name" || ! encrypt "$work/$name" "$enc"; then
    log "암호화 실패 — 전송하지 않는다 ($name)"
    record_failure
    return 1
  fi

  size="$(stat -c %s "$enc")"
  human="$(numfmt --to=iec-i --suffix=B "$size")"
  if [ "$size" -gt "$MAX_BYTES" ]; then
    log "용량 초과 — 전송하지 않는다 ($name, $human)"
    notify_once toobig "parttime DB 백업을 보내지 못했습니다: 용량 초과. 백업 날짜 $day, 크기 $human. 서버에서 직접 받아 두세요."
    record_failure
    return 1
  fi

  if code="$(discord_post \
      --form-string "payload_json={\"content\":\"parttime DB 백업 — 날짜 $day, 크기 $human (암호화됨)\"}" \
      --form "files[0]=@$enc;type=application/octet-stream")"; then
    write_time .discord-last-success || MEM_SUCCESS="$(date +%s)"
    rm -f "$DIR/.discord-last-failure"
    MEM_FAILURE=0
    clear_notice toobig
    log "전송 성공 ($name, $human)"
    return 0
  fi

  log "전송 실패 (HTTP $code, $name)"
  [ "$code" = 413 ] && notify_once toobig "parttime DB 백업을 보내지 못했습니다: 디스코드 용량 초과. 백업 날짜 $day, 크기 $human."
  record_failure
  return 1
}

cycle() {
  local now dump last
  now="$(date +%s)"

  if ! dump="$(latest_dump)"; then
    # 첫 기동 직후에는 backup 컨테이너가 아직 첫 덤프를 만드는 중일 수 있다.
    [ "$SECONDS" -ge "$STALE" ] && notify_once stale "parttime DB 덤프 실패: 서버에 백업 파일이 없습니다."
    return 0
  fi

  if [ $(( now - $(stat -c %Y "$dump") )) -gt "$STALE" ]; then
    local day="${dump##*/db-}"
    notify_once stale "parttime DB 덤프 실패: 새 백업이 만들어지지 않고 있습니다. 마지막 정상 백업 ${day%.sql.gz}, 크기 $(numfmt --to=iec-i --suffix=B "$(stat -c %s "$dump")")."
  else
    clear_notice stale
  fi

  last="$(later "$(read_time .discord-last-success)" "$MEM_SUCCESS")"
  [ $(( now - last )) -ge "$INTERVAL" ] || return 0
  recently_failed && return 0
  send_latest
}

main "$@"
