# ARCHITECTURE CIBLE — Control Center AUTHORITY PRO

- **Date** : 2026-12-17 — Phase 1 (Blueprint)
- **Périmètre** : AUTHORITY PRO uniquement (CC-ADR-009) ; legacy AUTHORITY hors périmètre.
- **Statut** : proposition Gate 1.

## 1. Contexte et positionnement

Le Control Center (CC) est le **Control Plane** de la plateforme **AUTHORITY PRO**. Le **Data Plane** reste le Runtime AUTHORITY PRO (dépôt `C:\Users\admin\Documents\authority-pro`). Le CC est une application indépendante (CC-ADR-001) à qui il est interdit :

- d'accéder en SQL aux bases métier ou aux bases d'identité d'AUTHORITY PRO ;
- d'utiliser un privilège SQL global ou un `platform_scope` / bypass RLS (ADR-0003 du socle) ;
- d'exposer des données d'un client à un autre ;
- d'exécuter des shell ou scripts arbitraires sur une instance ;
- de réimplémenter les moteurs du Runtime (Commander ADR-0031, registry ADR-0029, catalogue ADR-0030, entitlement/flags ADR-0032, AI Gateway ADR-0033) : il les gouverne par contrat.

```mermaid
flowchart LR
  OP[Opérateur plateforme<br/>navigateur] -->|HTTPS session + CSRF + step-up| EDGE[Caddy / TLS]
  EDGE --> WEB[Console Angular 22]
  EDGE --> API[CC API Spring Boot]
  WEB -->|/control/v1| API
  subgraph CC["Control Center (application indépendante)"]
    API
    DB[(PostgreSQL admin<br/>dédiée)]
    API --> DB
  end
  INST[Instance AUTHORITY PRO<br/>agent sortant] -->|HTTPS/mTLS + requête signée<br/>enroll, heartbeat, pull| EDGE
  API -.->|plus tard : commandes<br/>allowlistées signées (Gate 5)| INST
  INST -. "contrat d'application<br/>(ADR d'impact séparé, non appliqué)" .-> RT[Runtime AUTHORITY PRO<br/>Data Plane]
  RT --- BIZ[(données métier<br/>jamais vues par le CC)]
```

## 2. Bounded contexts du CC (modular monolith)

Un seul déployable Spring Boot, packages fermés par module (ArchUnit), layout par module : `domain/`, `application/`, `infrastructure/`, `presentation/`, `contracts/` (aligné sur le pack et le socle). Communication inter-modules : ports/applications publiés uniquement ; aucune requête croisée directe entre repositories.

