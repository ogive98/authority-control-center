# RUNBOOK — Sauvegarde, restauration et plan de reprise (PRA)

- **Objet** : sauvegarder la base du Control Center sous forme chiffrée et vérifiable, automatiser la sauvegarde quotidienne, restaurer et suivre le plan de reprise.
- **Outils** : `tools/backup/cc-backup-scheduled.sh` (enveloppe planifiée), `tools/backup/cc-backup.sh`, `tools/backup/cc-restore.sh`, unités `tools/backup/systemd/cc-backup.service` / `cc-backup.timer` (testés : [`../hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md), CC-ADR-033).
- **Cibles** : sauvegarde quotidienne (perte maximale 24 h, RPO), restauration en moins de 4 h (RTO), exercice de restauration au moins tous les 90 jours ([`SLO-SLI.md`](../hardening/SLO-SLI.md)).

## 1. Ce que contient une sauvegarde

Une archive `<nom>.pgpa` (tar chiffré GnuPG AES-256) contenant le dump PostgreSQL (format custom), le numéro et l'empreinte du dernier événement d'audit, et la version de schéma. À côté : `<nom>.pgpa.sha256` (empreinte SHA-256 de l'archive) et `<nom>.pgpa.json` (manifeste d'archive).

**La phrase secrète et la clé `CC_SIGNING_MASTER_KEY` ne sont pas dans l'archive.** Une sauvegarde sans phrase secrète est illisible ; une sauvegarde sans clé maîtresse ne permet pas de signer de nouvelles licences (voir [`KEY-ROTATION.md`](KEY-ROTATION.md)).

## 2. Sauvegarde quotidienne automatisée

Préparer une fois sur l'hôte :

```bash
# Phrase secrète dans un fichier lisible uniquement par l'utilisateur du service
install -d -m 0700 /etc/authority-cc
printf '%s\n' '<phrase-secrète-de-sauvegarde>' > /etc/authority-cc/backup.passphrase
chown authority-cc:authority-cc /etc/authority-cc/backup.passphrase
chmod 0600 /etc/authority-cc/backup.passphrase
install -d -m 0700 -o authority-cc -g authority-cc /var/backups/authority-cc /var/lib/authority-cc/ops-status
```

Configurer `/etc/authority-cc/backup.env` à partir de `tools/backup/systemd/backup.env.example` (`CC_BACKUP_DIR`, `CC_BACKUP_PASSPHRASE_FILE`, `CC_DB_NAME`, variables PostgreSQL, `CC_SLO_STATUS_DIR`, `CC_BACKUP_KEEP_COUNT` défaut 14, `CC_BACKUP_KEEP_DAYS` défaut 30), en droits `0600`. La phrase secrète n'est jamais écrite dans ce fichier.

Installer et activer les unités :

```bash
cp tools/backup/systemd/cc-backup.service tools/backup/systemd/cc-backup.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now cc-backup.timer
systemctl list-timers cc-backup.timer
systemctl start cc-backup.service    # essai manuel immédiat
journalctl -u cc-backup.service -n 20
```

- Le timer `cc-backup.timer` déclenche le service quotidiennement à 02:30 UTC (`OnCalendar=*-*-* 02:30:00 UTC`, `Persistent=true`, jitter `RandomizedDelaySec=5m`).
- Le service exécute `tools/backup/cc-backup-scheduled.sh` avec `UMask=0077` et durcissement systemd (`NoNewPrivileges`, `PrivateTmp`, `ProtectHome`, `ProtectSystem=full`).
- Le wrapper lit la phrase secrète depuis `CC_BACKUP_PASSPHRASE_FILE` (fins de ligne CR/LF supprimées) ou `CC_BACKUP_PASSPHRASE`, génère l'archive, vérifie `.sha256` et le manifeste, applique la rétention puis écrit un manifeste d'exécution non secret `backup-run-<stamp>-<pid>.json` dans `CC_SLO_STATUS_DIR`.

**Verrou d'exclusion** : un répertoire `.cc-backup.lock` dans `CC_BACKUP_DIR` empêche deux exécutions simultanées. Si le verrou est déjà détenu, le wrapper sort avec le code `3` et un manifeste `LOCKED` sans toucher au verrou existant ni créer d'archive.

**Codes de sortie et sorties stables** :

| Code | Sortie | Signification |
|---|---|---|
| `0` | `BACKUP_RUN_OK run=… archive=… sha256=… schema=… auditHead=… retained=… pruned=…` | sauvegarde vérifiée |
| `2` | `BACKUP_RUN_FAILED code=… exit=2` | échec (`PASSPHRASE_FILE_MISSING`, `PASSPHRASE_TOO_SHORT`, `CHECKSUM_MISMATCH`, `BACKUP_FAILED`…) |
| `3` | `BACKUP_RUN_LOCKED code=LOCKED exit=3` | exécution concurrente verrouillée |

**Rétention** : le wrapper conserve les `CC_BACKUP_KEEP_COUNT` archives complètes les plus récentes et supprime les archives complètes (`.pgpa`, `.sha256`, `.json`) plus anciennes que `CC_BACKUP_KEEP_DAYS` jours (`0` désactive le critère d'âge). Les manifestes d'exécution ne contiennent jamais la phrase secrète ni son chemin.

**Sauvegarde manuelle ponctuelle** (mêmes contrôles) :

```bash
cd /chemin/du/projet
export CC_BACKUP_DIR=/var/backups/authority-cc
export CC_BACKUP_PASSPHRASE_FILE=/etc/authority-cc/backup.passphrase
export CC_DB_NAME=authority_cc
export CC_SLO_STATUS_DIR=/var/lib/authority-cc/ops-status
export CC_PG_CONTAINER="$(docker compose ps -q db)"
export CC_PG_PASSWORD=…   # mot de passe du superutilisateur du conteneur, voir le .env
tools/backup/cc-backup-scheduled.sh
```

Conserver l'archive et son empreinte sur un support distant du serveur ; la phrase secrète et les clés restent dans le coffre ou le gestionnaire de mots de passe, séparément de l'archive. Le transport hors site et la conservation WORM/HSM restent à la charge du propriétaire.

## 3. Vérifier une sauvegarde

```bash
cd /var/backups/authority-cc
sha256sum -c <nom>.pgpa.sha256
cat <nom>.pgpa.json
cat /var/lib/authority-cc/ops-status/backup-run-*.json
```

L'empreinte doit être identique et le manifeste doit indiquer la version de schéma attendue (chaîne Flyway **V1–V21** ; V18 = `cc_signing_key.overlap_until`, CC-ADR-029 ; V19 = `cc_audit_anchor`, CC-ADR-031 ; V20 = `cc_agent_certificate`, CC-ADR-036 ; V21 = `cc_billing_credit_note`, `cc_billing_reminder` et `cc_billing_invoice.cgv_version`, CC-ADR-037 ; les lots L23, L24 et L25 n'ajoutent aucune migration). Une vérification complète consiste à restaurer l'archive dans une base de test vide (§4) puis à exécuter `--verify-audit`.

## 4. Restaurer

La restauration se fait toujours dans une **base vide** : le script refuse une base qui contient déjà des tables (`REFUSED`). La base d'origine n'est ni modifiée ni supprimée. La phrase secrète peut être lue depuis `CC_BACKUP_PASSPHRASE_FILE` (fins de ligne CR/LF supprimées) ou `CC_BACKUP_PASSPHRASE`.

```bash
cd /chemin/du/projet
docker compose stop backend

# 1. Base vide, propriétaire cc_migrator
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1' <<'SQL'
CREATE DATABASE authority_cc_restored OWNER cc_migrator;
SQL

# 2. Restauration (vérification d'empreinte, déchiffrement, contrôle de la tête d'audit)
export CC_BACKUP_PASSPHRASE_FILE=/etc/authority-cc/backup.passphrase
read -rs CC_PG_RESTORE_PASSWORD; export CC_PG_RESTORE_PASSWORD   # mot de passe de cc_migrator
export CC_PG_CONTAINER="$(docker compose ps -q db)"
export CC_PG_RESTORE_USER=cc_migrator
export CC_SLO_STATUS_DIR=/var/lib/authority-cc/ops-status
tools/backup/cc-restore.sh /var/backups/authority-cc/<nom>.pgpa authority_cc_restored
unset CC_PG_RESTORE_PASSWORD

# 3. Réappliquer les rôles à privilèges minimaux (l'archive ne contient pas les privilèges)
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d authority_cc_restored -v ON_ERROR_STOP=1' < tools/db/roles.sql

# 4. Vérifier la chaîne d'audit de la base restaurée (le serveur ne démarre pas)
docker compose run --rm -e CC_DB_URL=jdbc:postgresql://db:5432/authority_cc_restored backend --verify-audit
```

Sorties attendues : `CHECKSUM_OK`, `RESTORED database=… schema=19 auditHead=…`, `AUDIT_HEAD_ANCHORED`, puis `AUDIT_CHAIN_OK events=…`. Une empreinte altérée s'arrête sur `CHECKSUM_MISMATCH`. En cas d'échec, ne pas basculer : conserver les sorties pour l'analyse.

Le script dépose un manifeste d'exercice `restore-<stamp>.json` (`completedAt`, `durationSeconds`, `database`, `file`) dans `CC_SLO_STATUS_DIR` : il alimente le contrôle `RESTORE_DRILL` du PRA.

### Basculer le service sur la base restaurée

Dans le fichier `.env`, remplacer le nom de base dans `CC_DB_URL` par `authority_cc_restored`, puis :

```bash
docker compose up -d backend
curl -fsS http://127.0.0.1:8081/control/v1/health
```

Contrôles après bascule : santé, connexion d'un opérateur avec code TOTP, retrait de licence par une installation. L'ancienne base reste disponible pour analyse ; sa suppression est une décision séparée.

## 5. Plan de reprise (PRA) et supervision

- **API opérateur** : `GET /control/v1/operator/pra/status` (session opérateur, lecture seule, aucun audit écrit). Réponse : `state` (`NOT_CONFIGURED|DEGRADED|OK|FAILED`), `plan` (RPO 24 h, RTO 14 400 s, âge maximal d'exercice 90 jours), `backup`, `restore`, `lastRun`, `recentRuns` (10 dernières exécutions planifiées), `checks` (`BACKUP_FRESHNESS`, `SCHEDULED_BACKUP`, `RESTORE_DRILL`).
- **Console** : carte « Plan de reprise (PRA) » dans la page SLO.
- **Alertes SLO** : `SLO_BACKUP_RUN_FAILED` (CRITICAL) et `SLO_BACKUP_RUN_LOCKED` (WARN) en plus des alertes existantes de fraîcheur sauvegarde/restauration. Un exercice de restauration crée le manifeste `restore-*.json` qui remet `RESTORE_DRILL` à `OK`.

## 6. Perte de données et durée

- Données perdues : tout ce qui a été écrit après la sauvegarde restaurée (24 h au plus avec la sauvegarde quotidienne à 02:30 UTC).
- Durée mesurée aux exercices des 2026-12-19 et 2026-12-22 : 15 secondes puis 18 secondes sur une base de quelques dizaines de lignes ; rejeu L23 sur base jetable documenté dans [`../hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md). Refaire l'exercice sur les données de production pour confirmer la cible de 4 h.

## 7. Rétention d'exploitation et archivage du journal d'audit (L20, CC-ADR-030)

- **La purge de rétention ne touche jamais le journal d'audit ni les opérations** : une sauvegarde reste complète pour les traces d'audit/opérations et les documents signés. Seules les données périssables déjà mortes (tentatives de connexion, sessions closes, codes/jetons OIDC morts, livraisons d'alertes) sont purgées au-delà de la rétention ; leur absence dans une sauvegarde postérieure est attendue et sans impact sur la vérification d'intégrité.
- **Archivage du journal d'audit** : exporter périodiquement le journal via `GET /control/v1/operator/audit/export` (permission `audit.read`, séquence croissante, champs du chaînage `prevHash`/`hash`, plafond `CC_AUDIT_EXPORT_MAX_ROWS` + `X-Report-Truncated`) et conserver les exports CSV hors plateforme, séparément des sauvegardes. Chaque export est audité (`AUDIT_EXPORTED`).
- **Vérification hors ligne de l'intégrité** : recalculer l'empreinte SHA-256 de chaque ligne exportée (jointure `prevHash|id|occurredAt|actorType|actorId|action|targetType|targetId|metadataCanonique|correlationId`, GENESIS = 64 zéros), contrôler la contiguïté des séquences et le chaînage depuis GENESIS ; re-canoniser les métadonnées jsonb (clés triées) avant recalcul. Compléter par `--verify-audit` sur la base restaurée (§3–§4).
- **Après restauration** : la purge planifiée reprend selon `CC_RETENTION_PURGE_INTERVAL_MS` ; les données périssables antérieures à la rétention seront purgées aux passages suivants (par lots), sans bruit d'audit tant qu'aucune ligne n'est supprimée.
