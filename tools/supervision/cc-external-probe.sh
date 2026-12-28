#!/usr/bin/env bash
# Sonde externe hors processus du Control Center (L24, CC-ADR-034 — runbook EXTERNAL-SUPERVISION.md).
# Exécutée par systemd ou cron, elle interroge l'URL publique de santé, mesure la latence,
# dépose un manifeste non secret external-probe-*.json dans CC_EXTERNAL_STATUS_DIR (ou CC_SLO_STATUS_DIR)
# et, sur UP uniquement, peut pinguer une URL de chien de garde (CC_EXTERNAL_HEARTBEAT_URL).
# Aucune URL complète (requête, jeton) n'est journalisée ni persistée ; seule l'origine/structure est gardée.
#
#   CC_EXTERNAL_STATUS_DIR=/var/lib/authority-cc/ops-status \
#   CC_EXTERNAL_PROBE_URL=https://control.example.invalid/control/v1/health \
#   CC_EXTERNAL_PROBE_ID=prod-eu-1 \
#     tools/supervision/cc-external-probe.sh
#
# Codes de sortie : 0 sonde exécutée (UP ou DOWN enregistré), 2 échec de configuration/écriture.
set -uo pipefail

probe_url="${CC_EXTERNAL_PROBE_URL:-http://127.0.0.1:8081/control/v1/health}"
status_dir="${CC_EXTERNAL_STATUS_DIR:-${CC_SLO_STATUS_DIR:-}}"
probe_id="${CC_EXTERNAL_PROBE_ID:-default}"
timeout_s="${CC_EXTERNAL_PROBE_TIMEOUT_SECONDS:-5}"
expected_status="${CC_EXTERNAL_PROBE_EXPECTED_STATUS:-200}"
keep_count="${CC_EXTERNAL_PROBE_KEEP_COUNT:-2880}"
heartbeat_url="${CC_EXTERNAL_HEARTBEAT_URL:-}"

started_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
run_stamp="$(date -u +%Y%m%dT%H%M%SZ)"
run_id="${run_stamp}-$$"

fail() {
    local code="$1"
    echo "EXTERNAL_PROBE_FAILED code=${code} exit=2" >&2
    exit 2
}

json_escape() {
    printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | tr '\n\r' '  '
}

