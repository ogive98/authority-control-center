# INTEGRATION GAP ANALYSIS — Phase 0

- **Date** : 2026-12-17
- **Objet** : ce qui peut être réutilisé par contrat, ce qui reste dans le Core/Runtime, ce qui doit être créé, les doublons à éviter, les contrats manquants, et les impacts sur le socle AUTHORITY PRO (aucun appliqué).

## 1. Principes de frontière (issus du pack + audit)

> **Périmètre (CC-ADR-009, 2026-12-17)** : le Control Center sert **AUTHORITY PRO uniquement**. Le legacy AUTHORITY (ERP, `AUTH1`, `.authupdate`, desktop 1.0.15, tables `org_*`/`iam_*`/`lic_*`) est hors périmètre et n'apparaît ci-dessous qu'à titre de contexte. Toute mention de compatibilité legacy est retirée des décisions.

1. **Control Plane ≠ Data Plane** : le Control Center détient des données d'administration (clients, instances référencées, licences, entitlements, opérations, approbations, alertes, identités opérateurs, politiques, audit d'administration). Le Runtime détient les données métier et applique les droits.
2. **Aucun accès SQL** du CC aux bases métier ; aucun privilège SQL global ; aucun `platform_scope` / bypass RLS (ADR-0003 authority-pro).
3. **Aucune API HTTP d'administration** sur le socle sans ADR dédié : ADR-0019/0020/0021 réservent le provisioning à des CLI gardées ; `audit.read.control_plane` existe sans endpoint.
4. **Sens de connexion** : les instances/agents se connectent en sortant vers le CC. Le CC n'ouvre aucun port vers les clients.
5. **Pas de doublon moteur** : Commander (ADR-0031), registry consolidé (ADR-0029), catalogue/UCC (ADR-0030), entitlement/flags (ADR-0032), AI Gateway (ADR-0033) sont **possédés par le Runtime** et non implémentés. Le CC les gouverne par contrat, il ne les réimplémente pas.

## 2. Ce qui peut être réutilisé — par contrat ou par patron, pas par copie sauvage

| Élément | Réutilisation | Modalité |
|---|---|---|
| Stack Angular 22 + Spring Boot 4.1.x + Flyway + RLS | Oui | Mêmes versions que le socle (cohérence outillage, ADR-0001) ; projet séparé, base administrative dédiée |
| Patrons de sécurité HTTP (CSP, HSTS, cookies, profils) | Oui | Patrons à reproduire dans le CC, sans couplage |
| Erreurs RFC 9457 + `RequestCorrelationFilter` | Oui | Même format `urn:authority-pro:problem:*` ou préfixe `urn:authority-cc:problem:*` (à trancher Gate 1) |
| OpenAPI versionné + contract drift test | Oui | Patron `OpenApiContractDriftTest` à adapter |
| Auditing : append atomique, familles TENANT/CONTROL_PLANE, ancres SHA-256 | Partiellement | Le CC a son propre audit d'administration ; pas d'accès à `audit.*` d'authority-pro |
| CLI gardée pour l'amorçage (provisioning opérateur) | Oui | Patron `LocalOperatorProvisioner` + `tools/*.mjs` |
| CI 5 jobs, gitleaks/Trivy/SBOM | Oui | Patron à transposer |
| i18n FR/EN/IT/AR + RTL + thème sombre/clair | Oui | Patron `core/i18n` Angular |
| Catalogue de modules / inventaire | Non réutilisable tel quel | `DOCUMENTED_ONLY` (ADR-0029/0030) ; hors pilote |
| Entitlement/licence authority-pro | Non | absent en code (ADR-0032 NOT IMPLEMENTED) ; le CC est le propriétaire administratif de la licence/entitlement |
| Licence legacy `AUTH1` (HMAC-SHA256) | Non pertinent | Hors périmètre (CC-ADR-009) — aucune compatibilité |

## 3. Ce qui doit rester dans le Core / Runtime (non déplacé dans le CC)

- Données métier, utilisateurs, rôles, sessions et hachages des ERP (legacy et authority-pro).
- Application effective des limites/modules (enforcement) : le Runtime applique l'entitlement via un contrat validé ; le CC ne contourne pas cette application.
- Moteur d'orchestration durable des commandes (Commander, ADR-0031), registre consolidé (ADR-0029), catalogue/UCC (ADR-0030), flags (ADR-0032), AI Gateway (ADR-0033).
- Audit tenant/contrôle de l'ERP : le CC produit son propre audit d'administration ; il ne lit pas la base d'audit d'un client.
- Mises à jour : la fabrication/publication des releases et l'agent restent une interface séparée ; le CC n'exécute aucun shell.

