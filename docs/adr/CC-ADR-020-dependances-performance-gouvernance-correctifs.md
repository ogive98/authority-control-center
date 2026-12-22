# CC-ADR-020 — Dépendances, performance et gouvernance des correctifs (remédiation audit du 2026-12-22)

- **Statut** : Accepted (2026-12-22)
- **Portée** : remédiation des findings de sécurité E1–E11 de l'audit écosystème et application ciblée du guide de performance au Control Center, sans migration Flyway ni changement de contrat `/control/v1`. Durcissement des dépendances (Spring Boot, Angular, PostgreSQL, Node.js d'outillage), exposition Actuator, compression HTTP des actifs statiques, chargement paresseux des écrans Angular, projections SQL explicites, déchiffrement de clé privée à la demande, limites mémoire des conteneurs, gouvernance Dependabot / Trivy / SBOM.
- **Traçabilité** : le propriétaire a demandé le 2026-12-22 d'enchaîner toutes les phases de la remédiation proposée (« enchaîne toutes les phases proprement, avec tous les tests »). Les choix de conception internes sont **owner-delegated** (`design-only`, datés 2026-12-22, aucune acceptation ADR distincte revendiquée).
- **Contexte** : l'audit sécurité fourni le 2026-12-22 (E1–E11) et le guide de performance associé ont été confrontés au code du Control Center. Plusieurs constats étaient surévalués ou non applicables au CC (Angular déjà corrigé en 22.3.2, pas de SSR, Node.js limité au build, PostgreSQL 16.15 déjà corrigé pour E9/E11) ; les écarts réels portaient sur les versions épinglées (Spring Boot 4.1.2, PostgreSQL flottant `16-alpine`, Node.js non épinglé), l'exposition Actuator `heapdump`, l'absence de Gov dépendances (Dependabot, scans d'images, SBOM en CI) et le poids du bundle initial Angular. Le détail des corrections d'audit est consigné dans [`../hardening/REMEDIATION-2026-12-22.md`](../hardening/REMEDIATION-2026-12-22.md).

## Décisions

### D-REM-01 — Versions épinglées et à jour

