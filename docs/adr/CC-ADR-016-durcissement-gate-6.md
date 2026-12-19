# CC-ADR-016 — Durcissement Gate 6 : clé de signature chiffrée, rôles à privilèges minimaux, garde-fou de production

- **Statut** : Accepted (2026-12-19)
- **Portée** : lot L10 — durcissement avant mise en production : clé privée de signature chiffrée en base (V8), séparation des rôles PostgreSQL (`cc_app` / `cc_migrator`), garde-fou de démarrage en production, en-têtes de sécurité (CSP), IP réelle derrière proxy et limitation par IP, vérification hors ligne de la chaîne d'audit, sauvegarde chiffrée et exercices (restauration, retour arrière, charge), SLO/SLI et runbooks.
- **Traçabilité** : lot et options choisis par le propriétaire le 2026-12-19 — lot L10 (parmi L9.2 Marketplace, L9.3 Support, L10), chiffrement de la clé privée en base, cibles SLO proposées, gitleaks seul comme scanner. Les choix de conception internes sont **owner-delegated** (consignés comme `design-only`, aucune acceptation ADR distincte revendiquée).
- **Contexte** : la revue de sécurité Gate 6 ([`docs/hardening/SECURITY-REVIEW.md`](../hardening/SECURITY-REVIEW.md)) a relevé que la clé privée Ed25519 de signature était stockée en clair dans `cc_signing_key` (donc dans chaque sauvegarde), que l'application se connectait en superutilisateur PostgreSQL dans la pile Compose, qu'aucune sauvegarde ni restauration n'avait été testée, et que la configuration de production n'était protégée par aucun contrôle automatique. Ce lot ferme ces écarts sans modifier les migrations V1–V7 ni les contrats d'API.

## Décisions

### D-L10-01 — Clé privée de signature chiffrée en base (AES-256-GCM, clé maîtresse en environnement)

