# AUDIT & ANALYSE — CONTROL CENTER POUR AUTHORITY

- **Date** : 2026-12-17
- **Objet** : auditer le pack joint (`AUTHORITY_PRO_CONTROL_CENTER_BLUEPRINT.zip` + `CAHIER-DES-CHARGES.md`), l'état du projet `Documents\Authority Control Center` et les dépôts réels, puis analyser ce que devient « ce projet » transposé à **AUTHORITY** (et non AUTHORITY PRO).
- **Statut** : rapport d'audit et d'analyse — **aucun code modifié, aucun dépôt touché**.
- **Documents voisins** : [`AUDIT-AUTHORITY-PRO.md`](AUDIT-AUTHORITY-PRO.md) (audit du socle AUTHORITY PRO, phase 0), `pack-control-center/` (copie du pack).

Statuts utilisés : `EXISTING_VERIFIED`, `PARTIALLY_IMPLEMENTED`, `DOCUMENTED_ONLY`, `TO_DESIGN`, `PLANNED`, `DEFERRED`, `REJECTED`.

---

## 1. Résumé exécutif

1. **Le pack joint est un cadrage AUTHORITY PRO**, pas AUTHORITY : il vise une plateforme SaaS multi-tenants, 18 domaines, Angular + Spring Boot, agent distant mTLS, billing, marketplace, fournisseurs IA. Appliqué tel quel à AUTHORITY, il surdimensionne la cible et se trompe d'objet.
2. **AUTHORITY réel** est une application ERP distribuée en desktop Electron (1.0.15) + web + API NestJS/Prisma/PostgreSQL + portail PWA + companion X, en **édition mono-société (Fattorie Covelli)**, avec un registre de 39 modules, des licences **AUTH1 HMAC-SHA256** par instance et des mises à jour `.authupdate` non signées. Il n'existe ni multi-tenants SaaS, ni Angular/Spring, ni agent distant, ni broker.
3. **Un Control Center pour AUTHORITY a déjà existé** : le realm `super-admin` embarqué dans AUTHORITY (15 contrôleurs, TOTP + passkeys + clés de secours, licences, sauvegardes, audit, flags, modules, thunder, repair, assistant d'installation), détaché le 16/12 par le commit `5a85efe` vers `Documents\Qoder\2026-12-15\468ad47b\authority-control-center` (109 fichiers, commit `662d118`). C'est **la base fonctionnelle réelle du CC AUTHORITY** — mais ce n'est pas encore une application démarrable.
4. **Le projet `Documents\Authority Control Center`** (verticale TypeScript NestJS/Next, construite le 17/12 au matin sur le pack PRO) a été **gelé** (voir `AUDIT-AUTHORITY-PRO.md` §4 : « REJECTED pour réutilisation », décision d'une migration Angular + Spring Boot). Il n'a **aucun commit git**, aucun RBAC, aucune pagination, deux fichiers de test seulement ; des identifiants opérateur en clair traînent dans `scratch/`.
5. **Verdict** : « refaire ce projet pour AUTHORITY » ne signifie ni recopier le pack PRO, ni conserver la verticale TS telle quelle. La cible retenue est le **plan de contrôle multi-clients de la plateforme AUTHORITY** : clients (Fattorie Covelli = premier client), installations, licences/clés (document signé Ed25519), modules/entitlements, releases ; l'administration interne d'une instance reste dans AUTHORITY et passe par la liaison signée sortante (instance → CC). Les invariants du pack restent dus (MFA, moindre privilège, opérations tracées/idempotentes, audit chaîné, aucun SQL métier) ; billing, marketplace, support, notifications, IA, capacity planner, Ctrl+K et dependency explorer sont reportés.
6. **Décisions tranchées par le propriétaire le 2026-12-17** (voir `docs/adr/`) : cible **multi-clients dès le départ** avec Fattorie Covelli comme **premier client** (ADR-0001), stack **Angular + Spring Boot** (ADR-0002), licence en **document signé Ed25519** avec séparation licence/entitlement (ADR-0003), liaison **instance → CC par API signée sortante** (ADR-0004). Le code TS existant devient une référence fonctionnelle, pas une base de code.

---

## 2. Sources auditées

| Source | Chemin | Référence constatée | Rôle |
|---|---|---|---|
| Pack PRO joint | `Downloads\CAHIER-DES-CHARGES.md`, `Downloads\AUTHORITY_PRO_CONTROL_CENTER_BLUEPRINT.zip` (copie `scratch/blueprint/…`, `docs/pack-control-center/`) | v1.0.0 du 2026-12-17 | Exigences AUTHORITY **PRO** |
| Projet CC courant | `Documents\Authority Control Center` | dépôt git initialisé, **0 commit** ; verticale TS du 17/12 07:22–08:43 | Verticale gelée |
| Audit PRO existant | `Documents\Authority Control Center\docs\AUDIT-AUTHORITY-PRO.md` | 2026-12-17 | Phase 0 PRO |
| AUTHORITY (legacy) | `Documents\Qoder\2026-10-12\f0a3f41f\authority` | `main` HEAD `f32b085` ; 3 icônes PWA modifiées | Produit cible |
| CC historique extrait | `Documents\Qoder\2026-12-15\468ad47b\authority-control-center` | commit `662d118` (« extraction initiale… depuis authority 5b4200e ») | Ex-`super-admin` d'AUTHORITY |
| AUTHORITY PRO | `Documents\authority-pro` | `main` HEAD `3e739ba` | Hors sujet ici (couvert par l'audit PRO) |

Aucun test ni build n'a été exécuté pour ce rapport ; les constats viennent de la lecture du code, des migrations, des workflows et de `git`.

---

## 3. Ce que le pack PRO suppose — et ce que AUTHORITY est réellement

| Hypothèse du pack PRO | Réalité AUTHORITY (preuves) | Conséquence |
|---|---|---|
| Plateforme SaaS multi-clients, tenants, instances cloud/dédié/local | **Mono-société Fattorie Covelli** (décision 2026-12-16, commit `5a85efe`) ; pas de tenants ; « clients » = installations desktop/web | Le modèle `Client`/`Tenant` du pack et de la verticale TS est à redéfinir |
| Licences contractuelles + entitlements appliqués par un Runtime | `AUTH1.<base64url(JSON)>.<hex HMAC-SHA256>` par instance (`apps/api/src/license/license-key.ts`, `license-crypto.ts`), éditions `demo/starter/pro/enterprise` (`license-editions.ts`), évaluateur d'entitlements + guards (`entitlements/`, `modules-registry/*.guard.ts`), ancre registre/`PROGRAMDATA` (`license-anchor.service.ts`) | Le format signé Ed25519 de la verticale TS ne remplace pas `AUTH1` sans stratégie de transition |
| Remote agent mTLS, commandes signées, files durables | Aucun agent, aucun mTLS, aucun broker ; mises à jour `.authupdate` (`apps/electron/src/updates-format.js`) **sans signature** ; `updates/history.json` | `TO_DESIGN` — hors premier lot |
| 18 domaines (AI, billing, marketplace, support, notifications, capacity planner, Ctrl+K, dependency explorer…) | Rien de tout cela dans AUTHORITY ; concepts absents (`Builders`, `Engines`, `Commander` n'existent pas ; l'équivalent observation est `thunder`) | À reporter (`DEFERRED`) |
| Angular + Spring Boot + ArchUnit + Flyway | AUTHORITY et le CC extrait sont **NestJS + Prisma/PostgreSQL + Next.js** ; aucun code Spring/Angular dans AUTHORITY | Décision de stack à reprendre pour AUTHORITY |
| Audit append-only chaîné | AUTHORITY possède déjà un audit chaîné (`apps/api/src/audit/audit-chain.ts`, `audit.service.ts`, `outbox.service.ts`) + bouclier d'intégrité | À réutiliser par contrat, pas à réécrire |
| « Ne pas modifier le socle sans autorisation » | Le CC extrait importait directement les services internes d'AUTHORITY (`identity`, `license`, `audit`, `backup`, `shield`, `thunder*`, `prisma`) | Toute liaison hébergée exige un module de liaison côté AUTHORITY (autorisation explicite requise) |

Ce qui reste **valable pour AUTHORITY** dans le pack : les principes non négociables (§4 du cahier des charges) — découplage, contrats d'abord, pas de privilège SQL transversal, sécurité par défaut, opérations vérifiables, évolution additive, résilience, observabilité, pas de big bang — et les exigences de sécurité de l'agent/opérations (MFA, moindre privilège, idempotence, audit corrélé, pas de secret en clair).

---

## 4. Audit du projet courant (`Documents\Authority Control Center`)

### 4.1 Ce qui existe — `EXISTING_VERIFIED` (lecture de code)

- **Serveur** `server/src/` (NestJS 11, Prisma 6, PostgreSQL dédié `authority_control_center`, port 5440) : `operator` (login mot de passe argon2 → challenge MFA → TOTP 6 chiffres, clés de secours 3 codes, sessions cookie 30 min, logout/me), `clients`, `installations` (révocation), `licenses` (catalogue 4 plans, émission signée Ed25519 avec `stepUpCode` TOTP obligatoire, révocation), `agent` (`license/public-key`, `enroll`, `heartbeat`, `license/current`), `overview`, `audit` (chaîne SHA-256 avec `pg_advisory_xact_lock`), `health` (live/ready), `crypto` (Ed25519, HMAC requêtes, TOTP, base32, canonical JSON, jetons `CCENR-`).
- **Agent** `agent/src/index.ts` (SDK zéro dépendance : enrôlement, heartbeat signé, vérification de licence Ed25519).
- **Web** `web/src/app/` (Next.js 15) : `login`, `(console)` avec vue d'ensemble, `clients`, `installations`, `licences`.
- **Script e2e** `scripts/e2e-vertical.mjs` (~30 assertions) : chaîne complète opérateur → client → jeton → enrôlement → heartbeat → licence → pull → vérification → révocations → audit → logout.
- **Infra** : `docker-compose.yml` (db, api, web, caddy), `deploy/Caddyfile`, `.env(.example)`.

### 4.2 Écarts et faiblesses constatés

| Constat | Preuve | Impact |
|---|---|---|
| **Aucun commit git** | `git log` : branche `main` sans commit ; tout est non suivi | Travail non sauvegardé, non partageable, non relisible |
| **Verticale gelée / rejetée pour réutilisation** | `AUDIT-AUTHORITY-PRO.md` §4 (décision propriétaire 2026-12-17 : Angular + Spring, redémarrage phase 0) | Ne pas la présenter comme le socle cible sans nouvelle décision |
| **Pas de RBAC/ABAC** | aucun `role`/`permission` dans `schema.prisma` ni `server/src` | Un seul opérateur tout-puissant ; contraire au cahier des charges §5 et à la séparation des tâches |
| **Listes non paginées** | `clients.service.ts`, `installations.service.ts` sans `skip/take` ; seul `licenses.service.ts:85` plafonne `take: 100` | Contredit le critère d'acceptation « listes paginées » |
| **Couverture de tests minime** | seuls `server/src/crypto/crypto.spec.ts` et `agent/test/agent.test.js` (+ script e2e manuel) | Aucun test d'autorisation négatif, d'isolation, de rejeu automatisé |
| **Pas de CI, pas d'ADR, pas d'OpenAPI** | `.github/` absent ; `docs/adr/` vide | Gate 0/3 du pack non satisfaites |
| **Secrets opérateur en clair sur disque** | `scratch/e2e-operator.json` (email, mot de passe, secret TOTP) ; `scratch/provision.log` (secret TOTP, 3 clés de secours) — `scratch/` est ignoré par git mais lisible | **À faire tourner / supprimer** ; ne jamais recopier dans un autre projet |
| **Modèle métier orienté « parc »** | `Client`, `EnrollmentToken`, `Installation`, licence signée Ed25519 | Ne correspond pas à l'administration de l'instance Fattorie Covelli (voir §6) |

### 4.3 Ce qui mérite d'être conservé comme référence

- Le **contrat cryptographique** : document de licence signé Ed25519 avec `keyId`, vérification côté agent, anti-rejeu des requêtes signées, jetons d'enrôlement hachés, step-up TOTP pour émission/révocation.
- La **chaîne d'audit** (`audit.service.ts`) et les codes d'erreur explicites (`CC.SESSION_REQUIRED`, `CC.STEP_UP_REQUIRED`, `CC.INSTALLATION_REVOKED`).
- La **preuve e2e** locale : elle documente le comportement attendu d'un agent/installation, même si le code n'est pas repris tel quel.

---

## 5. Audit du Control Center historique d'AUTHORITY (extrait le 2026-12-16)

### 5.1 Contenu — `EXISTING_VERIFIED`

- 109 fichiers (283 dans le dossier avec `.git`), commit `662d118`, **aucun `package.json` ni ossature** : sources conservées sans perte mais non démarrables.
- **Serveur** `server/src/super-admin/` — 15 contrôleurs sous `api/super-admin/v1/*` :

| Contrôleur | Capacités |
|---|---|
| `super-admin` (auth) | login mot de passe + TOTP obligatoire en prod, `auth/recovery`, `health` |
| `passkey` | WebAuthn : statut, enrôlement par code, options/verify, credentials, logout |
| `access` | sessions du realm, révocation, purge des expirées |
| `audit` | journal, `export.csv`, `integrity` (bouclier) |
| `backups` | liste, téléchargement, vérification |
| `companies` (+ `modules`) | liste/statut des sociétés, activation/désactivation des modules par société |
| `flags` | lecture/création des feature flags |
| `industry-packs` | catalogue et application |
| `keys` | clés de licence émises : liste, création, `sold`, `revoke`, `export.csv` |
| `license` | statut, historique, `demo`, `activate` |
| `metrics` | métriques d'instance |
| `roles` | rôles et grants (`GET/PUT :code/grants`) |
| `thunder` | snapshot, métriques, règles CRUD, DLQ, outbox-DLQ, disjoncteurs (open/reset) |
| `users` | liste, création, provisioning par défaut, statut, reset mot de passe, rôle |
| `repair-legacy` | façade diagnostic/réparation héritée |
| `setup` | assistant de première installation |

- **Web** `web/src/app/super-admin/` : 21 fichiers (login, passkey enroll, console `(cc)/` avec `page, access, accounts, audit, backups, flags, jobs, keys, license, metrics, modules, passkeys, repair, roles, rules`).
- **Electron** : `owner-account.js` (gate SID propriétaire), `installer.nsh` (`owner.sid`, `console.flag`), hooks retirés de `main.js` (raccourci `Ctrl+Alt+Shift+C`).
- **Schéma** `schema.cc.prisma` : `IamSuperAdminMembership`, `IamRecoveryCode`, `IamPasskeyCredential/Enrollment/Challenge`, `LicIssuedKey` ; 5 migrations historiques.
- **Sécurité du realm** : TOTP obligatoire en prod, passkeys, clés de secours `XXXXX-XXXXX` (argon2id, usage unique, rotation), cookie `authority_super_admin_session` TTL 15 min, audit chaîné, MFA/challenge signé HMAC.

### 5.2 Limites — constats

1. **Pas autonome** : importe directement des modules internes d'AUTHORITY (`identity`, `common/session-cookie`, `audit`, `license`, `backup`, `modules-registry`, `master-data`, `shield`, `thunder*`, `prisma`, `RepairFacade`) — voir `docs/INTEGRATION.md` du dossier extrait.
2. **Monolithique à l'instance** : lit la base AUTHORITY via les services Nest ; ce n'est pas un plan de contrôle distant. L'hébergement séparé exige un **module de liaison** côté AUTHORITY (`/api/partner/v1/*` signé ou tunnel) qui n'existe pas encore.
3. **Tables CC encore dans la base AUTHORITY** (`iam_super_admin_membership`, `iam_recovery_code`, `iam_passkey_*`, `lic_issued_key`) : retirées du schéma Prisma mais non migrées vers une base dédiée.
4. **Clé partagée** : `AUTHORITY_MFA_ENCRYPTION_KEY` servait à la fois au chiffrement TOTP et à la dérivation de la clé `doc-seal` d'AUTHORITY → à séparer.
5. **Dettes AUTHORITY connexes** (hors CC mais bloquantes pour lui) :
   - `.authupdate` non signé (`updates-format.js` : SHA-256 seul) → à signer avant toute distribution de mise à jour par le CC ;
   - routes `/dev` désormais gardées (`apps/web/src/app/dev/layout.tsx` → `notFound()` via `devRoutesEnabled()`) — correctif constaté au HEAD `f32b085` ;
   - mono-société encore partielle (sélecteur de société, société `OTHER` de test) ; i18n IT incomplet ; guides à 1.0.7 vs app 1.0.15.
6. **`repair` et `thunder` sont des surfaces puissantes** : à traiter comme opérations sensibles (approbation, expiration, audit), pas comme des boutons libres.

---

## 6. Analyse : que veut dire « pour AUTHORITY » ?

Le pack PRO décrit un **Control Plane multi-clients**. AUTHORITY étant une édition **mono-société Fattorie Covelli**, deux lectures sont possibles — il faut trancher :

| Option | Contenu | Preuves d'existence | Verdict (ADR-0001) |
|---|---|---|---|
| **A — Administration de l'instance AUTHORITY** (utilisateurs, rôles, modules, flags, industry packs, licence active, clés émises, sauvegardes, audit, thunder, repair) | Exactement ce que faisait le realm `super-admin` extrait, relié à l'instance (locale ou hébergée via contrat signé) | 15 contrôleurs, 21 pages, tests extraits | **Reste dans AUTHORITY** ; exposé au CC par la liaison signée (ADR-0004), pas réécrit dans le CC |
| **B — Gestion d'un parc d'installations** (clients, enrôlement desktop/web, heartbeat, licence signée Ed25519, mises à jour) | Ce que construit la verticale TS gelée | verticale TS + agent SDK | **ACCEPTÉ comme cœur du CC** : multi-clients dès le départ, Fattorie Covelli premier client ; nécessite signature des mises à jour et transition de licence |

Conséquence sur le modèle de données (cœur du CC) : `platform_customer`, `managed_instance`, `enrollment_token`, `license_document`, `issued_key`, `module_catalog`/`entitlement_assignment`, `release`, `audit_record`, `operation`, `admin_identity`. L'instance AUTHORITY garde `company` (Fattorie Covelli pour le pilote), `users`, `roles`, `module_activation`, `feature_flag`, `backup_ref` ; le CC ne les lit qu'à travers le contrat de liaison.

**Licence / entitlement** : AUTHORITY applique déjà `AUTH1` (HMAC) + éditions + évaluateur d'entitlements (`license-editions.ts`, `entitlement-evaluator.service.ts`, `module.guard.ts`). Le CC ne doit pas inventer un second mécanisme d'application. Transition éventuelle vers un document signé (Ed25519, `keyId`) : lecture double pendant une période, tests sur poste séparé, jamais d'installation sur le poste de production.

---

## 7. Matrice de capacités — cahier des charges (18 domaines) confronté à AUTHORITY

| # | Domaine du pack | État pour AUTHORITY | Preuve / commentaire |
|---|---|---|---|
| 01 | Command Dashboard | `PARTIALLY_IMPLEMENTED` | page d'overview du CC extrait et de la verticale TS ; pas de vue santé consolidée distante |
| 02 | Client & Tenant Management | `REJECTED` (SaaS) / `PARTIALLY_IMPLEMENTED` (société unique) | mono-société Fattorie Covelli ; CC extrait = liste/statut de sociétés ; verticale TS = modèle `Client` multi-clients à écarter ou à requalifier |
| 03 | Instance & Environment Manager | `PARTIALLY_IMPLEMENTED` | AUTHORITY desktop 1.0.15 + web ; verticale TS : `Installation` (DESKTOP/WEB, révocation, heartbeat) ; pas d'inventaire de versions/agents |
| 04 | License & Entitlement | `PARTIALLY_IMPLEMENTED` | `AUTH1` HMAC + éditions + entitlements + guards (AUTHORITY) ; CC extrait : `license` (statut/historique/demo/activate) et `keys` (`LicIssuedKey` créer/vendu/révoquer/exporter) ; verticale TS : Ed25519 + step-up (format différent) |
| 05 | Global Identity & Access | `PARTIALLY_IMPLEMENTED` | CC extrait : TOTP + passkeys + clés de secours + rôles/grants + sessions + `users` ; verticale TS : opérateur unique, sans rôles ; AUTHORITY : identité métier (`apps/api/src/identity`) |
| 06 | Module & Feature Registry | `EXISTING_VERIFIED` (AUTHORITY) + `PARTIALLY_IMPLEMENTED` (CC) | `modules-registry` (catalogue, activation, flags, capacités, guards), CC extrait : `modules` par société, `flags`, `industry-packs` |
| 07 | Builders & Engines | `REJECTED` (hors périmètre AUTHORITY) | concepts absents d'AUTHORITY |
| 08 | Release & Update Manager | `PARTIALLY_IMPLEMENTED` | `.authupdate` (format non signé), `updates/history.json`, workflow `release-desktop.yml` ; aucun catalogue de releases côté CC |
| 09 | Commander & Connectivity | `PARTIALLY_IMPLEMENTED` (équivalent Thunder) | `thunder` : monitor, métriques, règles, DLQ, outbox-DLQ, disjoncteurs (CC extrait) ; pas de Commander |
| 10 | Infrastructure & Resource | `PARTIALLY_IMPLEMENTED` | `metrics` du CC extrait, sauvegardes ; pas de planificateur de capacité |
| 11 | Security & Compliance | `PARTIALLY_IMPLEMENTED` | audit + intégrité (bouclier), accès/sessions, passkeys ; pas de coffre de secrets, pas de SBOM/vulnérabilités côté CC |
| 12 | AI & Model Management | `DEFERRED` | absent d'AUTHORITY |
| 13 | Audit & Activity Center | `EXISTING_VERIFIED` | audit chaîné AUTHORITY (`audit-chain.ts`, `audit.service.ts`), CC extrait `audit` + `export.csv` + `integrity` ; verticale TS : chaîne SHA-256 sans endpoint de vérification |
| 14 | Health, Diagnostics & Repair | `PARTIALLY_IMPLEMENTED` | `/health/live`, `/health/ready` (AUTHORITY) ; `repair` (AUTHORITY + CC extrait) sans workflow d'approbation |
| 15 | Billing & Finance | `DEFERRED` | aucun |
| 16 | Marketplace | `DEFERRED` | aucun |
| 17 | Support & Customer Success | `DEFERRED` | aucun |
| 18 | Communication & Notifications | `DEFERRED` | notifications métier AUTHORITY uniquement |
| T | Ctrl+K / Dependency Explorer / Capacity Planner | `DEFERRED` | aucun |
| T | Configuration Center | `PARTIALLY_IMPLEMENTED` | flags + settings + industry packs dans AUTHORITY/CC extrait ; pas de schéma/versioning/rollback unifié |
| NFR | Sécurité / perf / résilience / UX | `PARTIALLY_IMPLEMENTED` | MFA prod oui (CC extrait), RBAC/ABAC non ; pagination absente (verticale) ; pas de file durable hors outbox AUTHORITY ; web FR seule, pas de design system ni d'états offline/stale traités |

---

## 8. Contradictions et décisions à valider

| ID | Sujet | Constat | Proposition à valider |
|---|---|---|---|
| CC-A-01 | **Stack** | Le pack et la décision PRO du 2026-12-17 imposent Angular + Spring Boot ; AUTHORITY et le CC extrait sont NestJS/Next/Prisma | **ACCEPTÉ (2026-12-17)** : Angular + Spring Boot, modular monolith, PostgreSQL dédié — `ADR-0002`. Le TS extrait et la verticale sont la référence fonctionnelle uniquement |
| CC-A-02 | **Périmètre cible** | Option A (instance Fattorie Covelli) vs option B (parc d'installations) | **ACCEPTÉ (2026-12-17)** : CC multi-clients dès le départ, Fattorie Covelli = premier client, offre universelle desktop hybride + en ligne ensuite — `ADR-0001` |
| CC-A-03 | **Liaison AUTHORITY** | Le CC hébergé ne peut pas importer les services internes ; il faut un module de liaison signé côté AUTHORITY (`/api/partner/v1/*`) + audit chaîné, ou un mode local | **ACCEPTÉ (2026-12-17)** : liaison instance → CC par API signée sortante, aucun port entrant, aucun SQL métier — `ADR-0004`. Ajout de l'agent dans le dépôt AUTHORITY soumis à autorisation explicite |
| CC-A-04 | **Licence** | `AUTH1` HMAC en production (desktop 1.0.15) vs document Ed25519 de la verticale | **ACCEPTÉ (2026-12-17)** : document signé Ed25519 (clé privée au CC, `keyId`, vérif hors-ligne + revalidation + révocation), séparation licence/entitlement — `ADR-0003`. Transition `AUTH1` du pilote à préciser (double émission ou mise à jour du pilote) |
| CC-A-05 | **Mises à jour** | `.authupdate` non signé | **TRANCHÉ (2026-12-17)** : aucune mise à jour distribuée par le CC au pilote ; le catalogue releases n'accepte que des manifestes signés (signature côté AUTHORITY = lot ultérieur, autorisation explicite) — `ADR-0005` |
| CC-A-06 | **Clés** | `AUTHORITY_MFA_ENCRYPTION_KEY` partagée entre TOTP et `doc-seal` | **TRANCHÉ (2026-12-17)** : clés propres au CC (`CC_MFA_ENCRYPTION_KEY`, `CC_MFA_CHALLENGE_SECRET`, `CC_LICENSE_SIGNING_KEY`), jamais partagées avec AUTHORITY — `ADR-0005` |
| CC-A-07 | **Base CC** | Tables CC encore dans la base AUTHORITY | **TRANCHÉ (2026-12-17)** : base dédiée neuve `authority_cc`, aucun import des tables `iam_*`/`lic_issued_key` laissées intactes côté AUTHORITY — `ADR-0005` |
| CC-A-08 | **Verticale TS** | Gelée mais seul code e2e du « parc » | **TRANCHÉ (2026-12-17)** : archivée localement dans `archive/verticale-ts/` (hors git), secrets `scratch/` supprimés, serveurs arrêtés ; référence fonctionnelle uniquement — `ADR-0005` |

---

## 9. Risques principaux

| # | Risque | Gravité | Mitigation |
|---|---|---|---|
| R1 | Identifiants opérateur (mot de passe, TOTP, clés de secours) en clair dans `scratch/` | **Haute** | Révoquer/supprimer `scratch/e2e-operator.json`, `scratch/provision.log` et le compte de test ; ne rien recopier |
| R2 | Aucun commit git dans `Authority Control Center` | **Haute** | Commit initial ou archivage avant toute réécriture ; ne pas perdre les preuves |
| R3 | Choisir Angular/Spring pour AUTHORITY = double stack et réécriture de 109 fichiers déjà écrits en TS | Moyenne | Décision CC-A-01 avec chiffrage simple (fichiers réutilisables vs à réécrire) |
| R4 | Le CC extrait n'est pas démarrable et dérive d'AUTHORITY `5a85efe` | Moyenne | Le figer comme source de vérité fonctionnelle ; créer l'ossature et découpler les imports listés dans `docs/INTEGRATION.md` |
| R5 | Licence `AUTH1` vs Ed25519 : rupture des installations 1.0.15 | **Haute** | Double lecture, `keyId`, tests sur poste séparé, jamais d'install sur la prod |
| R6 | Accès SQL transversal au dépôt AUTHORITY | **Haute** | Interdit par le pack ; passer exclusivement par le contrat de liaison + audit |
| R7 | Surfaces `repair`, `users`, `keys`, `backups` sans approbation ni RBAC | Moyenne | Opérations L2/L3 : justification, approbation, expiration, idempotency key, audit |
| R8 | `.authupdate` non signé | **Haute** | Signature du manifeste avant tout canal de mise à jour |
| R9 | Reprise intégrale du pack PRO → dérive de périmètre | Moyenne | Limiter aux domaines 01–06, 08–11, 13–14 ; reporter le reste |
| R10 | Clé MFA partagée avec `doc-seal` | Moyenne | Rotation et séparation des clés |

---

## 10. Plan proposé par lots (aucun code avant validation)

| Lot | Objectif | Contenu | Critère de sortie |
|---|---|---|---|
| **L0 — Décisions** | Trancher CC-A-01 à CC-A-08 | **ADR-0001 à ADR-0005 acceptés le 2026-12-17** (`docs/adr/`) : cible, stack, licence Ed25519, liaison signée, décisions complémentaires (CC-A-05 à CC-A-08 tranchés ; `CC-ADR-009` superseded) | — |
| **L1 — Hygiène sécurité** | Neutraliser R1/R2/R10 | **Exécuté (2026-12-17)** : secrets `scratch/` supprimés, serveurs TS arrêtés, verticale archivée dans `archive/verticale-ts/` (hors git), `.gitignore` racine, commit initial | Aucun secret en clair ; dépôt versionné |
| **L2 — Ossature CC** | Application autonome démarrable | Stack retenue ; base PostgreSQL dédiée ; realm opérateur (mot de passe + TOTP prod + clés de secours + passkeys) ; RBAC minimal (rôles plateforme) ; audit chaîné ; health ; CI | Build reproductible, CI verte, MFA + audit + health |
| **L3 — Liaison instance → CC** | Contrat signé sortant, sans SQL métier | Endpoints CC `/v1` : `enroll` (jeton usage unique), `heartbeat` signé, `license/current`, révocation, catalogue modules ; agent résident dans l'instance AUTHORITY (sortant, sans port entrant) ; opérations idempotentes et journalisées ; ajout au dépôt AUTHORITY = **autorisation explicite** | Tests d'autorisation négatifs, de rejeu, d'isolation ; aucun accès SQL ; aucun shell distant |
| **L4 — Verticale multi-clients** | Parcours complet de bout en bout | Angular + Spring + PostgreSQL : opérateur MFA → client (Fattorie Covelli) → jeton d'enrôlement → installation enrôlée → heartbeat → licence Ed25519 → pull/vérification → révocation → audit chaîné | E2E, audit corrélé, pagination, rôles opérateur |
| **L5 — Licences & entitlements** | Document signé Ed25519 et droits par module | Émission/révocation avec step-up MFA, `keyId` + rotation, statut/historique, `issued_key`, entitlements par module/quota ; transition `AUTH1` du pilote (double émission ou mise à jour) ; pas de second moteur d'application | Compatibilité démontrée sur poste séparé |
| **L6 — Exploitation** | Sauvegardes, audit, thunder, repair | Vérification/téléchargement sauvegardes ; export/intégrité audit ; métriques/règles/DLQ/disjoncteurs ; repair avec approbation | Opérations sensibles tracées et approuvées |
| **L7 — Mises à jour & parc** | Catalogue releases, `.authupdate` signé, inventaire d'installations, heartbeat côté instance | Cœur multi-clients (ADR-0001) ; peut être scindé : inventaire/heartbeat dès L4, catalogue/mises à jour en L7 | Décision CC-A-02 |
| **Reportés** | — | Billing, marketplace, support, notifications, IA, capacity planner, Ctrl+K, dependency explorer, multi-tenants | `DEFERRED` explicite |

---

## 11. Conclusion

- **Le pack fourni n'est pas le cahier des charges d'AUTHORITY** : c'est celui d'AUTHORITY PRO. Pour AUTHORITY, il faut en garder la doctrine de sécurité et d'exploitation, pas les 18 domaines ni la stack par défaut.
- **Le vrai Control Center d'AUTHORITY existe déjà sous forme extraite** (`authority-control-center`, commit `662d118`) : c'est le point de départ fonctionnel le plus fiable ; il doit être rendu autonome, adossé à une base dédiée, et relié à AUTHORITY par un contrat signé.
- **Le projet `Documents\Authority Control Center`** (verticale TS) est une preuve technique utile (crypto, audit, e2e) mais **gelée, non commitée, incomplète (pas de RBAC, pas de pagination, tests insuffisants) et à risque de secrets** ; il ne doit pas être présenté comme le produit cible sans décision contraire.
- **Prochaine étape recommandée** : ADR-0001 à ADR-0005 acceptés le 2026-12-17 ; **L1 exécuté** ; enchaîner **L2** (ossature Angular + Spring Boot, base dédiée `authority_cc`, realm opérateur MFA, audit chaîné, health, CI). Transition `AUTH1` du pilote tranchée (`ADR-0005` : double émission) à mettre en œuvre en L5.

*Fin du rapport — aucun code modifié.*
