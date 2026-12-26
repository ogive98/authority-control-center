# TEST DE RESTAURATION ET DE RETOUR ARRIÈRE — Gate 6 (lot L10, recalé L23)

- **Date** : 2026-12-19 (référence) ; rejeux 2026-12-22 (CC-ADR-020), 2026-12-23 (CC-ADR-022), **2026-12-26 (L23, CC-ADR-033)**
- **Script** : `tools/gate6/restore-rollback-test.mjs` (20 contrôles, base jetable, sans exécution sur la production)
- **Suite PRA dédiée** : `tools/gate6/backup-pra-e2e.mjs` (60 contrôles, base jetable — sauvegarde planifiée, verrou, rétention, restauration par fichier de phrase secrète, API PRA, alertes SLO)
- **Scripts de sauvegarde** : `tools/backup/cc-backup-scheduled.sh`, `tools/backup/cc-backup.sh`, `tools/backup/cc-restore.sh`, unités `tools/backup/systemd/`
- **Décisions** : [CC-ADR-016](../adr/CC-ADR-016-durcissement-gate-6.md), [CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md), [CC-ADR-033](../adr/CC-ADR-033-backup-restore-automation-and-pra.md)

## 1. Scénario (calage L23 : commit précédent `f02083d`, schéma V18 → V19)

| Étape | Opération | Résultat |
|---|---|---|
| 1 | Construction du jar de la version précédente (commit `f02083d`, schéma V18) dans un worktree temporaire | jar construit |
| 2 | Base neuve `authority_cc_gate6_rb`, rôles à privilèges minimaux appliqués, provisionnement d'un opérateur | opérateur créé |
| 3 | Démarrage de la version précédente ; création d'un client, d'une instance, d'un jeton d'enrôlement, d'une licence ; enrôlement d'une installation ; retrait de la licence | 5 contrôles validés, licence de référence enregistrée |
| 4 | Arrêt du serveur, puis sauvegarde chiffrée | archive `.pgpa`, empreinte, manifeste (schéma 18) |
| 5 | Démarrage de la version courante (L23) sur la même base : migration V19 (`cc_audit_anchor`), clé de signature chiffrée | 2 contrôles validés |
| 6 | Version précédente sur la base migrée (V19), sans restauration | licences existantes relues ; schéma V19 additif rétrocompatible (émission encore possible), le retour arrière par restauration reste la procédure de référence |
| 7 | Restauration de la sauvegarde dans une base vide, réapplication des rôles, démarrage de la version précédente | 5 contrôles validés |
| 8 | Archive altérée d'un octet | restauration refusée |

## 2. Résultats (rejeu L23, 2026-12-26)

| Contrôle | Résultat |
|---|---|
| Jar de la version précédente (`f02083d`) construit | validé |
| Client, instance, licence et installation créés sur la version précédente | validé (4 contrôles) |
| Licence retirée sur la version précédente | validé |
| Sauvegarde chiffrée produite | validé |
| Manifeste : version de schéma 18 et tête d'audit | validé |
| Archive illisible sans la phrase secrète (ni format de dump, ni nom de client, ni nom de table en clair) | validé |
| Migration V19 (schéma courant) appliquée par le rôle migrateur | validé |
| Clé privée chiffrée, texte clair effacé | validé |
| Version précédente sur base migrée : licences déjà signées relues | validé |
| Version précédente sur base migrée : reste fonctionnelle (schéma V19 additif rétrocompatible) ; retour arrière par restauration reste la référence | validé |
| Restauration : empreinte, déchiffrement, tête d'audit ancrée | validé |
| Rôles à privilèges minimaux réappliqués sur la base restaurée | validé |
| Licence identique après restauration | validé |
| Opérateur reconnecté après restauration | validé |
| Chaîne d'audit valide sur la base restaurée | validé |
| RTO mesuré | 41 s (41 230 ms) (cible : 4 h) |
| Archive altérée : restauration refusée | validé |