## 4. Nouveaux contrats requis (proposés, versionnés, à valider Gate 1)

Base proposée : `/control/v1` (aligné sur l'exemple du pack `/control/v1/operations`, `/control/v1/registry/components`). Compatibilité N/N-1, ajouts additifs uniquement.

| Contrat | Sens | Objet | Priorité pilote |
|---|---|---|---|
| `GET /control/v1/license/public-key` | instance → CC | Clés publiques de vérification (réponse `{algorithm, keyId, publicKey}`) | oui |
| `POST /control/v1/installations/enroll` | instance → CC | Enrôlement à partir d'un jeton à usage unique ; délivre identité d'installation (certificat/clé) | oui |
| `POST /control/v1/installations/heartbeat` | instance → CC | Présence signée, version, santé, horloge | oui |
| `GET /control/v1/instances/{id}/license` | instance → CC | Licence signée courante (droit : client, plan, période, statut) | oui |
| `GET /control/v1/instances/{id}/entitlements` | instance → CC | Affectations d'entitlements (modules, quotas, limites) séparées de la licence | oui |
| `POST /control/v1/installations/{id}/revoke` (opérateur) | CC interne | Révocation immédiate de l'installation | oui |
| `POST /control/v1/operations` + `GET /control/v1/operations/{id}` | CC interne / futur | Modèle d'opération administrative (états, approbation, idempotence) | squelette |
| `GET /control/v1/registry/components` | CC ↔ Runtime | Composants/versions (registry) | différé phase 6–7 |
| Événements (`InstanceRegistered`, `InstanceHeartbeatReceived`, `LicenseStatusChanged`, `EntitlementAssignmentChanged`, `OperationApproved`, `OperationFailed`, `AgentRevoked`) | Runtime/CC | Contrats d'événements ; livraison fiable via outbox uniquement si ADR le décide | différé (DEC-007) |
| `POST /control/v1/instances/{id}/commands` (enveloppe signée, allowlist, nonce, expiration, idempotency) | CC → instance | Commandes distantes actives | Gate 5 seulement |

**Impact socle à proposer séparément (non appliqué)** :
- Une interface de contrôle côté instance (runtime ou agent) pour exposer licence/entitlements/enrôlement/heartbeat — exigera un ADR authority-pro (nouveau contrat de contrôle) sans modifier les gardes existantes.
- Une stratégie de migration de la base principale au-delà de V1 si les contrats s'appuient sur des tables runtime (ADR-0015).
- Aucun changement de Core/RLS/guards sans ADR explicite.

## 5. Point d'intégration critique : contrat d'application côté Runtime AUTHORITY PRO

- Le périmètre étant AUTHORITY PRO uniquement (CC-ADR-009), aucun format legacy n'est supporté.
- Décision propriétaire du 2026-12-17 : **licence = droit contractuel signé**, **entitlement = capacité séparée appliquée par le Runtime** (aligné ADR-0032 : installation → activation → entitlement → feature flag → permission, Access toujours décisif).
- Or ADR-0032 est **approuvé mais non implémenté** dans authority-pro, qui n'expose ni API d'administration (ADR-0019–0021) ni surface de licence/entitlement. Le point critique est donc de définir, avec le socle, le **contrat qui permettra au Runtime d'appliquer l'entitlement** (endpoint de pull ou de synchronisation sortante, schéma, signature, version, activation) — objet d'un ADR d'impact côté authority-pro, présenté séparément et non appliqué ici.
- La licence signée (droit) et l'affectation d'entitlement (capacité) sont émises et révoquées par le CC ; le Runtime ne les réinterprète pas comme des permissions (il reste la décision finale d'accès via Access).

## 6. Doublons détectés — arbitrage

| Sujet | Existant | Risque de doublon | Arbitrage proposé |
|---|---|---|---|
| Surface d'administration client | « Thunder Control » (docs Core, non implémenté) vs CC | Deux consoles concurrentes | Thunder Control = surface d'administration **autorisée d'un tenant** ; CC = gouvernance plateforme, sans accès données client |
| Orchestration de commandes | Commander (ADR-0031, Runtime) vs modèle d'opération CC | Deux moteurs d'exécution | CC crée l'**opération administrative** (intention, approbation, suivi) ; l'exécution runtime reste Commander ; aucun second orchestrateur |
| Registre / catalogue | ADR-0029/0030 vs Module Registry autorité | Deux registres divergents | Un seul read model physique (Runtime) ; CC en est un consommateur/gouvernance |
| Entitlements/flags | ADR-0032 vs modules légacy + futurs entitlements CC | Trois sources de vérité | Licence/contrat et affectation gérés par CC ; flags effectifs et permissions restent dans le Runtime |
| Identité opérateur | identity authority-pro (tenant), legacy super-admin (retiré), opérateurs CC | Second IAM contradictoire | IAM opérateur propre au CC, indépendant ; pas de fédération au pilote (CC-ADR-005) ; pas de réutilisation des données clients |
| Provisioning tenant | CLI authority-pro vs CC | Deux chemins | Au pilote : le CC référence des clients/instances existants ; le provisioning de tenants reste hors périmètre |

## 7. Écarts majeurs par rapport au pack (à porter dans le blueprint)

1. Identité : le pack exige OIDC/OAuth2 + RBAC/ABAC + 10 profils ; le socle n'a ni MFA ni ABAC ni rôles plateforme. Le pilote est mono-opérateur ; le modèle de données doit prévoir rôles, permissions, ABAC et politiques dès le squelette, sans les activer tous.
2. Opérations/approbations : aucun objet opération n'existe. Le modèle d'opération doit être introduit dès le squelette (même sans approbation multi-acteurs au pilote).
3. Agent : mTLS/rotation/révocation et commandes allowlistées sont à concevoir (le socle n'a rien ; la verticale TS gelée avait Ed25519 applicatif).
4. Événements : aucun outbox/inbox ni broker ; préférer contrats pulls au pilote.
5. Observabilité : Prometheus/Micrometer présents côté authority-pro, pas de stack déployée.
6. Coffre de secrets : absent ; exigence pack « références opaques jamais dans logs/exports » à traiter avant prod.
7. UX : le pack demande UI premium graphite/lime/cyan sombre+clair, FR/EN/IT/AR + RTL. Le socle a déjà i18n/RTL/thème sombre/clair côté Angular ; la palette et les parcours restent à définir en phase 2.
8. Livrables du pack (threat model, C4, contrats, ADR, specs) : à produire en phase 1.

## 8. Décisions du registre du pack (DEC-001 → DEC-014) — proposition après audit

| ID | Proposition après audit | Statut proposé |
|---|---|---|
| DEC-001 | Application indépendante | Accepté (aligné) |
| DEC-002 | Backend Spring Boot modular monolith | **Accepté** (décision propriétaire 2026-12-17) |
| DEC-003 | Frontend Angular | **Accepté** (décision propriétaire 2026-12-17) |
| DEC-004 | PostgreSQL administratif dédié | Accepté (proposé) |
| DEC-005 | API de contrôle versionnées `/control/v1` | Accepté (proposé) |
| DEC-006 | Agent : sortant TLS + mTLS + identité par installation | Proposé (CC-ADR-006) |
| DEC-007 | Outbox/inbox seulement si besoin prouvé | Proposé : pull d'abord, événements différés |
| DEC-008 | Observabilité : Micrometer/Prometheus + OpenTelemetry à évaluer | Proposé |
| DEC-009 | Identité : **ne pas fédérer** l'IAM tenant ; opérateurs CC autonomes | Proposé (CC-ADR-005) |
| DEC-010 | Commander possédé par Runtime ; CC = plan de contrôle | Accepté (aligné ADR-0031) |
| DEC-011 | Pas de microservices initialement | Accepté |
| DEC-012 | Compatibilité N/N-1 par contrat | Accepté |
| DEC-013 | AI Gateway à évaluer | Non retenue dans le CC (évaluation L8.2 : moteur Runtime ADR-0033, gouvernance par contrat différée) |
| DEC-014 | Billing domaine séparé | **Accepté et implémenté en L9.1** (hors pilote, CC-ADR-015) : module autonome `billing` (V7), offres/abonnements/factures/encaissements manuels, console `/facturation`, sans connecteur de paiement ni donnée comptable ERP |

## 9. Questions ouvertes à trancher avant Gate 1

1. Format exact du document de licence signé AUTHORITY PRO (algorithme, keyId, champs, statuts) et contrat d'application de l'entitlement côté Runtime (ADR d'impact séparé authority-pro à proposer).
2. Schéma de la nouvelle interface de contrôle côté instance AUTHORITY PRO (agent) et son ADR d'impact côté authority-pro.
3. Nom et emplacement du futur dépôt/projet Angular+Spring (aucun code tant que phase 1–2 non validées).
4. Périmètre exact du modèle d'opération au pilote mono-opérateur (approbation par step-up vs approbation différée).
5. Stratégie d'amorçage identité : opérateur unique provisionné par CLI comme le socle ?
6. Préfixe des codes d'erreur et format de corrélation entre CC et instances.

---

*Analyse d'écarts établie en lecture seule ; aucun changement du socle appliqué.*
