# REMÉDIATION AUDIT SÉCURITÉ ET PERFORMANCE — 2026-12-22

- **Date** : 2026-12-22
- **Décision** : [CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md)
- **Politique de maintien** : [`PATCH-POLICY.md`](PATCH-POLICY.md)
- **Sources** : audit sécurité écosystème fourni le 2026-12-22 (findings E1–E11) et guide de performance associé, confrontés au code du Control Center.
- **Périmètre** : Control Center uniquement (`backend/`, `frontend/`, `docker-compose.yml`, CI, documentation). Aucune migration Flyway modifiée (V1–V11 figées), aucun contrat `/control/v1` modifié, aucune installation ni aucun test sur la production.
- **Preuves** : locales sur bases jetables du conteneur `cc-gate6-pg` (PostgreSQL 16.16, port 5441) et build frontend local, complétées par la CI distante GitHub Actions. Le premier passage du 2026-12-22 (run `51058790343`, commit `c2e407c`) a révélé quatre échecs corrigés au §6 ; le passage suivant (run `51070967676`, commit `231ff41`) est vert sur les 6 jobs (`gh run view`).

## 1. Corrections apportées à l'audit

L'audit fusionnait deux dépôts et comportait plusieurs surestimations ou incohérences pour le Control Center. Vérifications faites contre le code et les versions amont :

| Finding | Constat de l'audit | Réalité pour le Control Center | Traitement |
|---|---|---|---|
| E1 | Heapdump Actuator, Spring Boot 4.1.2 | Réel : endpoint non désactivé explicitement ; exposition déjà limitée à `health,info` | Spring Boot **4.1.4** ; `management.endpoint.heapdump.access: none` (clé Boot 4.1, et non `enabled: false`) ; vérifié : `401` sans session, `404` avec session |
| E2 | Contournement d'auth Jersey sur `/health/**`, `/livez`, `/readyz` | Mapping Actuator limité à `health,info` ; aucun endpoint applicatif sous ces chemins ; pas de Jersey côté CC | Spring Boot 4.1.4 ; vérification du mapping sur instance jetable : seuls `health` et `info` listés, `env`/`heapdump` `404` authentifié |
| E3 | Path matching slash final | Finding marqué `authority-pro` par l'audit, non applicable au CC | Couvert par Spring Boot 4.1.4 |
| E4/E5 | Angular XSS host binding / reverse tabnabbing, `22.3.2` à corriger en `≥ 22.3.3` | L'audit confond `22.3.x` et `22.3.2` ; les correctifs amont étaient déjà présents en 22.3.2 selon la vérification | Montée en **22.3.4** (framework + `compiler-cli`) par précaution ; CLI/build en 22.3.2, dernière version publiée |
| E6 | Angular SSR SSRF / fuite d'identifiants | Non applicable : le CC n'utilise pas le SSR Angular | Sans objet |
| E7 | Node.js CVE-2026-143941 (HTTP/2) | Node.js n'est utilisé qu'au **build** et pour l'outillage ; aucun runtime Node en production | Node épinglé **24.24.0** (`.nvmrc`, `engines.node`, CI, `node:24.24-alpine`) |
| E8 | Node.js épuisement mémoire HTTP/2 | Non applicable au runtime de production (JRE + nginx) ; build déjà couvert par l'épinglage 24.24.0 | Sans objet côté runtime ; Node 24.24 épinglé côté build |
| E9 | PostgreSQL CVE-2026-15741 | 16.15 déjà corrigé pour E9 ; le CC utilisait un tag flottant `postgres:16-alpine`, donc version non maîtrisée | Image épinglée **`postgres:16.16-alpine`** dans `docker-compose.yml` et en CI |
| E10 | PostgreSQL 52 CVE cumulées (dont CVE-2026-116328) | Réel pour toute version `< 16.16` | Même correctif : **16.16** épinglé et vérifié (`server_version = 16.16`) |
| E11 | PostgreSQL CVE-2026-6464 | 16.15 déjà corrigé pour E11 | Couvert par l'épinglage 16.16 |
| Décompte | « 7 + 7 → 11 uniques », colonnes « 5 partagés » | Incohérence du rapport : 7 identifiants sont marqués `[PARTAGÉ]` (E1, E2, E4, E5, E7, E9, E11) et 4 ne le sont pas (E3, E6, E8, E10) | Décompte retenu : 11 uniques, 7 partagés, 4 spécifiques |
| CI | Audit : scans et SCA à ajouter | Les jobs CI existaient mais n'avaient jamais tourné (facturation) ; Trivy ne scannait que le système de fichiers ; pas de Dependabot ; job `migrations` cassé pour PostgreSQL 16 (base appartenant à `cc_migrator` mais connexion Flyway en `cc_ci`) | Job `migrations` corrigé ; job `images` (build + Trivy images) ajouté ; `.github/dependabot.yml` créé ; gitleaks, Trivy `fs` et SBOM conservés |

