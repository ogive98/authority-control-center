# TEST DE RESTAURATION ET DE RETOUR ARRIÈRE — Gate 6 (lot L10)

- **Date** : 2026-12-19 (référence) ; rejeu 2026-12-22 (CC-ADR-020)
- **Script** : `tools/gate6/restore-rollback-test.mjs` (20 contrôles, base jetable, sans exécution sur la production)
- **Scripts de sauvegarde** : `tools/backup/cc-backup.sh`, `tools/backup/cc-restore.sh`
- **Décision** : [CC-ADR-016](../adr/CC-ADR-016-durcissement-gate-6.md), [CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md)

## 1. Scénario

| Étape | Opération | Résultat |
|---|---|---|
| 1 | Construction du jar de la version précédente (commit `12d47e1`, schéma V7) dans un worktree temporaire | jar construit |
| 2 | Base neuve `authority_cc_gate6_rb`, rôles à privilèges minimaux appliqués, provisionnement d'un opérateur | opérateur créé |
| 3 | Démarrage de la version précédente ; création d'un client, d'une instance, d'un jeton d'enrôlement, d'une licence ; enrôlement d'une installation ; retrait de la licence | 5 contrôles validés, licence de référence enregistrée |
| 4 | Arrêt du serveur, puis sauvegarde chiffrée | archive `.pgpa`, empreinte, manifeste |
| 5 | Démarrage de la version courante sur la même base : migration V11 (schéma courant), chiffrement de la clé de signature | 2 contrôles validés |
| 6 | Version précédente sur la base migrée (V11), sans restauration | licences existantes relues ; émission d'une nouvelle licence en échec |
| 7 | Restauration de la sauvegarde dans une base vide, réapplication des rôles, démarrage de la version précédente | 5 contrôles validés |
| 8 | Archive altérée d'un octet | restauration refusée |

## 2. Résultats

| Contrôle | Résultat |
|---|---|
| Jar de la version précédente (`12d47e1`) construit | validé |
| Client, instance, licence et installation créés sur la version précédente | validé (4 contrôles) |
| Licence retirée sur la version précédente | validé |
| Sauvegarde chiffrée produite | validé |
| Manifeste : version de schéma 7 et tête d'audit | validé |
| Archive illisible sans la phrase secrète (ni format de dump, ni nom de client, ni nom de table en clair) | validé |
| Migration V11 (schéma courant) appliquée par le rôle migrateur | validé |
| Clé privée chiffrée, texte clair effacé | validé |
| Version précédente sur base migrée : licences déjà signées relues | validé |
| Version précédente sur base migrée : émission de licence en échec | validé |
| Restauration : empreinte, déchiffrement, tête d'audit ancrée | validé |
| Rôles à privilèges minimaux réappliqués sur la base restaurée | validé |
| Licence identique après restauration | validé |
| Opérateur reconnecté après restauration | validé |
| Chaîne d'audit valide sur la base restaurée | validé |
| RTO mesuré | 18 s (18 000 ms ; 19 s au rejeu précédent) (cible : 4 h) |
| Archive altérée : restauration refusée | validé |

**Bilan : 20 contrôles sur 20 validés** (rejeu 2026-12-22, PostgreSQL 16.16, schéma précédent V7 → courant V11 ; rejeu L12 le 2026-12-23 sur schéma courant V13 : 20/20, RTO mesuré 20 s / 20 488 ms, migration V13 appliquée par le rôle migrateur, retour arrière N-1 toujours conditionné à la restauration, [CC-ADR-022](../adr/CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md)).

## 3. Enseignements

1. **Le retour arrière impose la restauration.** La version précédente démarre sur une base migrée en V11 et relit les licences déjà signées (les documents signés sont stockés), mais elle ne peut plus en émettre : la clé privée est chiffrée et il ne sait pas la déchiffrer. Une mise en production de ce lot doit donc être précédée d'une sauvegarde, décrite dans [`../runbooks/RELEASE-ROLLBACK.md`](../runbooks/RELEASE-ROLLBACK.md).
2. **Les rôles ne sont pas restaurés par l'archive.** La restauration s'effectue sans les privilèges (`--no-privileges`) : `tools/db/roles.sql` doit être rejoué sur la base restaurée pour que l'audit redevienne en ajout seul pour `cc_app`. Le script de test vérifie ce point ; le runbook le rappelle.
3. **La base restaurée doit appartenir au rôle migrateur**, pour que les tables y soient créées par ce rôle. C'est le cas dans l'exercice (`create database … owner cc_migrator`, restauration par `cc_migrator`).
4. **Perte de données maximale** : les données postérieures à la sauvegarde. Avec la sauvegarde quotidienne prévue par le SLO, cela représente au plus 24 heures.
5. **Durée** : 18 secondes sur le poste de développement (19 secondes au rejeu précédent), pour une base de quelques dizaines de lignes. Elle ne préjuge pas d'une base de production plus volumineuse ; l'exercice devra être refait en production avec des données réelles.

## 4. Reproduction

```bash
# Conteneur de test jetable requis (port 5441) — aucune exécution sur la production
docker run -d --name cc-gate6-pg -e POSTGRES_PASSWORD=gate6-disposable -p 127.0.0.1:5441:5432 postgres:16.16-alpine
cd backend && ./mvnw -B -DskipTests package && cd ..
node tools/gate6/restore-rollback-test.mjs
```

Le script construit la version précédente à partir du commit `12d47e1` par défaut (schéma V7, variable `CC_GATE6_PREVIOUS_COMMIT` pour le changer), attend la version de schéma courante `11` (variable `CC_GATE6_CURRENT_SCHEMA_VERSION`), utilise les bases `authority_cc_gate6_rb` et `authority_cc_gate6_rb_restored`, puis supprime son worktree. Les archives produites restent dans le dossier temporaire indiqué en tête du compte rendu d'exécution.
