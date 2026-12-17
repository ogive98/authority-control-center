# ADR-0005 — Décisions complémentaires (transition licence, mises à jour, clés, base, archivage)

- **Date** : 2026-12-17
- **Statut** : ACCEPTED (décisions propriétaire déléguées — « prends les décisions optimales »)
- **Contexte** : ADR-0001 à ADR-0004 fixent la cible (multi-clients, Fattorie Covelli premier client), la stack (Angular + Spring Boot), la licence signée Ed25519 et la liaison instance → CC. Restaient ouvertes : transition `AUTH1` du pilote, signature `.authupdate`, séparation des clés, base dédiée, sort de la verticale TS. Le fichier `CC-ADR-009` (« AUTHORITY PRO uniquement ») contredit la décision propriétaire du 2026-12-17 (AUTHORITY, pilote Fattorie Covelli puis offre universelle) : il est **superseded**.

## Décisions

1. **Périmètre (corrige CC-ADR-009)** : le CC cible **AUTHORITY** — d'abord le pilote Fattorie Covelli (1.0.15), puis l'offre universelle desktop hybride + en ligne, avec Fattorie Covelli comme premier client du modèle multi-clients. AUTHORITY PRO reste hors périmètre de ce projet.
2. **Transition licence** : le pilote 1.0.15 n'est **pas modifié** avant livraison et continue de vérifier `AUTH1` HMAC. Le CC émet le **document signé Ed25519** (référence, ADR-0003) et, pendant la transition uniquement, une **double émission `AUTH1`** dérivée du même droit. Une installation de test séparée valide Ed25519 avant toute bascule ; `AUTH1` est retiré quand plus aucune instance ne l'exige.
3. **Mises à jour `.authupdate`** : aucune mise à jour n'est distribuée par le CC au pilote (livraison hors-ligne `D:\authority release\…`). Le catalogue de releases du CC n'acceptera que des manifestes **signés** ; la signature côté AUTHORITY est un lot AUTHORITY (autorisation explicite requise), planifié avant toute diffusion par le CC.
4. **Clés** : le CC possède ses propres secrets (`CC_MFA_ENCRYPTION_KEY`, `CC_MFA_CHALLENGE_SECRET`, `CC_LICENSE_SIGNING_KEY`), générés aléatoirement, jamais partagés avec AUTHORITY (`AUTHORITY_DOC_SEAL_KEY` / clé MFA legacy restent côté AUTHORITY). La séparation effective dans AUTHORITY est un lot AUTHORITY (autorisation requise).
5. **Base** : le CC démarre sur une base dédiée neuve (`authority_cc`). Aucune table legacy (`iam_super_admin_membership`, `iam_recovery_code`, `iam_passkey_*`, `lic_issued_key`) n'est importée ; elles restent intactes dans la base AUTHORITY jusqu'à un lot de nettoyage dédié.
6. **Verticale TS** : archivée localement dans `archive/verticale-ts/` (ignorée par git, conservée sur disque) ; ses identifiants de test `scratch/` ont été supprimés (mot de passe, TOTP, clés de secours), et les serveurs de dev arrêtés. Référence fonctionnelle uniquement (CC-ADR-002).
7. **Liaison existante** : la liaison lecture seule `/api/partner/v1/*` livrée dans AUTHORITY (`e406df2`) est conservée telle quelle ; le modèle de référence pour licences, heartbeat et modules reste l'API signée **instance → CC** (ADR-0004). Aucune extension du partner API sans besoin démontré.

## Conséquences

- Aucun secret partagé, aucune table migrée, aucun code legacy réutilisé.
- Le pilote est livrable sans dépendre du CC ; le CC devient la source des droits dès la version universelle.