- Backend : Spring Boot `4.1.2` → `4.1.4` (`backend/pom.xml`), Java 21 inchangé. Images Docker épinglées : `maven:3.9.16-eclipse-temurin-21`, `eclipse-temurin:21.0.13.1_2-jre` (le runtime applique `apt-get upgrade` et retire le binaire `pebble` inutilisé de l'image de base Ubuntu 26.04).
- Frontend : Angular framework et `@angular/compiler-cli` `22.3.2` → `22.3.4` (`@angular/cli` et `@angular/build` restent `22.3.2`, dernière version publiée) ; `engines.node` `>=24.24.0 <25` ; `.nvmrc` `24.24.0` ; images `node:24.24-alpine` et `nginx:1.31.11-alpine`.
- Base : `postgres:16-alpine` → `postgres:16.16-alpine` dans `docker-compose.yml` et le service PostgreSQL de la CI (`migrations`).
- CI : Node.js `24.24.0` pour les jobs documentation et frontend.
- E4/E5 (Angular) étaient déjà corrigés en amont pour le CC selon la vérification des avis ; la montée en 22.3.4 est appliquée par précaution et alignement. E6 (SSR), E8 (HTTP/2 Node en production) et E3 (path matching) ne s'appliquent pas au CC ; E7 (Node) ne concerne que l'outillage de build, épinglé malgré tout.

### D-REM-02 — Exposition Actuator réduite (E1, E2)

- `application.yml` : `management.endpoint.heapdump.access: none` (propriété Spring Boot 4.1 ; `enabled: false` de l'audit n'est pas la clé de ce modèle) ; l'exposition reste `health,info` et `show-details: never`.
- Vérifié sur base jetable : `/actuator/health` et `/actuator/info` répondent `200` ; sans session `/actuator` et `/actuator/heapdump` renvoient `401` ; avec session opérateur `/actuator` liste seulement `health` et `info`, `/actuator/heapdump` et `/actuator/env` renvoient `404`.
- Aucun endpoint applicatif n'est monté sous `/health/**`, `/livez` ou `/readyz` ; le contrôle de santé applicatif est `/control/v1/health`.

### D-REM-03 — Compression HTTP des actifs statiques uniquement

- `frontend/nginx.conf` : `gzip on` (niveau 5, `gzip_min_length 1024`, `gzip_vary on`) pour `text/plain`, `text/css`, `text/javascript`, `application/javascript`, `application/json`, `image/svg+xml` ; `gzip off` dans `location /control/` pour ne pas compresser les réponses API (CSP et en-têtes inchangés).
- Preuve locale : `main-*.js` servi avec `Content-Encoding: gzip` et `Vary: Accept-Encoding` ; `/control/v1/health` répond sans `Content-Encoding`, taille complète, CSP présente. Brotli et un cache public CDN sont rejetés (pas de CDN dans la cible VPS + Compose ; le proxy reste la seule bordure).

### D-REM-04 — Chargement paresseux des écrans Angular

- `frontend/src/app/app.routes.ts` : tous les écrans sauf `ShellPage` passent en `loadComponent` (connexion, MFA, clients, instances, licences, entitlements, commandes, registre, releases, facturation, marketplace, support, audit, éditions, opérateurs). Les gardes et redirections sont inchangés.
- Effet mesuré au build : bundle initial `681,06 kB` brut / `141,77 kB` transféré → `353,83 kB` brut / `91,06 kB` transféré (chunks paresseux par écran, plus d'avertissement de budget).

### D-REM-05 — Projections SQL explicites

- Les 19 `select *` / `select c.*` des dépôts JDBC (`TelemetryStore`, `CommandStore`, `EntitlementStore`, `InstanceStore`, `LicenseStore`, `RegistryStore`, `ReleaseStore`, `MarketplaceStore`) sont remplacés par des listes de colonnes explicites (constantes `COLUMNS` / `C_COLUMNS`, sous-requête latérale Marketplace détaillée). Aucun `select *` ne subsiste dans `backend/src/main/java`.
- La pagination par curseur, les index et les requêtes restent inchangés ; aucun cache de lecture n'est introduit.

### D-REM-06 — Déchiffrement de la clé privée à la demande

- `SigningKeyService.publicKeyInfo()` lit la clé publique active sans déchiffrer la clé privée ; `current()` reste le seul chemin qui déchiffre `private_key_pkcs8_enc` (licences, entitlements, commandes, manifestes). La clé privée n'est plus déchiffrée pour une simple lecture de clé publique.
- Tests ajoutés (`SigningKeyServiceTest`, 2 tests Mockito) : `publicKeyInfo` n'appelle jamais `SigningKeyCrypto.decrypt`, `current` déchiffre à la demande.

### D-REM-07 — Limites mémoire des conteneurs

- `docker-compose.yml` : `mem_limit: 1g` sur le service `backend`.
- `backend/Dockerfile` : `java -XX:MaxRAMPercentage=75 -jar /app/app.jar` (JVM consciente du conteneur). Le stage de build utilise `mvn` de l'image épinglée `maven:3.9.16-eclipse-temurin-21` (même version que le wrapper) au lieu de `./mvnw`, qui retéléchargeait Maven dans le conteneur. Pas de `-Xms` = `-Xmx` ni de pool Hikari réduit sans mesure.

### D-REM-08 — Gouvernance des dépendances et de la chaîne d'approvisionnement

- `.github/dependabot.yml` : mises à jour hebdomadaires (lundi) pour Maven `/backend`, npm `/frontend`, images Docker `/backend` et `/frontend`, `docker-compose` à la racine et GitHub Actions, groupes minor/patch, limite de 5 PR par écosystème.
- `.github/workflows/ci.yml` : correction du job `migrations` (connexion Flyway avec `cc_migrator` et mot de passe fixé, la base appartenant à ce rôle) ; ajout du job `images` — construction des images backend et frontend puis deux scans Trivy bloquants sur HIGH/CRITICAL corrigeables (`ignore-unfixed: true`, même `trivyignore`). Le job `security` existant conserve gitleaks, le scan Trivy `fs` et le SBOM CycloneDX.
- Cadence mensuelle, revue des alertes et critères de merge consignés dans [`../hardening/PATCH-POLICY.md`](../hardening/PATCH-POLICY.md).

### D-REM-09 — Propositions de performance rejetées ou différées

- **Rejetées** : cache de session opérateur (la révocation immédiate et la lecture indexée de `token_hash` priment) ; audit asynchrone ou par lots (l'ordre total et l'intégrité priment ; le verrou consultatif existant est conservé) ; cache de licence ou licence JWT-like (risque de servir une licence révoquée) ; PgBouncer, Redis/Caffeine/Bloom (inutiles à la volumétrie cible et contraires à la simplicité de la pile) ; `lazy-initialization` (risqué sans warm-up et non justifié) ; `verifyBatch` Ed25519 (aucun profil de charge ne le demande) ; cache CDN public des manifestes (endpoints authentifiés, pas de CDN) ; pagination par page/offset (le curseur est conservé) ; ThreadLocal `Cipher` (réutilisation de `Cipher` non nécessaire).
- **Différées** : `ChangeDetectionStrategy.OnPush` (G5), comparaison A/B des threads virtuels (G7), `@defer` / virtual scrolling / ETag conditionnel (G8) — à réévaluer sur données de production, sans gain démontré à ce stade.

### D-REM-10 — Correctifs du premier passage CI distant (2026-12-22)

- Le premier passage GitHub Actions débloqué (run `51058790343`, commit `c2e407c`) a validé `frontend` et `security` et révélé quatre échecs : `backend/mvnw` non exécutable (mode Git `100644` → `100755`), chemin `../tools/db/roles.sql` erroné dans le job `migrations` (corrigé en `tools/db/roles.sql`), lien Markdown vers l'archive locale ignorée par Git (`docs/adr/README.md`, remplacé par une mention en code), et vulnérabilités HIGH corrigeables dans les images (`pebble` + paquets Ubuntu 26.04 côté backend ; `nginx:1.27.5-alpine` sur Alpine 3.21.3 côté frontend).
- Images durcies : backend `eclipse-temurin:21.0.13.1_2-jre` avec `apt-get upgrade` et suppression du binaire `pebble` non utilisé ; frontend `nginx:1.31.11-alpine` avec `apk upgrade --no-cache`.
- Le passage suivant (run `51070967676`, commit `231ff41`) est vert sur les 6 jobs (`documentation`, `frontend`, `security`, `backend`, `migrations`, `images`). Les scans Trivy locaux des paquets OS des deux images reconstruites ne trouvent aucune vulnérabilité HIGH/CRITICAL corrigeable.

## Conséquences

- Les images Docker et la CI n'utilisent plus de tags flottants pour PostgreSQL, Node.js, Maven, Temurin et nginx ; toute montée de version passe par une PR Dependabot et les tests locaux. Les runtimes appliquent les correctifs de sécurité de leur distribution au build (`apt-get upgrade`, `apk upgrade`).
- La CI distante GitHub Actions est validée le 2026-12-22 par le run `51070967676` (commit `231ff41`) : 6/6 jobs verts, preuve `gh run view`. Le premier passage `51058790343` avait échoué sur quatre causes corrigées par D-REM-10. La validation CI reste à renouveler après chaque évolution et aucune preuve de production n'est revendiquée.
- Aucune migration V1–V11 modifiée, aucun contrat `/control/v1` modifié, aucune donnée de production touchée.

## Références

- [`docs/hardening/REMEDIATION-2026-12-22.md`](../hardening/REMEDIATION-2026-12-22.md), [`docs/hardening/PATCH-POLICY.md`](../hardening/PATCH-POLICY.md)
- [`docs/hardening/LOAD-TEST.md`](../hardening/LOAD-TEST.md), [`docs/hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md), [`docs/hardening/SLO-SLI.md`](../hardening/SLO-SLI.md)
- [`docs/blueprint/THREAT-MODEL.md`](../blueprint/THREAT-MODEL.md), [`docs/RISK-REGISTER.md`](../RISK-REGISTER.md)
