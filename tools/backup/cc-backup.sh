#!/usr/bin/env bash
# Sauvegarde chiffrée du Control Center (runbook docs/runbooks/BACKUP-RESTORE.md).
# Produit <nom>.pgpa (archive tar : dump PostgreSQL + tête de la chaîne d'audit + version de
# schéma, chiffrée en AES-256 par phrase secrète), <nom>.pgpa.sha256 et <nom>.pgpa.json (manifeste).
# La phrase secrète n'apparaît ni en argument ni dans l'historique shell.
#
#   CC_BACKUP_DIR=/sauvegardes CC_BACKUP_PASSPHRASE='…' CC_DB_NAME=authority_cc \
#     CC_PG_CONTAINER=authority-control-center-db CC_PG_PASSWORD='…' tools/backup/cc-backup.sh
#   Sans conteneur : pg_dump/psql de l'hôte avec les variables PGHOST, PGPORT, PGUSER, PGPASSWORD.
set -euo pipefail

: "${CC_BACKUP_DIR:?CC_BACKUP_DIR est requis}"
: "${CC_BACKUP_PASSPHRASE:?CC_BACKUP_PASSPHRASE est requis}"
: "${CC_DB_NAME:?CC_DB_NAME est requis}"
[ "${#CC_BACKUP_PASSPHRASE}" -ge 12 ] || { echo "CC_BACKUP_PASSPHRASE : 12 caractères minimum" >&2; exit 1; }

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
base="cc-backup-${CC_DB_NAME}-${stamp}"
work="$(mktemp -d)"
mkdir -p "${CC_BACKUP_DIR}"
chmod 700 "${work}"
trap 'rm -rf "${work}"' EXIT

run_sql() {
    if [ -n "${CC_PG_CONTAINER:-}" ]; then
        docker exec -i -e "PGPASSWORD=${CC_PG_PASSWORD:-}" "${CC_PG_CONTAINER}" \
            psql -U "${CC_PG_ADMIN_USER:-postgres}" -d "${CC_DB_NAME}" -At -v ON_ERROR_STOP=1 -c "$1"
    else
        psql -d "${CC_DB_NAME}" -At -v ON_ERROR_STOP=1 -c "$1"
    fi
}

if [ -n "${CC_PG_CONTAINER:-}" ]; then
    docker exec -e "PGPASSWORD=${CC_PG_PASSWORD:-}" "${CC_PG_CONTAINER}" \
        pg_dump -U "${CC_PG_ADMIN_USER:-postgres}" -Fc "${CC_DB_NAME}" > "${work}/database.dump"
else
    pg_dump -Fc "${CC_DB_NAME}" > "${work}/database.dump"
fi

run_sql "select coalesce(max(sequence)::text, '0') from cc_audit_event" > "${work}/audit-head-sequence"
run_sql "select coalesce(hash, '') from cc_audit_event order by sequence desc limit 1" > "${work}/audit-head-hash"
run_sql "select version from flyway_schema_history where success order by installed_rank desc limit 1" > "${work}/schema-version"
[ -s "${work}/database.dump" ] || { echo "Dump vide" >&2; exit 1; }

archive="${CC_BACKUP_DIR}/${base}.pgpa"
tar -C "${work}" -cf - database.dump audit-head-sequence audit-head-hash schema-version \
    | gpg --batch --yes --quiet --pinentry-mode loopback --passphrase-fd 3 \
        --symmetric --cipher-algo AES256 --s2k-mode 3 --s2k-count 65011712 --s2k-digest-algo SHA512 \
        --output "${archive}" 3< <(printf '%s' "${CC_BACKUP_PASSPHRASE}")
unset CC_BACKUP_PASSPHRASE
chmod 600 "${archive}"

digest="$(sha256sum "${archive}" | cut -d' ' -f1)"
printf '%s  %s\n' "${digest}" "$(basename "${archive}")" > "${archive}.sha256"
cat > "${archive}.json" <<EOF
{
  "createdAt": "${stamp}",
  "database": "${CC_DB_NAME}",
  "schemaVersion": "$(cat "${work}/schema-version")",
  "auditHeadSequence": $(cat "${work}/audit-head-sequence"),
  "auditHeadHash": "$(cat "${work}/audit-head-hash")",
  "sha256": "${digest}",
  "sizeBytes": $(stat -c %s "${archive}"),
  "file": "$(basename "${archive}")"
}
EOF
chmod 600 "${archive}.json" "${archive}.sha256"

# Manifeste non secret exposé à la mesure SLO (CC-ADR-022) ; l'archive reste dans CC_BACKUP_DIR.
if [ -n "${CC_SLO_STATUS_DIR:-}" ]; then
    mkdir -p "${CC_SLO_STATUS_DIR}"
    cp "${archive}.json" "${CC_SLO_STATUS_DIR}/cc-backup-${stamp}.json"
    chmod 644 "${CC_SLO_STATUS_DIR}/cc-backup-${stamp}.json"
fi

echo "BACKUP_OK file=${archive}"
echo "  schema=$(cat "${work}/schema-version") auditHead=$(cat "${work}/audit-head-sequence") sha256=${digest}"
echo "  Phrase secrète et manifeste à conserver séparément de l'archive ; test de restauration : tools/backup/cc-restore.sh"