[ -n "${status_dir}" ] || fail "STATUS_DIR_MISSING"
[[ "${probe_id}" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$ ]] || fail "PROBE_ID_INVALID"
[[ "${timeout_s}" =~ ^[0-9]+$ ]] && [ "${timeout_s}" -ge 1 ] && [ "${timeout_s}" -le 60 ] || fail "TIMEOUT_INVALID"
[[ "${expected_status}" =~ ^[1-5][0-9][0-9]$ ]] || fail "EXPECTED_STATUS_INVALID"
[[ "${keep_count}" =~ ^[0-9]+$ ]] && [ "${keep_count}" -ge 1 ] || fail "KEEP_COUNT_INVALID"
[[ "${probe_url}" =~ ^https?://[^[:space:]]+$ ]] || fail "INVALID_TARGET"
if [ -n "${heartbeat_url}" ] && ! [[ "${heartbeat_url}" =~ ^https?://[^[:space:]]+$ ]]; then
    fail "INVALID_HEARTBEAT_URL"
fi

mkdir -p "${status_dir}" 2>/dev/null || fail "STATUS_DIR_UNWRITABLE"
[ -w "${status_dir}" ] || fail "STATUS_DIR_UNWRITABLE"

sanitized_target="$(printf '%s' "${probe_url}" | sed -E 's|^([a-zA-Z][a-zA-Z0-9+.-]*://)([^/@]*@)?|\1|; s|\?.*$||; s|#.*$||')"
umask 077

http_code="000"
time_total="0"
curl_output="$(curl -sS -o /dev/null --max-time "${timeout_s}" -w '%{http_code} %{time_total}' "${probe_url}" 2>/dev/null)"
curl_rc=$?
if [[ "${curl_output}" =~ ^([0-9]{3})[[:space:]]+([0-9]+([.][0-9]+)?)$ ]]; then
    http_code="${BASH_REMATCH[1]}"
    time_total="${BASH_REMATCH[2]}"
fi

http_status="null"
error_code="null"
heartbeat_status="DISABLED"
if [ -n "${heartbeat_url}" ]; then
    heartbeat_status="SKIPPED"
fi

if [ "${curl_rc}" -ne 0 ]; then
    probe_status="DOWN"
    if [ "${curl_rc}" -eq 28 ]; then
        error_code='"TIMEOUT"'
    elif [ "${curl_rc}" -eq 5 ] || [ "${curl_rc}" -eq 6 ] || [ "${curl_rc}" -eq 7 ]; then
        error_code='"CONNECTION_FAILED"'
    else
        error_code='"CURL_FAILED"'
    fi
elif [ "${http_code}" = "${expected_status}" ]; then
    probe_status="UP"
    http_status="${http_code}"
else
    probe_status="DOWN"
    if [[ "${http_code}" =~ ^[0-9]{3}$ ]]; then
        http_status="${http_code}"
        error_code='"HTTP_STATUS"'
    else
        error_code='"INVALID_RESPONSE"'
    fi
fi

latency_ms="$(awk -v t="${time_total}" 'BEGIN { if (t == "") t = 0; printf "%d", t * 1000 }' 2>/dev/null || echo 0)"
[[ "${latency_ms}" =~ ^[0-9]+$ ]] || latency_ms="0"

if [ "${probe_status}" = "UP" ] && [ -n "${heartbeat_url}" ]; then
    if curl -sS -o /dev/null --max-time "${timeout_s}" "${heartbeat_url}" >/dev/null 2>&1; then
        heartbeat_status="OK"
    else
        heartbeat_status="FAILED"
    fi
fi

finished_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
manifest_name="external-probe-${run_id}.json"
manifest_path="${status_dir}/${manifest_name}"
tmp_path="${status_dir}/.external-probe-${run_id}.tmp"
escaped_target="$(json_escape "${sanitized_target}")"
cat > "${tmp_path}" 2>/dev/null <<JSON || fail "MANIFEST_WRITE_FAILED"
{
  "runId": "${run_id}",
  "probeId": "${probe_id}",
  "checkedAt": "${started_at}",
  "finishedAt": "${finished_at}",
  "status": "${probe_status}",
  "httpStatus": ${http_status},
  "latencyMs": ${latency_ms},
  "errorCode": ${error_code},
  "target": "${escaped_target}",
  "heartbeatStatus": "${heartbeat_status}"
}
JSON
chmod 600 "${tmp_path}" 2>/dev/null || true
mv -f "${tmp_path}" "${manifest_path}" 2>/dev/null || fail "MANIFEST_WRITE_FAILED"

shopt -s nullglob
probe_files=( "${status_dir}"/external-probe-*.json )
shopt -u nullglob
file_total="${#probe_files[@]}"
if [ "${file_total}" -gt "${keep_count}" ]; then
    IFS=$'\n' sorted_files=($(printf '%s\n' "${probe_files[@]}" | LC_ALL=C sort))
    unset IFS
    excess="$((file_total - keep_count))"
    for ((index = 0; index < excess; index++)); do
        rm -f -- "${sorted_files[${index}]}" 2>/dev/null || true
    done
fi

if [ "${probe_status}" = "UP" ]; then
    echo "EXTERNAL_PROBE_UP probe=${probe_id} target=${sanitized_target} status=${http_status} latencyMs=${latency_ms} heartbeat=${heartbeat_status} manifest=${manifest_name}"
else
    echo "EXTERNAL_PROBE_DOWN probe=${probe_id} target=${sanitized_target} status=${http_status} error=${error_code//\"/} heartbeat=${heartbeat_status} manifest=${manifest_name}"
fi
exit 0
