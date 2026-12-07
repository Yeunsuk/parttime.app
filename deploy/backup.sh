#!/usr/bin/env bash
# DB를 하루 한 번 덤프해 /backups에 두고 최근 BACKUP_KEEP개(기본 7 = 일주일치)만 남긴다.
# 접속 정보는 PGHOST/PGUSER/PGPASSWORD/PGDATABASE 환경변수로 받는다(docker-compose.yml).
#   backup.sh        계속 돌면서 매일 BACKUP_HOUR시 이후에 한 번 백업 (실패하면 10분 뒤 재시도)
#   backup.sh once   지금 한 번 백업하고 끝낸다 (오늘 파일이 있으면 덮어쓴다)
# 전체를 main 함수로 감싼 이유: 배포가 이 파일을 덮어써도 실행 중인 bash가 반쯤 바뀐
# 파일을 읽지 않게 한다.
set -u

main() {
  local dir="${BACKUP_DIR:-/backups}"
  local keep="${BACKUP_KEEP:-7}"
  local hour="${BACKUP_HOUR:-4}"
  mkdir -p "$dir"

  if [ "${1:-}" = "once" ]; then
    backup_once "$dir" "$keep"
    return
  fi

  while true; do
    # 오늘 백업이 없고 지정 시각이 지났으면 백업. 백업이 하나도 없으면(첫 기동) 바로 만든다.
    if [ ! -f "$dir/db-$(date +%F).sql.gz" ]; then
      if [ "$(date +%H)" -ge "$hour" ] || ! ls "$dir"/db-*.sql.gz >/dev/null 2>&1; then
        backup_once "$dir" "$keep"
      fi
    fi
    sleep 600
  done
}

backup_once() {
  local dir="$1" keep="$2"
  local final="$dir/db-$(date +%F).sql.gz"
  local tmp="$final.tmp"

  # --clean --if-exists: 데이터가 이미 있는 DB에도 그대로 복원(덮어쓰기)할 수 있게 한다.
  # 임시 파일에 받아 검증한 뒤 이름을 바꾸므로, 실패한 덤프가 정상 백업을 덮어쓰지 않는다.
  if pg_dump --no-owner --no-privileges --clean --if-exists -Z 6 -f "$tmp" && gzip -t "$tmp"; then
    mv -f "$tmp" "$final"
    echo "[backup] OK $final ($(du -h "$final" | cut -f1))"
    # 날짜가 아니라 개수로 지운다 — 백업이 며칠 실패해도 남아있는 정상본이 시간이 지났다고 사라지지 않는다.
    ls -1 "$dir"/db-*.sql.gz | sort -r | tail -n +"$((keep + 1))" | xargs -r rm -f --
  else
    rm -f "$tmp"
    echo "[backup] FAILED $(date '+%F %T') — 다음 주기에 다시 시도한다" >&2
    return 1
  fi
}

main "$@"
