# Runbook — Coffre de secrets et rotation en ligne (L22, CC-ADR-032)

## But

Fournir les secrets de chiffrement par références opaques (`file:` ou `env:`), contrôler leur provenance sans jamais afficher leur valeur, et faire tourner à chaud les secrets critiques (clé MFA, secret de challenge, clé maîtresse de signature) avec step-up, idempotence et audit.

## Configuration

| Variable | Défaut | Rôle |
|---|---|---|
| `CC_MFA_ENCRYPTION_KEY` | — | Clé de chiffrement des secrets TOTP : `file:<chemin>` ou `env:<VARIABLE>` en production |
| `CC_MFA_ENCRYPTION_KEY_PREVIOUS` | vide | Ancienne clé MFA acceptée en déchiffrement pendant une transition |
| `CC_MFA_CHALLENGE_SECRET` | — | Secret HMAC des jetons de challenge MFA : `file:`/`env:` en production |
| `CC_SIGNING_MASTER_KEY` | — | Clé maîtresse de chiffrement des clés privées Ed25519 : `file:`/`env:` en production |
| `CC_SIGNING_MASTER_KEY_PREVIOUS` | vide | Ancienne clé maîtresse acceptée en déchiffrement pendant une transition |
| `CC_SECRET_REQUIRE_OPAQUE` | `false` | En production, impose des références `file:`/`env:` pour les secrets requis et `CC_MFA_ENCRYPTION_KEY_PREVIOUS` renseignée |

- Une référence `file:<chemin>` lit le contenu texte du fichier (espaces et retours ligne retirés) ; un fichier absent, illisible ou vide empêche le démarrage.
- Une référence `env:<VARIABLE>` lit la variable d'environnement (retours ligne retirés) ; une variable absente ou vide empêche le démarrage.
- Toute autre valeur est traitée comme un **littéral** de développement : non opaque, non inscriptible, refusé en production quand `CC_SECRET_REQUIRE_OPAQUE=true`.
- Les empreintes exposées sont les 16 premiers caractères hexadécimaux du SHA-256 de la **valeur résolue** ; elles ne permettent pas de retrouver le secret et ne changent pas si le fichier est renommé.
- **Seul un secret `file:` est inscriptible** (rotation en ligne) ; `env:` et littéral restent en lecture seule.

## Contrôle courant (console)

1. Ouvrir **Opérateurs** → carte « Coffre de secrets et rotation ».
2. Vérifier le badge de politique `requireOpaque` et, pour chaque secret (`mfa-encryption-key`, `mfa-challenge-secret`, `signing-master-key`) : fournisseur (`FILE`/`ENV`/`LITERAL`), opaque, présent, inscriptible, empreinte et clé précédente configurée.
3. En production avec `CC_SECRET_REQUIRE_OPAQUE=true`, aucun secret ne doit apparaître `LITERAL` ; un secret non présent ou illisible doit être corrigé avant de poursuivre.
4. Toute lecture du statut est réservée au rôle ADMIN et n'écrit pas d'audit.

## Rotation en ligne (ADMIN)

- Prérequis : secret fourni par `file:<chemin>` accessible en écriture par le service ; sauvegarder le fichier et la configuration associée avant rotation.
- Console : formulaire de la carte, choisir un secret inscriptible, saisir un motif ≥ 8 caractères et un code TOTP à 6 chiffres ; la clé d'idempotence est générée.
- API : `POST /control/v1/operator/secret-vault/secrets/{name}/rotate` avec `X-CSRF-Token`, `X-Step-Up-Code`, `Idempotency-Key` et corps `{"reason":"..."}` ; `name` ∈ `mfa-encryption-key|mfa-challenge-secret|signing-master-key`.
- Le serveur génère 32 octets aléatoires (`Base64`), réécrit atomiquement le fichier (`rw-------` en meilleur effort) et restaure les anciens octets si une étape aval échoue.
- Effets :
  - `mfa-encryption-key` : tous les secrets TOTP opérateur sont rechiffrés avec la nouvelle clé, puis l'ancienne clé reste acceptée en déchiffrement dans le trousseau en mémoire jusqu'au rechiffrement complet.
  - `mfa-challenge-secret` : la clé de challenge est remplacée immédiatement ; les jetons MFA en cours deviennent invalides (`401 CC.MFA_CHALLENGE_INVALID`), l'utilisateur relance sa connexion.
  - `signing-master-key` : toutes les clés privées Ed25519 stockées sont rechiffrées puis le trousseau bascule ; les clés publiques publiées, `keyId` et signatures émises restent inchangés.
- Chaque rotation réussie enregistre une opération `SECRET_ROTATE` (L2 simple contrôle) et un audit `OPERATOR SECRET_ROTATED` avec `secret`, `provider=FILE`, `fingerprintBefore`, `fingerprintAfter`, `operationId` — **jamais de valeur**.
- Le rejeu du même `Idempotency-Key` renvoie la même rotation (`replayed=true`) sans nouvelle écriture ni nouvel audit ; une clé utilisée pour une autre opération ou un autre secret renvoie `409 CC.CONFLICT` ; un secret `env:`/littéral renvoie `409 CC.SECRET_PROVIDER_READONLY`.

## Garde-fou de production

- Activer `CC_SECRET_REQUIRE_OPAQUE=true` en production ; au démarrage, une valeur littérale ou une référence illisible sur un secret requis (ou `CC_MFA_ENCRYPTION_KEY_PREVIOUS` renseignée) bloque le démarrage (`Unsafe production configuration`).
- Les valeurs résolues de deux références distinctes ne doivent pas être identiques (contrôle sur les valeurs, pas sur les chaînes).
- En cas de rotation de `CC_SIGNING_MASTER_KEY` ou `CC_MFA_ENCRYPTION_KEY`, la clé précédente n'est pas nécessairement conservée par le service après rechiffrement complet ; conserver une sauvegarde chiffrée des fichiers de secrets et de leur configuration (voir [`KEY-ROTATION.md`](KEY-ROTATION.md) et [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md)).

## En cas d'incident

- **Démarrage refusé pour référence illisible** : vérifier le chemin du fichier ou l'existence de la variable d'environnement ; corriger sans journaliser la valeur.
- **Rotation challenge interrompt les connexions en cours** : prévenir les opérateurs et faire relancer la connexion ; aucune perte de données.
- **Échec de rotation** : le fichier est restauré depuis les anciens octets ; consulter les journaux (sans secret) et le résultat de l'opération. Si le fichier a été partiellement altéré par un incident externe, restaurer depuis la sauvegarde avant de retenter.
- **Fuite suspectée d'un secret** : faire tourner le secret concerné immédiatement, puis appliquer [`INCIDENT-RESPONSE.md`](INCIDENT-RESPONSE.md) ; ne jamais copier la valeur dans un ticket ou un journal.

## Limites connues

Le coffre s'appuie sur des fichiers locaux ou l'environnement du processus : pas de stockage WORM, pas de HSM/KMS externe, pas de rotation planifiée automatique, pas de séparation de clés par édition. La protection OS des fichiers de secrets, leur sauvegarde/synchronisation et la politique de rotation restent à la charge du propriétaire (R-12).