Le durcissement Spring Boot de l'audit (`heapdump.enabled: false`, `base-path`) a été adapté au modèle de configuration Spring Boot 4.1 : `management.endpoint.heapdump.access: none`, `management.endpoints.web.exposure.include: health,info`, `management.endpoint.health.show-details: never`, base path Actuator par défaut sans slash final. Aucune modification de `application-prod.yml` n'a été nécessaire (un seul `application.yml`).

## 2. Phases exécutées

### Phase 0 — Référence initiale

- Versions constatées : Spring Boot 4.1.2, Angular 22.3.2, `postgres:16-alpine` flottant, images Node/Maven/Temurin/nginx flottantes ou non épinglées dans la CI, pas de `.nvmrc`, pas de Dependabot, pas de scan d'images en CI.
- Références existantes : tests backend 130, suites E2E 42 + 88 + 66 + 98, exercice de restauration 20/20 (15 s), charge 6/6 attestations (référence du 2026-12-19), Angular initial 681,06 kB brut / 141,77 kB transféré.
- Base jetable dédiée `cc-gate6-pg` recréée sur l'image PostgreSQL 16.16 (port 5441) pour tous les E2E.

### Phase 1 — Mise à niveau des dépendances (commit `573a137`)

- Spring Boot `4.1.4`, Angular framework/`compiler-cli` `22.3.4`, CLI/build `22.3.2`, TypeScript `~6.0.2`, `engines.node` `>=24.24.0 <25`, `.nvmrc` `24.24.0`.
- Images épinglées : `postgres:16.16-alpine`, `node:24.24-alpine`, `nginx:1.31.11-alpine`, `maven:3.9.16-eclipse-temurin-21`, `eclipse-temurin:21.0.13.1_2-jre` ; CI Node `24.24.0` et PostgreSQL `16.16-alpine`. Le runtime backend applique `apt-get upgrade` et retire le binaire `pebble` inutilisé ; le runtime frontend applique `apk upgrade` (voir §6).
- Actuator : `management.endpoint.heapdump.access: none`.
- Preuves : tests backend 130/130 (1 ignoré), build Angular réussi, suites E2E 294/294 sur PostgreSQL 16.16, qualification des migrations 11 migrations appliquées/validées sur base neuve.

### Phase 2 — Correctifs de performance à faible risque (commit `723826f`)

- `nginx.conf` : gzip des actifs statiques uniquement, `gzip off` sur `/control/`.
- Routes Angular en `loadComponent` sauf `ShellPage` : bundle initial 353,83 kB brut / 91,06 kB transféré, chunks paresseux par écran, plus d'avertissement de budget.
- 19 `select *` / `select c.*` remplacés par des projections explicites dans 8 dépôts JDBC ; aucun `select *` restant dans `backend/src/main/java`.
- Clé publique lue sans déchiffrer la clé privée (`SigningKeyService.publicKeyInfo`), tests Mockito ajoutés (2).
- `docker-compose.yml` : `mem_limit: 1g` backend ; `backend/Dockerfile` : `-XX:MaxRAMPercentage=75`. Le stage de build Docker utilise le Maven 3.9.16 de l'image de base épinglée `maven:3.9.16-eclipse-temurin-21` (même version que le wrapper) au lieu de re-télécharger Maven via `./mvnw` dans le conteneur.
- Preuves : tests backend 132/132 (1 ignoré), build Angular réussi, suites E2E 294/294, restauration 20/20, charge 6/6, gzip vérifié, heapdump inaccessible, `nginx -t` et `docker compose config -q` valides.
- Propositions rejetées et différées : voir [CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md) D-REM-09.

