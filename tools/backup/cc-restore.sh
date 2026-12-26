#!/usr/bin/env bash
# Restauration d'une sauvegarde du Control Center (runbook docs/runbooks/BACKUP-RESTORE.md).
#   tools/backup/cc-restore.sh <archive.pgpa> <base_cible_vide>
# La base cible doit exister et être vide (propriétaire cc_migrator en production) : le script ne
# supprime jamais de données. La phrase secrète est fournie par CC_BACKUP_PASSPHRASE_FILE (fichier
# 0600, recommandé) ou CC_BACKUP_PASSPHRASE.
# Après restauration : relancer tools/db/roles.sql, puis « java -jar <jar> --verify-audit ».
set -euo pipefail

archive="${1:?usage : cc-restore.sh <archive.pgpa> <base_cible_vide>}"
target="${2:?usage : cc-restore.sh <archive.pgpa> <base_cible_vide>}"
if [ -n "${CC_BACKUP_PASSPHRASE_FILE:-}" ]; then
    [ -f "${CC_BACKUP_PASSPHRASE_FILE}" ] || { echo "Fichier de phrase secrète introuvable : ${CC_BACKUP_PASSPHRASE_FILE}" >&2; exit 1; }
    [ -r "${CC_BACKUP_PASSPHRASE_FILE}" ] || { echo "Fichier de phrase secrète illisible : ${CC_BACKUP_PASSPHRASE_FILE}" >&2; exit 1; }
    CC_BACKUP_PASSPHRASE="$(tr -d '\r\n' < "${CC_BACKUP_PASSPHRASE_FILE}")"
fi
: "${CC_BACKUP_PASSPHRASE:?CC_BACKUP_PASSPHRASE ou CC_BACKUP_PASSPHRASE_FILE est requis}"
[ -f "${archive}" ] || { echo "Archive introuvable : ${archive}" >&2; exit 1; }
[ -f "${archive}.sha256" ] || { echo "Empreinte absente : ${archive}.sha256" >&2; exit 1; }
[ -f "${archive}.json" ] || { echo "Manifeste absent : ${archive}.json" >&2; exit 1; }

started_epoch="$(date +%s)"
work="$(mktemp -d)"
chmod 700 "${work}"
trap 'rm -rf "${work}"' EXIT

expected="$(cut -d' ' -f1 "${archive}.sha256")"
actual="$(sha256sum "${archive}" | cut -d' ' -f1)"
[ "${expected}" = "${actual}" ] || { echo "CHECKSUM_MISMATCH ${archive}" >&2; exit 1; }
echo "CHECKSUM_OK ${actual}"

gpg --batch --yes --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "${archive}" \
    3< <(printf '%s' "${CC_BACKUP_PASSPHRASE}") > "${work}/backup.tar" 2> "${work}/gpg.log" \
    || { echo "DECRYPT_FAILED $(cat "${work}/gpg.log" | tail -1)" >&2; exit 1; }
unset CC_BACKUP_PASSPHRASE
tar -C "${work}" -xf "${work}/backup.tar"
for member in database.dump audit-head-sequence audit-head-hash schema-version; do
    [ -f "${work}/${member}" ] || { echo "Archive incomplète : ${member}" >&2; exit 1; }
done

run_sql_target() {
    if [ -n "${CC_PG_CONTAINER:-}" ]; then
        docker exec -i -e "PGPASSWORD=${CC_PG_PASSWORD:-}" "${CC_PG_CONTAINER}" \
            psql -U "${CC_PG_ADMIN_USER:-postgres}" -d "${target}" -At -v ON_ERROR_STOP=1 -c "$1"
    else
        psql -d "${target}" -At -v ON_ERROR_STOP=1 -c "$1"
    fi
}

tables="$(run_sql_target "select count(*) from pg_tables where schemaname = 'public'")"
[ "${tables}" = "0" ] || { echo "REFUSED: ${target} contient ${tables} tables — la base cible doit être vide" >&2; exit 1; }

restore_user="${CC_PG_RESTORE_USER:-${CC_PG_ADMIN_USER:-postgres}}"
restore_password="${CC_PG_RESTORE_PASSWORD:-${CC_PG_PASSWORD:-}}"
if [ -n "${CC_PG_CONTAINER:-}" ]; then
    docker exec -i -e "PGPASSWORD=${restore_password}" "${CC_PG_CONTAINER}" \
        pg_restore -U "${restore_user}" -d "${target}" --no-owner --no-privileges --exit-on-error \
        < "${work}/database.dump"
else
    pg_restore -d "${target}" --no-owner --no-privileges --exit-on-error < "${work}/database.dump"
fi

sequence="$(cat "${work}/audit-head-sequence")"
hash="$(cat "${work}/audit-head-hash")"
if [ "${sequence}" = "0" ]; then
    anchored="$(run_sql_target "select count(*) from cc_audit_event")"
    [ "${anchored}" = "0" ] || { echo "AUDIT_HEAD_MISMATCH: audit non vide dans une sauvegarde sans tête" >&2; exit 1; }
else
    anchored="$(run_sql_target "select count(*) from cc_audit_event where sequence = ${sequence} and hash = '${hash}'")"
    [ "${anchored}" = "1" ] || { echo "AUDIT_HEAD_MISMATCH sequence=${sequence}" >&2; exit 1; }
fi
echo "RESTORED database=${target} schema=$(cat "${work}/schema-version") auditHead=${sequence}"
echo "AUDIT_HEAD_ANCHORED sequence=${sequence}"

# Manifeste non secret pour la mesure SLO (CC-ADR-022) : date de fin et durée de l'exercice.
if [ -n "${CC_SLO_STATUS_DIR:-}" ]; then
    finished_epoch="$(date +%s)"
    duration_seconds="$((finished_epoch - started_epoch))"
    mkdir -p "${CC_SLO_STATUS_DIR}"
    restore_stamp="$(date -u +%Y%m%dT%H%M%SZ)"
    printf '{"completedAt":"%s","durationSeconds":%d,"database":"%s","file":"%s"}\n' \
        "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "${duration_seconds}" "${target}" "$(basename "${archive}")" \
        > "${CC_SLO_STATUS_DIR}/restore-${restore_stamp}.json"
    chmod 644 "${CC_SLO_STATUS_DIR}/restore-${restore_stamp}.json"
fi

echo "  Étapes suivantes : tools/db/roles.sql, puis java -jar <jar> --verify-audit sur ${target}"
