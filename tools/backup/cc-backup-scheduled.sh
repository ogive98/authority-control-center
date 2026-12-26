#!/usr/bin/env bash
# Sauvegarde chiffrée planifiée du Control Center (L23, CC-ADR-033 — runbook BACKUP-RESTORE.md).
# Enveloppe de tools/backup/cc-backup.sh pour une exécution cron/systemd :
#   - phrase secrète lue depuis CC_BACKUP_PASSPHRASE_FILE (0600, jamais en argument) ou CC_BACKUP_PASSPHRASE ;
#   - verrou exclusif dans CC_BACKUP_DIR (.cc-backup.lock) contre les exécutions concurrentes ;
#   - contrôle de l'empreinte SHA-256 et du manifeste produits ;
#   - rétention bornée des archives (CC_BACKUP_KEEP_COUNT / CC_BACKUP_KEEP_DAYS) ;
#   - manifeste non secret backup-run-*.json dans CC_SLO_STATUS_DIR (statut OK/FAILED/LOCKED).
#
#   CC_BACKUP_DIR=/var/backups/authority-cc \
#   CC_BACKUP_PASSPHRASE_FILE=/etc/authority-cc/backup.passphrase \
#   CC_DB_NAME=authority_cc CC_SLO_STATUS_DIR=/var/lib/authority-cc/ops-status \
#   CC_PG_CONTAINER=authority-control-center-db CC_PG_PASSWORD='…' \
#     tools/backup/cc-backup-scheduled.sh
#
# Codes de sortie : 0 OK, 2 échec, 3 verrou déjà détenu (LOCKED).
set -uo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exit_code_failed=2
exit_code_locked=3

started_epoch="$(date +%s)"
started_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
run_stamp="$(date -u +%Y%m%dT%H%M%SZ)"
run_id="${run_stamp}-$$"

backup_dir="${CC_BACKUP_DIR:-}"
status_dir="${CC_SLO_STATUS_DIR:-}"
db_name="${CC_DB_NAME:-}"
keep_count="${CC_BACKUP_KEEP_COUNT:-14}"
keep_days="${CC_BACKUP_KEEP_DAYS:-30}"
prune_enabled="${CC_BACKUP_PRUNE_ENABLED:-true}"

archive_file=""
archive_sha=""
size_bytes=""
schema_version=""
audit_head=""
checksum_verified="false"
retained_archives="0"
pruned_archives="0"
run_file=""
lock_dir=""
lock_held="0"
passphrase=""

cleanup() {
    if [ "${lock_held}" = "1" ] && [ -n "${lock_dir}" ]; then
        rmdir "${lock_dir}" 2>/dev/null || true
    fi
    unset passphrase CC_BACKUP_PASSPHRASE 2>/dev/null || true
}
trap cleanup EXIT

write_run_manifest() {
    local status="$1" exit_code="$2" error_code="$3"
    [ -n "${status_dir}" ] || return 0
    mkdir -p "${status_dir}" 2>/dev/null || return 0
    local finished_at finished_epoch duration_ms
    finished_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    finished_epoch="$(date +%s)"
    duration_ms="$(((finished_epoch - started_epoch) * 1000))"
    local archive_json="null" error_json="null" sha_json="null" size_json="null"
    local schema_json="null" head_json="null" db_json="null"
    [ -n "${archive_file}" ] && archive_json="\"${archive_file}\""
    [ -n "${error_code}" ] && error_json="\"${error_code}\""
    [ -n "${archive_sha}" ] && sha_json="\"${archive_sha}\""
    [ -n "${size_bytes}" ] && size_json="${size_bytes}"
    [ -n "${schema_version}" ] && schema_json="${schema_version}"
    [ -n "${audit_head}" ] && head_json="${audit_head}"
    [ -n "${db_name}" ] && db_json="\"${db_name}\""
    run_file="${status_dir}/backup-run-${run_id}.json"
    cat > "${run_file}" <<EOF
{
  "runId": "${run_id}",
  "startedAt": "${started_at}",
  "finishedAt": "${finished_at}",
  "status": "${status}",
  "exitCode": ${exit_code},
  "errorCode": ${error_json},
  "archiveFile": ${archive_json},
  "sha256": ${sha_json},
  "sizeBytes": ${size_json},
  "schemaVersion": ${schema_json},
  "auditHeadSequence": ${head_json},
  "durationMs": ${duration_ms},
  "checksumVerified": ${checksum_verified},
  "retainedArchives": ${retained_archives},
  "prunedArchives": ${pruned_archives},
  "database": ${db_json}
}
EOF
    chmod 644 "${run_file}" 2>/dev/null || true
}

fail() {
    local code="$1"
    write_run_manifest "FAILED" "${exit_code_failed}" "${code}"
    echo "BACKUP_RUN_FAILED code=${code} exit=${exit_code_failed}" >&2
    exit "${exit_code_failed}"
}

[ -n "${backup_dir}" ] || fail "BACKUP_DIR_MISSING"
[ -n "${db_name}" ] || fail "DB_NAME_MISSING"
[[ "${db_name}" =~ ^[A-Za-z0-9._-]+$ ]] || fail "DB_NAME_INVALID"
[[ "${keep_count}" =~ ^[0-9]+$ ]] && [ "${keep_count}" -ge 1 ] || fail "KEEP_COUNT_INVALID"
[[ "${keep_days}" =~ ^[0-9]+$ ]] || fail "KEEP_DAYS_INVALID"
[[ "${prune_enabled}" == "true" || "${prune_enabled}" == "false" ]] || fail "PRUNE_FLAG_INVALID"