**Bilan : 20 contrôles sur 20 validés** (rejeu L23 du 2026-12-26, PostgreSQL 16.16, schéma précédent V18 → courant V19 ; RTO 41 230 ms mesuré sur une base de quelques dizaines de lignes). Exercice PRA dédié le même jour (`backup-pra-e2e.mjs`, 60/60) : restauration de la dernière archive par `CC_BACKUP_PASSPHRASE_FILE` vers `authority_cc_gate6_pra_restored`, PRA `OK`, `--verify-audit` `AUDIT_CHAIN_OK`, redémarrage backend restauré et RTO mesuré 9 221 ms.

Antécédents : rejeu 2026-12-22 20/20, RTO 18 s (18 000 ms, schéma V7 → V11) ; rejeu 2026-12-23 20/20, RTO 20 s (20 488 ms, V13).

## 3. Enseignements

1. **Le retour arrière de référence passe par la restauration.** La version précédente peut relire les licences déjà signées (documents stockés) ; sur les schémas additifs récents (V18 → V19), elle reste fonctionnelle, mais l'ancrage d'audit V19 n'est pas exploité par l'ancienne version. Une mise en production doit donc être précédée d'une sauvegarde restaurée selon [`../runbooks/RELEASE-ROLLBACK.md`](../runbooks/RELEASE-ROLLBACK.md) ; sur les montées où la version N-1 ne sait pas lire les clés chiffrées (cas historique V7 → V11), l'émission de nouvelles licences échoue et la restauration est obligatoire.
2. **Les rôles ne sont pas restaurés par l'archive.** La restauration s'effectue sans les privilèges (`--no-privileges`) : `tools/db/roles.sql` doit être rejoué sur la base restaurée pour que l'audit redevienne en ajout seul pour `cc_app`. Le script de test vérifie ce point ; le runbook le rappelle.
3. **La base restaurée doit appartenir au rôle migrateur**, pour que les tables y soient créées par ce rôle. C'est le cas dans l'exercice (`create database … owner cc_migrator`, restauration par `cc_migrator`).
4. **Perte de données maximale** : les données postérieures à la sauvegarde. Avec la sauvegarde quotidienne planifiée (`cc-backup.timer`, 02:30 UTC), cela représente au plus 24 heures (RPO).
5. **Durée** : 41 secondes au rejeu L23 (base de quelques dizaines de lignes, environ 40 s de démarrage/arrêt du jar inclus dans le RTO), 9 secondes pour l'exercice PRA dédié. Ces mesures ne préjugent pas d'une base de production plus volumineuse ; l'exercice devra être refait en production avec des données réelles.
6. **Sauvegarde planifiée et PRA** : le wrapper `cc-backup-scheduled.sh` isole les exécutions concurrentes par verrou, vérifie l'intégrité, applique la rétention et écrit des manifestes non secrets relus par `GET /control/v1/operator/pra/status` et les alertes SLO (`SLO_BACKUP_RUN_FAILED`, `SLO_BACKUP_RUN_LOCKED`). La phrase secrète reste hors des sorties et des manifestes.

## 4. Reproduction

```bash
# Conteneur de test jetable requis (port 5441) — aucune exécution sur la production
docker run -d --name cc-gate6-pg -e POSTGRES_PASSWORD=gate6-disposable -p 127.0.0.1:5441:5432 postgres:16.16-alpine
cd backend && ./mvnw -B -DskipTests package && cd ..
node tools/gate6/restore-rollback-test.mjs
node tools/gate6/backup-pra-e2e.mjs
```

Le script de retour arrière construit la version précédente à partir du commit `f02083d` par défaut (schéma V18, variable `CC_GATE6_PREVIOUS_COMMIT` pour le changer), attend la version de schéma courante `19` (variable `CC_GATE6_CURRENT_SCHEMA_VERSION`), utilise les bases `authority_cc_gate6_rb` et `authority_cc_gate6_rb_restored`, puis supprime son worktree. La suite PRA utilise les bases `authority_cc_gate6_pra` et `authority_cc_gate6_pra_restored` et un répertoire temporaire supprimé en fin d'exécution. Les archives produites par le retour arrière restent dans le dossier temporaire indiqué en tête du compte rendu d'exécution.