### Phase 3 — Gouvernance, CI et documentation

- `.github/workflows/ci.yml` : job `migrations` corrigé (`cc_migrator` + mot de passe fixé, env `CC_CI_DB_USER/PASSWORD`) ; job `images` ajouté (build des deux images, deux scans Trivy bloquants HIGH/CRITICAL corrigeables avec `trivyignore`).
- `.github/dependabot.yml` : Maven, npm, Docker backend/frontend, docker-compose, GitHub Actions, regroupement minor/patch, hebdomadaire.
- `tools/gate6/restore-rollback-test.mjs` : version de schéma courante paramétrable (`CC_GATE6_CURRENT_SCHEMA_VERSION`, défaut 11), commit de référence Gate 6 `12d47e1` (schéma V7) par défaut, libellés « base migrée » au lieu de « V8 » ; rejeu sans variable d'environnement.
- Documentation : CC-ADR-020, [`PATCH-POLICY.md`](PATCH-POLICY.md), présent rapport, mises à jour README, architecture, modèle de menace, registre des risques, charge, restauration, SLO/SLI et runbooks.

## 3. Preuves locales finales (2026-12-22)

| Contrôle | Commande / portée | Résultat |
|---|---|---|
| Tests backend | `cd backend && ./mvnw -B test` | **132 tests, 0 échec, 0 erreur, 1 ignoré** |
| Build frontend | `cd frontend && npm run build` | réussi ; bundle initial 353,83 kB brut / 91,06 kB transféré ; avertissement `EBADENGINE` local (Node v24.19.0 < 24.24.0), build non bloqué |
| Documentation | `node tools/check-docs.mjs` | OK (liens et fichiers requis) |
| Configuration Compose | `docker compose config -q` | OK |
| Configuration nginx | `nginx -t` (image `nginx:1.31.11-alpine`, configuration montée, hôte `backend` résolu) | syntaxe OK |
| Build image backend | `docker build -t authority-control-center-backend:ci ./backend` | image construite (Maven 3.9.16 de l'image de base, JRE `eclipse-temurin:21.0.13.1_2-jre`, paquets Ubuntu mis à jour, `pebble` absent) |
| Build image frontend | `docker build -t authority-control-center-frontend:ci ./frontend` | image construite (`node:24.24-alpine` pour le build, `nginx:1.31.11-alpine` + `apk upgrade` pour le service) |
| Scan Trivy image backend (paquets OS) | `aquasec/trivy:0.70.0 image --pkg-types os --severity HIGH,CRITICAL --ignore-unfixed --exit-code 1` | **0 vulnérabilité** (Ubuntu 26.04, 140 paquets) ; `pebble` absent |
| Scan Trivy image frontend (paquets OS) | même commande sur l'image frontend | **0 vulnérabilité** (Alpine 3.24.4, 72 paquets) |
| CI distante | GitHub Actions, run `51070967676` (commit `231ff41`) | **6/6 jobs verts** : `documentation`, `frontend`, `security`, `backend`, `migrations`, `images` |
| Gzip statique | nginx + `main-*.js` + `Accept-Encoding: gzip` | `200`, `Content-Encoding: gzip`, `Vary: Accept-Encoding` |
| API sans gzip | nginx + `/control/v1/health` (mock) | `200`, aucune `Content-Encoding`, CSP présente, corps complet |
| Actuator | instance jetable `authority_cc_heapdump`, port 8115 | `health`/`info` 200 ; `/actuator` et `/actuator/heapdump` 401 sans session ; authentifié : `/actuator` liste `health`/`info`, `/actuator/heapdump` et `/actuator/env` **404** |
| E2E durcissement | `node tools/gate6/e2e.mjs` | **42/42** |
| E2E identité | `node tools/gate6/identity-e2e.mjs` | **88/88** |
| E2E Marketplace | `node tools/gate6/marketplace-e2e.mjs` | **66/66** |
| E2E Support | `node tools/gate6/support-e2e.mjs` | **98/98** |
| Total E2E | 4 suites, base jetable PostgreSQL 16.16 | **294/294** |
| Qualification migrations | `MigrationQualificationTest` sur base neuve `authority_cc_ci` | **1/1** ; 11 migrations appliquées et validées (PostgreSQL 16.16) |
| Restauration / retour arrière | `node tools/gate6/restore-rollback-test.mjs` (sans variable) | **20/20** ; précédent `12d47e1` (V7) → courant V11 ; **RTO 18 000 ms** (18 s, 4 h cible) |
| Charge | `node tools/gate6/load.mjs` | **6/6 attestations**, 15 scénarios, 0 erreur ; p95 nominaux (10 simultanées) : login 651 ms, heartbeat 282 ms, license 72 ms |

### Détail du rejeu de charge (2026-12-22)

| Scénario | Simultanéité | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | débit (req/s) | erreurs |
|---|---|---|---|---|---|---|---|
| health | 1 | 16 | 18 | 19 | 23 | 68,0 | 0 |
| health | 10 | 7 | 14 | 19 | 25 | 1273,6 | 0 |
| health | 50 | 33 | 61 | 67 | 68 | 1379,5 | 0 |
| login | 1 | 259 | 281 | 290 | 290 | 3,8 | 0 |
| login | 10 | 444 | 651 | 694 | 694 | 20,6 | 0 |
| login | 50 | 1524 | 2216 | 2371 | 2371 | 21,5 | 0 |
| heartbeat | 1 | 32 | 47 | 57 | 65 | 32,3 | 0 |
| heartbeat | 10 | 85 | 282 | 415 | 488 | 87,5 | 0 |
| heartbeat | 50 | 613 | 980 | 1296 | 1847 | 73,1 | 0 |
| license | 1 | 18 | 35 | 45 | 51 | 48,8 | 0 |
| license | 10 | 60 | 72 | 78 | 85 | 163,5 | 0 |
| license | 50 | 352 | 561 | 703 | 833 | 126,0 | 0 |
| me | 1 | 16 | 21 | 29 | 41 | 66,5 | 0 |
| me | 10 | 10 | 17 | 23 | 33 | 907,4 | 0 |
| me | 50 | 35 | 58 | 63 | 66 | 1283,2 | 0 |

Les p95 nominaux restent conformes aux cibles SLO (login < 2 000 ms, heartbeat < 500 ms, license < 300 ms) avec une marge d'environ 3× à 7×. Les valeurs diffèrent de la référence du 2026-12-19 (login 437 ms, heartbeat 180 ms, license 48 ms) : mesures sur poste local partagé, générateur, serveur et base sur la même machine ; aucune erreur ni dégradation fonctionnelle. À 50 simultanées, la file d'attente du verrou consultatif d'audit reste la cause de la hausse, comme documenté dans [`LOAD-TEST.md`](LOAD-TEST.md).

## 4. Limites et points non couverts

1. **CI distante** : validée le 2026-12-22 par le run GitHub Actions `51070967676` sur le commit `231ff41` (6/6 jobs verts, preuve `gh run view`). Le premier passage `51058790343` avait échoué sur quatre causes corrigées au §6 ; la CI reste à rejouer après chaque évolution et ne constitue pas une preuve de production.
2. **Node.js local** : le poste utilise Node v24.19.0, sous le seuil `>=24.24.0` des `engines` ; le build émet un avertissement `EBADENGINE` mais réussit. La CI et l'image Docker utilisent 24.24.0. Mettre le poste à jour via `.nvmrc` (`nvm use`).
3. **Images Docker** : les images `authority-control-center-backend:ci` et `authority-control-center-frontend:ci` ont été reconstruites localement à partir des images de base épinglées (`postgres:16.16-alpine`, `node:24.24-alpine`, `nginx:1.31.11-alpine`, `maven:3.9.16-eclipse-temurin-21`, `eclipse-temurin:21.0.13.1_2-jre`). Les scans Trivy locaux portent sur les paquets OS (`--pkg-types os`) : 0 vulnérabilité HIGH/CRITICAL corrigeable et `pebble` absent ; la base Java DB de Trivy (972 Mo) n'a pas été téléchargée localement faute de bande passante. Le job CI `images` a exécuté le scan complet (incluant les jars) et est vert (run `51070967676`).
4. **Audit ligne à ligne** (V3.3 de l'audit) non réalisé dans cette remédiation ; aucune revue applicative exhaustive n'est revendiquée.
5. **Exercices en production** non réalisés (interdits par les contraintes) : rejouer charge externe, restauration sur données réelles et `--verify-audit` avant ouverture.
6. **Performance différée** : `OnPush` (G5), threads virtuels (G7), `@defer`/virtual scrolling/ETag (G8) non implémentés, faute de besoin démontré.
7. **R-12 (coffre à secrets)** toujours ouvert : les secrets restent en variables d'environnement ; décision de coffre à références opaques différée avant le multi-opérateurs.

## 5. Fichiers modifiés ou ajoutés

- Backend : `backend/pom.xml`, `backend/src/main/resources/application.yml`, `backend/Dockerfile`, `backend/mvnw` (mode exécutable), `backend/src/main/java/com/authority/cc/licensing/application/SigningKeyService.java`, `backend/src/test/java/com/authority/cc/licensing/application/SigningKeyServiceTest.java`, projections SQL des 8 dépôts.
- Frontend : `frontend/package.json`, `frontend/package-lock.json`, `frontend/nginx.conf`, `frontend/src/app/app.routes.ts`, `frontend/Dockerfile`.
- Racine / CI : `docker-compose.yml`, `.nvmrc`, `.github/workflows/ci.yml`, `.github/dependabot.yml`.
- Outils : `tools/gate6/restore-rollback-test.mjs`.
- Documentation : `docs/adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md`, `docs/adr/README.md`, `docs/hardening/PATCH-POLICY.md`, `docs/hardening/REMEDIATION-2026-12-22.md`, `docs/hardening/LOAD-TEST.md`, `docs/hardening/RESTORE-AND-ROLLBACK-TEST.md`, `docs/hardening/SLO-SLI.md`, `docs/blueprint/ARCHITECTURE-CC.md`, `docs/blueprint/THREAT-MODEL.md`, `docs/RISK-REGISTER.md`, `README.md`, `docs/runbooks/BACKUP-RESTORE.md`, `docs/runbooks/RELEASE-ROLLBACK.md`.

## 6. Reprise de la CI distante — 2026-12-22

Le premier passage GitHub Actions débloqué (run `51058790343`, commit `c2e407c`) a confirmé `frontend` et `security` verts et révélé quatre échecs réels, corrigés dans le commit `231ff41` :

| Job | Échec constaté | Correction |
|---|---|---|
| `backend` | `./mvnw: Permission denied` (mode `100644` dans Git) | mode exécutable `100755` enregistré dans Git |
| `migrations` | `psql: ../tools/db/roles.sql: No such file or directory` | chemin corrigé en `tools/db/roles.sql` (racine du dépôt) |
| `documentation` | lien Markdown vers `docs/archive/scope-legacy-authority/`, dossier ignoré par Git (`archive/` dans `.gitignore`) | archive mentionnée en code, sans lien Markdown |
| `images` | image backend : 8 HIGH (paquets Ubuntu 26.04 + `pebble` gobinary) ; le scan local a aussi montré 80 HIGH/CRITICAL dans l'ancienne image frontend (`nginx:1.27.5-alpine`, Alpine 3.21.3), non atteinte par le job car le backend échouait avant | backend `eclipse-temurin:21.0.13.1_2-jre` + `apt-get upgrade` + suppression `/usr/bin/pebble` ; frontend `nginx:1.31.11-alpine` + `apk upgrade` |

Le passage suivant (run `51070967676`, commit `231ff41`) est vert sur les 6 jobs (`documentation`, `frontend`, `security`, `backend`, `migrations`, `images`). Les scans Trivy locaux des images reconstruites ne trouvent aucune vulnérabilité HIGH/CRITICAL corrigeable sur les paquets OS (`--pkg-types os`) et le binaire `pebble` n'est plus présent ; le job `images` valide le scan complet en CI.