| Contexte | Responsabilité | Entités principales | Priorité pilote |
|---|---|---|---|
| `identity` | Opérateurs, sessions, MFA TOTP, clés de secours, step-up, amorçage CLI | `operator`, `operator_session`, `operator_recovery_code`, `operator_login_attempt` | oui |
| `access` | RBAC/ABAC : rôles, permissions, politiques, décisions d'accès (`read/create/update/approve/execute/revoke/export`) | `role`, `permission`, `role_permission`, `operator_role_assignment`, `policy` | squelette (activation progressive) |
| `audit` | Journal d'administration append-only, corrélation, preuve d'intégrité ; export CSV audité en lecture seule par séquence croissante avec champs du chaînage (`prevHash`/`hash`), filtres et plafond, intégrité vérifiable hors ligne (L20) | `audit_record` | oui |
| `customers` | Références clients/tenants de la plateforme (pas de provisioning de tenants) | `platform_customer`, `tenant_reference` | oui |
| `instances` | Instances gérées, installations/agents, jetons d'enrôlement, heartbeat | `managed_instance`, `installation`, `enrollment_token` | oui |
| `licensing` | Droit contractuel signé (émission, révocation, états, clés de signature ; rotation avec fenêtre de chevauchement `overlap_until` et statut d'expiration `OK|EXPIRING|EXPIRED` en lecture seule, L19) | `license`, `license_event`, `signing_key` | oui |
| `entitlements` | Affectation séparée des capacités (modules, quotas, limites) | `entitlement_assignment`, `entitlement_limit` | oui (contrat) |
| `operations` | Modèle d'opération administrative (états, approbation, idempotence, corrélation) | `operation`, `approval` | squelette |
| `agent-gateway` | Surface `/control/v1` consommée par les agents (enrôlement lié L17, heartbeat, pulls, bootstrap signé de démarrage L16, rotation de clé d'installation L17), diagnostics de flotte en lecture seule du bootstrap (L18) et export CSV audité du rapport de flotte (L19) | — (contrats) | oui (passif) |
| `registry`, `releases` | Gouvernance par contrat (déclaration agent fermée, qualification de cycle de vie, manifestes de release signés, pull agent) — sans exécution de déploiement distant | livré en L7 (CC-ADR-013) | livré |
| `supervision` | Observabilité en lecture seule : états de connexion dérivés, activité commandes (débit, latence, taux d'échec, 7 jours), historique d'opérations, alertes calculées dont `RUNTIME_BOOTSTRAP_REFUSING`/`RUNTIME_BOOTSTRAP_STALE` (L18) et `SIGNING_KEY_EXPIRING`/`SIGNING_KEY_EXPIRED` (L19, plateforme) — aucune écriture, aucune table propre | vue dérivée (aucune entité) | livré en L8 (CC-ADR-014), complété L18 (CC-ADR-028) et L19 (CC-ADR-029) |
| `billing` | Facturation commerciale du Control Center : offres et tarifs, abonnements, factures (brouillon → émise → payée/annulée), encaissements manuels, tableau de bord MRR/ARR/encours — domaine autonome séparé du métier ERP (DEC-014), sans connecteur de paiement ni donnée comptable client | `billing_plan`, `billing_subscription`, `billing_invoice`, `billing_payment` | livré en L9.1 (CC-ADR-015, hors pilote) |
| `metrics` | Point de scrape Prometheus dédié protégé par jeton Bearer, jauges métier (clients, instances, licences, abonnements, tickets, consentements, alertes, bootstrap runtime `pulls_24h`/`refusals_24h`/`stale_installations`, clé de signature `signing_key.age_seconds`/`signing_key.overlap_active` L19, supervision externe `external.probe.up`/`external.availability.percent`/`external.probe.age.seconds` L24), build et SLO ; aucun secret exposé, Actuator limité à `health,info` | aucune table propre | livré en L15 (CC-ADR-025), complété L18 (CC-ADR-028) et L19 (CC-ADR-029) |
| `alerts` | Canaux d'alerte `LOG` et `WEBHOOK` signés HMAC-SHA256, déduplication, relances et plafond de tentatives, alerte de test idempotente | `alert_delivery` | livré en L15 (CC-ADR-025) |
| `notifications`, `ai` | Capacités du pack hors pilote ; notifications e-mail différées (aucun envoi de message réel) ; AI Gateway non retenu dans le CC (évaluation DEC-013, moteur Runtime ADR-0033) | — | différé |
| `marketplace` | Marketplace du Control Center : éditeurs, fiches, versions semver revues et certifiées, manifestes signés Ed25519, catalogue opérateur, droits par client/instance, pull agent filtré | `marketplace_publisher`, `marketplace_listing`, `marketplace_version`, `marketplace_grant` | livré en L9.2 (CC-ADR-018, hors pilote) |
| `oidc` | Fournisseur d'identité OIDC/OAuth2 : clients par édition, Authorization Code + PKCE S256, jetons JWT EdDSA, JWKS, userinfo, révocation, refresh opaques rotatifs avec détection de rejeu ; aucun secret de signature chez les clients | `oidc_client`, `oidc_auth_code`, `oidc_refresh_token` | livré en L14 (CC-ADR-024) |
| `authenticity` | Vérification publique des documents signés AUTHORITY (enveloppe v1 Ed25519, état licence en base) et émission d'une assertion de cache hors ligne signée | aucune table propre | livré en L14 (CC-ADR-024) |
| `slo` | Mesure continue des SLO : échantillonnage des 4 SLI par filtre servlet, agrégats conservateurs par minute en mémoire puis `cc_slo_minute` (V13, purgé par le service SLO au-delà de `cc.slo.retention-days` défaut 35), API de synthèse multi-fenêtres, statuts sauvegarde/restauration depuis manifestes locaux, alertes journalisées `SLO_ALERT` ; console hébergeant la carte de rétention d'exploitation et la purge manuelle ADMIN (L20) | `slo_minute` | livré en L12 (CC-ADR-022) |
| `retention` | Rétention d'exploitation (L20) : purge planifiée par lots et déclenchement manuel ADMIN des données périssables déjà mortes (tentatives de connexion, sessions opérateur/portail closes, codes et jetons OIDC morts, livraisons d'alertes), statut en lecture seule (lignes éligibles par cible, dernière purge), opération L2 `RETENTION_PURGE` idempotente auditée `RETENTION_PURGED`, purge planifiée `SYSTEM` sans bruit à vide ; jamais l'audit/les opérations/les licences ; aucune migration (V1–V18) | aucune table propre (purge des tables existantes) | livré en L20 (CC-ADR-030) |
| `secrets` | Coffre de secrets (L22) : résolution de références opaques `file:`/`env:` (empreinte SHA-256 tronquée, jamais la valeur/le chemin), garde-fou de production `CC_SECRET_REQUIRE_OPAQUE`, statut ADMIN en lecture seule, rotation en ligne ADMIN de `mfa-encryption-key`/`mfa-challenge-secret`/`signing-master-key` (step-up, `Idempotency-Key`, audit `SECRET_ROTATED` par empreintes, écriture atomique restaurée, rechiffrement des données et bascule du trousseau en mémoire) ; aucune migration (V1–V19) | aucune table propre | livré en L22 (CC-ADR-032) |
| `pra` | Plan de reprise (L23) : synthèse en lecture seule de la sauvegarde, de l'exercice de restauration et des exécutions planifiées (`GET /control/v1/operator/pra/status`) — état `NOT_CONFIGURED|DEGRADED|OK|FAILED`, plan RPO 24 h/RTO 14 400 s/exercice ≤ 90 jours, contrôles `BACKUP_FRESHNESS`/`SCHEDULED_BACKUP`/`RESTORE_DRILL` ; s'appuie sur les manifestes non secrets de `CC_SLO_STATUS_DIR` ; aucune migration (V1–V19) | aucune table propre | livré en L23 (CC-ADR-033) |
| `external-supervision` | Supervision externe (L24) : sonde hors processus `tools/supervision/cc-external-probe.sh` (manifestes non secrets `external-probe-*.json` dans `CC_EXTERNAL_STATUS_DIR`, repli `CC_SLO_STATUS_DIR`), API lecture seule `GET /control/v1/operator/external-supervision/status` (états `NOT_CONFIGURED|MISSING|UP|DOWN|STALE`, disponibilité 24 h, échecs consécutifs, 20 relevés récents), alertes `SLO_EXTERNAL_PROBE_*` et jauges `cc_slo_external_*` ; aucune migration (V1–V19) | aucune table propre | livré en L24 (CC-ADR-034) |
| `support` | Support & Customer Success : tickets et SLA dérivés, affectation/commentaires/statuts/satisfaction, diagnostic sous consentement temporaire (lecture seule télémétrie/registry déjà reçus), interventions déclarées, documentation, historique client, tableau de bord, console de support distant sous abonnement actif et consentement `ALL` temporaire (vues lecture seule auditées, commandes allowlistées signées, révocation automatique, refus journalisés) | `support_ticket`, `support_ticket_event`, `support_diagnostic_consent`, `support_intervention`, `support_article`, `support_remote_session`, `support_remote_action` | livré en L9.3 (CC-ADR-019, hors pilote) ; support distant L15 (CC-ADR-025) |

### Flux principaux (pilote)

1. **Opérateur** : login mot de passe → défi MFA → session cookie (HttpOnly, SameSite=Lax, Secure en prod) + CSRF ; actions sensibles = step-up TOTP + raison ; toute mutation sensible crée une `operation` corrélée (`correlation_id`, `idempotency_key`) et un `audit_record`.
2. **Émission** : opérateur → `license` (droit seul, document signé) ; affectation d'entitlements séparée.
3. **Enrôlement** : opérateur génère un jeton à usage unique à durée limitée → l'agent de l'instance (connexion sortante) le présente avec sa clé/certificat → `installation` créée et liée à `managed_instance`.
4. **Cœur** : l'agent envoie un heartbeat signé (version, santé, horloge) et pull la licence courante et ses entitlements ; au démarrage automatique (L16, CC-ADR-026), un seul appel signé `GET /control/v1/installations/current/bootstrap` retourne l'identité installation/instance/client, les droits courants et un bundle Ed25519 v1 à hashs canoniques, vérifié avec la clé publique de l'historique puis conservé en cache jusqu'à `offlineCacheUntil` ; l'intégration cliente (L17, CC-ADR-027) lie l'installation dès l'enrôlement (`edition`, `environment`), expose `keyFingerprint` SHA-256 SPKI à l'opérateur, permet la rotation de la clé d'installation et fournit le client runtime de référence ; les diagnostics de flotte (L18, CC-ADR-028) exposent en lecture seule l'état de bootstrap par installation (`NEVER_PULLED|HEALTHY|STALE|REFUSED|REVOKED`), le dernier pull/refus et les compteurs 24 h, avec filtres serveur du journal d'audit, jauges Prometheus et alertes de supervision ; l'exploitation des clés (L19, CC-ADR-029) ajoute le statut de rotation ADMIN (âge, expiration, chevauchement), les alertes `SIGNING_KEY_EXPIRING`/`SIGNING_KEY_EXPIRED` et l'export CSV audité du rapport de flotte (`bootstrap-report`, filtre édition, anti-injection de formule).
5. **Révocation** : opérateur révoque licence ou installation → l'agent reçoit un refus explicite (`403`, code stable) au prochain appel.
6. **Audit** : chaque étape produit des `audit_record` reliés par `correlation_id`.

## 3. Frontières et propriété des données

| Donnée | Propriétaire | Le CC y accède |
|---|---|---|
| Clients/tenants référencés, instances gérées, licences, entitlements, opérations, approbations, alertes, identités opérateurs, politiques, audit admin | **CC** (base admin dédiée) | lecture/écriture via ses modules |
| Tenants, sociétés, utilisateurs, sessions, rôles, données métier, flags/permissions effectifs, audit tenant/control-plane d'AUTHORITY PRO | **Runtime AUTHORITY PRO** | **jamais** (ni SQL, ni API d'admin) |
| Clés privées de signature, secrets MFA, clés de secours | CC | chiffrés/en coffre ; jamais en logs/exports |
| Données commerciales / facturation du Control Center (offres, abonnements, factures, encaissements manuels) | **CC** (base admin dédiée, V7) | lecture/écriture via le module `billing` ; domaine séparé du métier ERP (DEC-014), aucune donnée comptable cliente, aucun connecteur de paiement (CC-ADR-015) |
| Catalogue Marketplace du Control Center (éditeurs, fiches, versions certifiées, manifestes signés, droits) | **CC** (base admin dédiée, V10) | lecture/écriture via le module `marketplace` ; aucun binaire hébergé, aucune exécution ni installation distante ; pull agent filtré par édition et droit (CC-ADR-018) |
| Support du Control Center (tickets, événements, consentements de diagnostic, interventions, documentation, sessions distantes et actions) | **CC** (base admin dédiée, V11 et V16) | lecture/écriture via les modules `support` et `support.remote` ; consentement temporaire ≤ 7 jours pour lire en lecture seule télémétrie et registry **déjà reçus** ; session distante L15 bornée par un abonnement `ACTIVE` et un consentement `ALL` temporaire, lecture seule des données déjà reçues et commandes de la liste blanche signée, chaque vue/refus audité ; aucune donnée ERP, aucun shell, aucune base client (CC-ADR-019, CC-ADR-025) |
| Données comptables / ERP des clients | **Runtime AUTHORITY PRO** (ou ERP client) | **jamais** |

## 4. Stack et exigences techniques

- Backend : **Java 21**, **Spring Boot 4.1.4** (aligné socle), Maven Wrapper, Spring Security, Spring Session JDBC, Flyway, springdoc (OpenAPI versionné dans le dépôt + test de dérive), Micrometer/Prometheus, ArchUnit, Spotless, JaCoCo ; runtime `eclipse-temurin:21.0.13.1_2-jre` durci au build (`apt-get upgrade`, binaire `pebble` retiré). Actuator exposé en `health,info` uniquement (`heapdump.access: none`, `show-details: never`) — CC-ADR-020.
- Base : **PostgreSQL 16.16** dédiée (`authority_control_center`) en image épinglée `postgres:16.16-alpine`, migrations Flyway expand/contract (V1–V19 ; V1–V8 gelées ; V17 index-only sur l'audit ; V18 additive `cc_signing_key.overlap_until` ; V19 additive `cc_audit_anchor`).
- Frontend : **Angular 22.3.4** (framework et `@angular/compiler-cli` ; `@angular/cli`/`@angular/build` 22.3.2 ; signaux/zoneless, comme le socle), routes paresseuses par écran, i18n FR/EN/IT/AR + RTL, thème sombre/clair, design tokens graphite/noir + lime + cyan (phase 2), CSP stricte ; `nginx:1.31.11-alpine` gzip les actifs statiques uniquement (`gzip off` sur `/control/`) ; build Node.js **24.24.0** (`.nvmrc`, `node:24.24-alpine`).
- Déploiement : **VPS + Docker Compose** (api, db, Caddy TLS), indépendant du déploiement AUTHORITY PRO ; secrets par variables/coffre (références opaques uniquement) ; sauvegarde quotidienne planifiée sur l'hôte par unités systemd `cc-backup.service`/`cc-backup.timer` et wrapper `tools/backup/cc-backup-scheduled.sh` (L23, CC-ADR-033), manifestes non secrets dans `CC_SLO_STATUS_DIR` ; sonde de santé externe toutes les minutes par `cc-external-probe.service`/`cc-external-probe.timer` et `tools/supervision/cc-external-probe.sh` (L24, CC-ADR-034), manifestes non secrets `external-probe-*.json` dans `CC_EXTERNAL_STATUS_DIR` (repli `CC_SLO_STATUS_DIR`).
- Non-fonctionnel : listes paginées (curseur), pas de polling agressif (SSE/WS seulement si justifié), tâches longues asynchrones, timeout/retry/backoff, `Idempotency-Key`, outbox/inbox seulement sur besoin prouvé (DEC-007), tests unitaires/intégration/architecture/contrat/E2E, CI à gates, SBOM/scans ; mémoire limitée par conteneur (`mem_limit: 1g`, `-XX:MaxRAMPercentage=75`). Décisions et propositions différées : CC-ADR-020.

## 5. Sécurité (résumé — détail `THREAT-MODEL.md`)

- Opérateur : MFA TOTP obligatoire, clés de secours hachées argon2id à usage unique, sessions révocables à TTL court, step-up pour actions sensibles, CLI d'amorçage gardée, pas de compte par défaut (CC-ADR-005).
- Agent : TLS + mTLS avec certificat par installation émis à l'enrôlement (CA du CC), requêtes signées, jeton d'enrôlement à usage unique, aucun shell, phase active seulement Gate 5 (CC-ADR-006) ; le bootstrap de démarrage (L16, CC-ADR-026) est un `GET` signé sans secret distribué, signé par la clé active, avec refus explicites audités (instance/client inactif, installation révoquée) et vérification cliente obligatoire via `/keys/history`, anti-rejeu et échec fermé hors ligne ; la clé d'installation est remplaçable par l'opérateur (`rotate-key`, L17, CC-ADR-027) avec audit et effet immédiat ; les diagnostics de flotte (L18, CC-ADR-028) sont en lecture seule, sans écriture d'audit ni secret, avec filtres d'audit validés et requêtes paramétrées ; l'exploitation des clés (L19, CC-ADR-029) borne la transition post-rotation par une fenêtre de chevauchement sans jamais retirer les clés publiques de l'historique, signale l'expiration comme alerte d'exploitation (jamais un blocage de signature, pas de rotation automatique non supervisée d'une opération L3) et protège l'export CSV contre l'injection de formule (préfixes neutralisés, export audité).
- API : validation stricte, RFC 9457, codes stables, contrôle d'accès serveur systématique, tests d'IDOR/BOLA, rate limiting, CSRF, en-têtes de sécurité, secrets jamais exposés.
- Audit : append-only, corrélation, champs obligatoires (qui/quoi/quand/cible/pourquoi/résultat/approbateur/correlation_id/source/contexte de politique), preuve d'intégrité par chaînage + ancrage signé périodique (CC-ADR-031, L21) : ancres `cc_audit_anchor` chaînées depuis GENESIS et signées Ed25519 par la clé active, scellement manuel ADMIN idempotent et planifié `SYSTEM` silencieux, témoin externe optionnel, export JSONL audité et vérificateur hors ligne.
- Secrets : références opaques `file:`/`env:` résolues au démarrage (L22, CC-ADR-032) avec empreinte SHA-256 tronquée, garde-fou `CC_SECRET_REQUIRE_OPAQUE` en production, statut ADMIN en lecture seule, rotation en ligne ADMIN step-up/idempotente auditée `SECRET_ROTATED` sans valeur, écriture atomique restaurée en cas d'échec, rechiffrement des secrets TOTP/clés privées et bascule du trousseau en mémoire ; coffre externe WORM/HSM et protection OS restant à la charge du propriétaire.

## 6. Intégration avec AUTHORITY PRO (non appliquée dans ce dépôt)

Aucun changement du socle n'est proposé comme acquis. Les évolutions nécessaires côté authority-pro (surface de contrôle/entitlement) sont décrites dans `ADR-IMPACT-AUTHORITY-PRO-PROPOSITION.md` (document séparé, à présenter au propriétaire du socle ; rappel : ADR-0032 non implémenté, ADR-0019–0021 pas d'API admin HTTP, ADR-0015 base principale figée en V1).