- Migration `V8__signing_key_encryption.sql` (expand) : `private_key_pkcs8` devient nullable, nouvelle colonne `private_key_pkcs8_enc`, contrainte `cc_signing_key_private_key_present` (au moins l'une des deux renseignée).
- `shared.crypto.SigningKeyCrypto` : enveloppe `v1:` + base64(iv 12 octets ‖ chiffré + tag GCM 128 bits), AES-256-GCM, clé maîtresse `CC_SIGNING_MASTER_KEY` (base64 de 32 octets, obligatoire, échec au démarrage si absente ou invalide), clé précédente `CC_SIGNING_MASTER_KEY_PREVIOUS` acceptée en déchiffrement pour la rotation.
- Au démarrage (`SigningKeyProtection`), toute clé encore en clair est chiffrée puis son texte en clair mis à `NULL` ; toute clé chiffrée avec la clé maîtresse précédente est rechiffrée. La clé est générée déjà chiffrée. `SigningKeyService.current()` déchiffre à la demande, sans modifier les appelants (licences, entitlements, commandes, manifestes).
- Décision « chiffrement en base » plutôt que coffre externe : pas de secret manager disponible sur l'hébergement cible (R-12) ; la clé maîtresse reste hors base, dans l'environnement, distincte des clés MFA. Un coffre à références opaques reste la cible d'évolution, sans changement de schéma.

### D-L10-02 — Rôles PostgreSQL à privilèges minimaux

- `tools/db/roles.sql` (idempotent) crée `cc_migrator` (propriétaire des objets, exécute Flyway) et `cc_app` (rôle applicatif : lecture/écriture, ni superutilisateur ni propriétaire). `ALTER DEFAULT PRIVILEGES` accorde `SELECT, INSERT, UPDATE, DELETE` à `cc_app` sur les tables futures créées par `cc_migrator` ; `REVOKE UPDATE, DELETE, TRUNCATE` sur `cc_audit_event` (ajout seul au niveau base). Ce retrait est aussi appliqué par V8 : `roles.sql` exécuté sur une base vierge précède la création de la table. La base doit appartenir à `cc_migrator`.
- Flyway se connecte avec `CC_FLYWAY_USER` / `CC_FLYWAY_PASSWORD` (par défaut le compte applicatif, pour le développement sans rôles séparés). Les mots de passe ne sont jamais écrits par le script : `\password` en production, `tools/db/compose-init.sh` (valeurs `-dev` refusées en production) pour la pile locale.
- Pas de déclencheur d'ajout seul : la protection par privilèges suffit tant que l'application ne se connecte pas comme propriétaire, ce que le garde-fou vérifie.

### D-L10-03 — Garde-fou de démarrage en production

- `ProductionSafety` (actif uniquement si `CC_ENV=production`) refuse le démarrage si : cookie non sécurisé ; `CC_FORWARD_HEADERS_STRATEGY` vide ou `none` ; mot de passe de base vide ou valeur de développement ; clés MFA, secret de défi et clé maîtresse non distinctes ; rôle applicatif superutilisateur ou propriétaire de tables ; privilèges `UPDATE`/`DELETE`/`TRUNCATE` sur `cc_audit_event`.
- Le contrôle est exécuté avant la protection des clés de signature, pour que la cause de configuration soit signalée avant toute erreur de déchiffrement.

### D-L10-04 — En-têtes de sécurité, IP réelle, limitation par IP

- Politique de sécurité de contenu identique côté Spring Security et nginx : `default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; object-src 'none'` (`unsafe-inline` limité aux styles, injectés en ligne par Angular). Ajout de `Referrer-Policy: no-referrer`, `Permissions-Policy` restrictive, `X-Content-Type-Options: nosniff` ; nginx ajoute `X-Frame-Options: DENY` et HSTS.
- `CC_FORWARD_HEADERS_STRATEGY=native` derrière le proxy (nginx transmet `X-Forwarded-For` et `X-Forwarded-Proto`) : l'IP enregistrée en session et dans les tentatives de connexion est celle du client, pas celle du proxy.
- `AuthRequestThrottleFilter` : limitation glissante par adresse IP (`CC_AUTH_RATE_LIMIT` requêtes, défaut 10, par `CC_AUTH_RATE_WINDOW`, défaut 60 s) sur les `POST` de `/control/v1/operator/auth/`, avant tout travail de hachage ; refus `429 CC.RATE_LIMITED` avec `Retry-After`. Elle complète la limitation par e-mail (5 échecs / 15 min) en bornant le coût BCrypt des requêtes anonymes.

### D-L10-05 — Vérification hors ligne de la chaîne d'audit

- Mode `java -jar <jar> --verify-audit` : démarrage sans serveur ni migration, lecture paginée de `cc_audit_event`, recalcul de chaque empreinte (`AuditChainVerifier`, pur de Spring). Sortie `AUDIT_CHAIN_OK events=N headSequence=S headHash=H` (code 0) ou `AUDIT_CHAIN_BROKEN sequence=S verified=N reason=…` (code 1) ; raisons : trou de séquence, chaîne rompue (`prev_hash`), métadonnées illisibles, empreinte incohérente.

### D-L10-06 — Sauvegarde chiffrée, exercices de restauration et de retour arrière, charge

- `tools/backup/cc-backup.sh` : `pg_dump` format custom + tête de la chaîne d'audit + version de schéma, archive tar chiffrée GnuPG (AES-256, phrase secrète transmise par descripteur, jamais en argument), empreinte SHA-256 et manifeste JSON. `cc-restore.sh` : vérification de l'empreinte, déchiffrement, restauration dans une base vide uniquement (refus si non vide), contrôle que la tête d'audit ancrée est présente.
- Outils persistés sous `tools/gate6/` : `e2e.mjs` (42 contrôles), `restore-rollback-test.mjs` (20 contrôles, version précédente construite dans un worktree), `load.mjs` (5 scénarios, 1/10/50 simultanées). Base jetable obligatoire, aucune exécution sur la production.
- Retour arrière = restauration de la sauvegarde préalable à la mise en production : la version précédente ne peut pas émettre de licence sur un schéma V8 (clé privée chiffrée, illisible par elle), même si elle relit les licences déjà signées.

### D-L10-07 — SLO, secret manager et scanners

- Cibles SLO approuvées par le propriétaire ([`docs/hardening/SLO-SLI.md`](../hardening/SLO-SLI.md)) : disponibilité 99,5 %/mois, connexion opérateur p95 < 2 s, battement signé p95 < 500 ms, retrait de licence p95 < 300 ms, sauvegarde quotidienne (RPO 24 h), restauration sous 4 h (RTO). Les cibles de latence s'applient à la charge nominale (≤ 10 requêtes simultanées par type) ; la chaîne d'audit impose un ordre total des écritures (verrou adviser), donc la saturation se traduit par une file d'attente, sans erreur.
- gitleaks seul pour les preuves du lot, via image Docker (historique Git et arborescence, rapport expurgé) : 2 faux positifs dans l'historique, aucun fichier de secrets suivi, les alertes de l'arborescence portent sur des valeurs de démonstration (`archive/` ignoré, mots de passe jetables des scripts `tools/gate6/`, exclusions ciblées dans `.gitleaks.toml`). L'étape Trivy de la CI n'a jamais été exécutée (facturation) et le SBOM reste différé.
- Décision de coffre à secrets différée : clés dans l'environnement du service, fichiers `.env` hors dépôt, registre des risques mis à jour (R-12).

## Conséquences

- Une sauvegarde de la base ne suffit plus à falsifier des licences : il faut aussi `CC_SIGNING_MASTER_KEY`.
- `tools/db/roles.sql` doit être exécuté sur toute base nouvelle (les privilèges par défaut sont propres à chaque base) ; le garde-fou de production refuse le démarrage si l'audit reste modifiable par le rôle applicatif.
- La perte de `CC_SIGNING_MASTER_KEY` (et de la clé précédente) rend les clés privées indéchiffrables : sa sauvegarde séparée fait partie du runbook [`KEY-ROTATION.md`](../runbooks/KEY-ROTATION.md).
- La validation distante de la CI reste bloquée par la facturation du compte GitHub : les preuves de ce lot sont locales (base jetable), pas CI.

## Références

- [`docs/hardening/SECURITY-REVIEW.md`](../hardening/SECURITY-REVIEW.md), [`docs/hardening/SLO-SLI.md`](../hardening/SLO-SLI.md), [`docs/hardening/LOAD-TEST.md`](../hardening/LOAD-TEST.md), [`docs/hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md)
- [`docs/runbooks/`](../runbooks/README.md)
- [`docs/adr/CC-ADR-008-contrats-api-audit-correle.md`](CC-ADR-008-contrats-api-audit-correle.md), [`docs/blueprint/THREAT-MODEL.md`](../blueprint/THREAT-MODEL.md)