if [ -n "${CC_BACKUP_PASSPHRASE_FILE:-}" ]; then
    [ -f "${CC_BACKUP_PASSPHRASE_FILE}" ] || fail "PASSPHRASE_FILE_MISSING"
    [ -r "${CC_BACKUP_PASSPHRASE_FILE}" ] || fail "PASSPHRASE_FILE_UNREADABLE"
    passphrase="$(tr -d '\r\n' < "${CC_BACKUP_PASSPHRASE_FILE}")"
elif [ -n "${CC_BACKUP_PASSPHRASE:-}" ]; then
    passphrase="${CC_BACKUP_PASSPHRASE}"
else
    fail "PASSPHRASE_MISSING"
fi
[ "${#passphrase}" -ge 12 ] || fail "PASSPHRASE_TOO_SHORT"

mkdir -p "${backup_dir}" 2>/dev/null || fail "BACKUP_DIR_UNWRITABLE"
lock_dir="${backup_dir}/.cc-backup.lock"
if ! mkdir "${lock_dir}" 2>/dev/null; then
    write_run_manifest "LOCKED" "${exit_code_locked}" "LOCKED"
    echo "BACKUP_RUN_LOCKED code=LOCKED exit=${exit_code_locked}" >&2
    exit "${exit_code_locked}"
fi
lock_held="1"

backup_output=""
if ! backup_output="$(CC_BACKUP_PASSPHRASE="${passphrase}" CC_BACKUP_DIR="${backup_dir}" CC_DB_NAME="${db_name}" \
    CC_SLO_STATUS_DIR="${status_dir}" bash "${script_dir}/cc-backup.sh" 2>&1)"; then
    unset passphrase
    printf '%s\n' "${backup_output}" >&2
    fail "BACKUP_FAILED"
fi
unset passphrase

archive_path="$(printf '%s\n' "${backup_output}" | sed -n 's/^BACKUP_OK file=//p' | head -n 1)"
[ -n "${archive_path}" ] && [ -f "${archive_path}" ] || fail "BACKUP_OUTPUT_INVALID"
[ -f "${archive_path}.sha256" ] || fail "CHECKSUM_FILE_MISSING"
[ -f "${archive_path}.json" ] || fail "MANIFEST_MISSING"
manifest="${archive_path}.json"

manifest_line() {
    sed -n "s/^[[:space:]]*\"$1\"[[:space:]]*:[[:space:]]*\"\\([^\"]*\\)\".*/\\1/p" "${manifest}" | head -n 1
}
manifest_number() {
    sed -n "s/^[[:space:]]*\"$1\"[[:space:]]*:[[:space:]]*\\([0-9][0-9]*\\).*/\\1/p" "${manifest}" | head -n 1
}

archive_file="$(manifest_line "file")"
[[ "${archive_file}" =~ ^[A-Za-z0-9._-]+$ ]] || fail "MANIFEST_INVALID"
[ "${archive_file}" = "$(basename "${archive_path}")" ] || fail "MANIFEST_INVALID"
declared_database="$(manifest_line "database")"
[ "${declared_database}" = "${db_name}" ] || fail "MANIFEST_INVALID"
schema_version="$(manifest_line "schemaVersion")"
[[ "${schema_version}" =~ ^[0-9]+$ ]] || fail "MANIFEST_INVALID"
audit_head="$(manifest_number "auditHeadSequence")"
[[ "${audit_head}" =~ ^[0-9]+$ ]] || fail "MANIFEST_INVALID"
size_bytes="$(manifest_number "sizeBytes")"
[[ "${size_bytes}" =~ ^[0-9]+$ ]] || fail "MANIFEST_INVALID"
declared_sha="$(manifest_line "sha256")"
[[ "${declared_sha}" =~ ^[0-9a-f]{64}$ ]] || fail "MANIFEST_INVALID"
checksum_file_sha="$(cut -d' ' -f1 "${archive_path}.sha256" | head -n 1)"
actual_sha="$(sha256sum "${archive_path}" | awk '{print $1}')"
[ "${declared_sha}" = "${checksum_file_sha}" ] && [ "${declared_sha}" = "${actual_sha}" ] || fail "CHECKSUM_MISMATCH"
archive_sha="${actual_sha}"
checksum_verified="true"

if [ "${prune_enabled}" = "true" ]; then
    shopt -s nullglob
    archives=( "${backup_dir}"/cc-backup-"${db_name}"-*.pgpa )
    shopt -u nullglob
    total="${#archives[@]}"
    if [ "${total}" -gt "${keep_count}" ]; then
        excess="$((total - keep_count))"
        for ((index = 0; index < excess; index++)); do
            candidate="${archives[${index}]}"
            [ "$(basename "${candidate}")" = "${archive_file}" ] && continue
            eligible="1"
            if [ "${keep_days}" -gt 0 ]; then
                eligible="0"
                if [ -n "$(find "${candidate}" -maxdepth 0 -mtime +"${keep_days}" -print 2>/dev/null)" ]; then
                    eligible="1"
                fi
            fi
            if [ "${eligible}" = "1" ]; then
                rm -f -- "${candidate}" "${candidate}.sha256" "${candidate}.json"
                pruned_archives="$((pruned_archives + 1))"
            fi
        done
    fi
fi
shopt -s nullglob
archives=( "${backup_dir}"/cc-backup-"${db_name}"-*.pgpa )
shopt -u nullglob
retained_archives="${#archives[@]}"

write_run_manifest "OK" 0 ""
echo "BACKUP_RUN_OK run=${run_id} archive=${archive_file} sha256=${archive_sha} schema=${schema_version} auditHead=${audit_head} retained=${retained_archives} pruned=${pruned_archives}"
[ -n "${status_dir}" ] && echo "  manifest=${run_file}"
echo "  Archive chiffrée et manifeste planifié ; contrôle complet : tools/backup/cc-restore.sh sur base jetable (runbook BACKUP-RESTORE.md)"
