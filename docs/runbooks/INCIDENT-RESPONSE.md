# RUNBOOK — Réponse à incident

- **Objet** : contenir puis traiter un incident de sécurité du Control Center.
- **Principe** : contenir d'abord (révoquer, arrêter), conserver les preuves (audit, journaux, sauvegarde), puis rétablir. Toute action d'opérateur est tracée dans l'audit avec motif obligatoire.
- **Limites connues** : voir §6. Elles sont aussi au registre des risques (R-12).

## 1. Premières mesures, quel que soit l'incident

1. Noter l'heure de détection (UTC) et le motif.
2. Contrôler l'intégrité de l'audit :
   ```bash
   docker compose run --rm backend --verify-audit
   ```
   `AUDIT_CHAIN_OK` : la chaîne est intacte jusqu'à la tête indiquée. `AUDIT_CHAIN_BROKEN` : voir §5.
3. Si l'incident n'est pas circonscrit, arrêter le service : `docker compose stop backend`.
4. Conserver les journaux : `docker compose logs backend > incident-<date>.log`.

## 2. Installation compromise (clé privée d'agent divulguée ou machine hostile)

1. Dans la console : **Instances** → installation concernée → **Révoquer** (motif obligatoire, code TOTP). Par API : `POST /control/v1/operator/installations/{id}/revoke`.
2. Vérifier le refus : une requête signée par cette installation est refusée (`401`).
3. Révoquer aussi le jeton d'enrôlement correspondant s'il est encore valide : **Instances** → jeton → **Révoquer** (`POST /control/v1/operator/instances/{id}/enrollment-tokens/{tokenId}/revoke`).
4. Si la machine doit se reconnecter : émettre un nouveau jeton d'enrôlement et recommencer l'enrôlement (nouvelle paire de clés).
5. Examiner l'audit de l'installation (télémétrie, commandes, résultats) pour mesurer l'impact.

## 3. Licence ou entitlement suspecté frauduleux

1. Révoquer la licence : **Licences** → **Révoquer** (`POST /control/v1/operator/licenses/{id}/revoke`).
2. Révoquer l'entitlement : **Entitlements** → **Révoquer** (`POST /control/v1/operator/entitlements/{id}/revoke`).
3. Suspendre l'instance si nécessaire : **Instances** → statut (`POST /control/v1/operator/instances/{id}/status`).
4. Vérifier que l'agent ne peut plus retirer le document (`state` `REVOKED`).

## 4. Opérateur compromis

Les moyens de révocation sont livrés (CC-ADR-017) : administration des opérateurs (rôle `ADMIN`, code TOTP, motif) dans **Opérateurs** ou par API sous `/control/v1/operator/operators/**`.

1. **Désactiver le compte** : **Opérateurs** → **Désactiver** (`POST /control/v1/operator/operators/{id}/disable`) — toutes ses sessions sont révoquées immédiatement, toute connexion renvoie `403 CC.OPERATOR_DISABLED`. L'opérateur ne peut pas se désactiver lui-même ; le dernier administrateur actif ne peut pas être désactivé (utiliser d'abord un autre administrateur).
2. **Si le mot de passe est suspecté** : **Réinitialiser le mot de passe** (`…/reset-password`) — impose un changement à la prochaine connexion et révoque toutes les sessions. Si le compte reste actif, l'opérateur peut aussi changer son mot de passe depuis la console (`POST /control/v1/operator/auth/password`).
3. **Si le second facteur est suspecté** (application TOTP ou clés de secours copiées) : **Réinitialiser le TOTP** (`…/reset-totp`) — nouveau secret et nouveau lot de 3 clés de secours affichés une seule fois, anciennes clés de secours invalidées, toutes les sessions révoquées.
4. **Révoquer les sessions seules** (`…/revoke-sessions`) si seul le poste/session est suspecté : renvoie le nombre de sessions révoquées.
5. **Révocation des moyens d'action** : révoquer les installations, licences et entitlements modifiés ou suspectés, à partir d'une session légitime.
6. **Clé de signature suspectée** : exécuter la rotation Ed25519 ([`KEY-ROTATION.md`](KEY-ROTATION.md) §6) ; si `CC_MFA_ENCRYPTION_KEY` ou `CC_SIGNING_MASTER_KEY` sont suspectées, exécuter leur rotation (§1 et §2).
7. **Sur suspicion forte** : arrêter le backend (`docker compose stop backend`). Le service est alors indisponible pour tous.
8. **Rétablissement** : restaurer la dernière sauvegarde saine ([`BACKUP-RESTORE.md`](BACKUP-RESTORE.md)) si des données ont été modifiées, puis vérifier `--verify-audit`.
9. Toutes les mesures sont tracées : opérations `OPERATOR_DISABLE`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_REVOKE_SESSIONS`, `SIGNING_KEY_ROTATE` et audits `OPERATOR_DISABLED`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_SESSIONS_REVOKED`, `SIGNING_KEY_ROTATED` (aucun secret en clair).

## 5. Chaîne d'audit rompue

1. Noter la séquence et la raison donnés par `--verify-audit`.
2. Arrêter le backend.
3. Comparer la tête attendue avec les manifestes de sauvegarde : la sauvegarde la plus récente dont la tête est antérieure à la séquence rompue sert de point de restauration.
4. Conserver une copie de la base avant restauration (sauvegarde chiffrée de l'état altéré).
5. Restaurer selon [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md), vérifier `AUDIT_CHAIN_OK`, puis redémarrer.
6. Une rupture de chaîne après une restauration valide ou sans explication d'exploitation est un incident à part entière : ne pas modifier l'audit à la main.

## 6. Limites livrées

| Besoin | État |
|---|---|
| Révoquer une installation, une licence, un entitlement, un jeton d'enrôlement, un manifeste de release, une commande | livré (console et API) |
| Arrêter le service | livré (`docker compose stop backend`) |
| Désactiver un opérateur, réinitialiser son mot de passe ou son secret TOTP, révoquer ses sessions | livré (CC-ADR-017 ; console **Opérateurs**, API `/control/v1/operator/operators/**`, rôle ADMIN + step-up) |
| Renouveler la paire de clés Ed25519 de signature | livré (CC-ADR-017 ; console **Opérateurs** → **Clés de signature**, API `/control/v1/operator/signing-keys/rotate`) |
| Renouveler `CC_MFA_ENCRYPTION_KEY` | livré (CC-ADR-017 ; [`KEY-ROTATION.md`](KEY-ROTATION.md) §2) |

Devant un besoin hors de cette liste, ne pas improviser de modification manuelle de la base : arrêter le service, conserver les preuves et planifier le lot correspondant.
