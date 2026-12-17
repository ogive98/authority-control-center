# Architecture cible — AUTHORITY PRO Control Center

## 1. Principe structurant

Le Control Center est le Control Plane de l'écosystème. AUTHORITY PRO Runtime constitue le Data Plane qui exécute les opérations métier. Les installations clientes peuvent être cloud, dédiées, locales ou hybrides.

```mermaid
flowchart TB
  UI[Angular Control Center] --> API[Control Center API]
  API --> IAM[Identity / Authorization]
  API --> MOD[Control Modules]
  MOD --> DB[(Administrative PostgreSQL)]
  MOD --> BUS[Events / Jobs / Outbox]
  MOD --> ADP[Runtime and Infrastructure Adapters]
  BUS --> WRK[Workers / Scheduler]
  ADP --> CLOUD[AUTHORITY PRO Cloud Runtime]
  ADP --> AGENT[Secure Connectivity]
  AGENT --> LOCAL[Remote Agent]
  LOCAL --> ONPREM[Client Runtime / Local Environment]
  OBS[Metrics / Logs / Traces] --> API
  CLOUD --> OBS
  LOCAL --> OBS
```

## 2. Séparation des responsabilités

| Control Center | Runtime AUTHORITY PRO |
|---|---|
| Référentiel administratif des clients | Données métier du tenant |
| Inventaire des instances | Exécution applicative |
| Gestion contractuelle des licences | Application des droits via contrat |
| Politique de déploiement | Exécution des releases |
| Demande d'opération | Exécution de commande autorisée |
| Supervision agrégée | Émission des données opérationnelles |
| Gouvernance des composants | Exécution des modules et Engines |

Le Control Center n'est pas une API d'administration SQL et ne doit pas connaître les tables métier internes.

## 3. Style architectural

### Backend
- Modular monolith par défaut.
- DDD pour modéliser les domaines.
- Architecture hexagonale pour isoler les dépendances.
- Modules communiquant par interfaces/contracts.
- Événements pour les processus asynchrones et découplés.
- Workers isolés lorsque l'exécution est longue, coûteuse ou risquée.
- Microservices uniquement après preuve d'un besoin indépendant de déploiement, de scalabilité, d'isolation ou d'équipe.

### Frontend
- Angular, domaines fonctionnels lazy-loaded.
- Design system et composants partagés.
- Clients API typés.
- État local au domaine autant que possible.
- Temps réel limité aux écrans qui le nécessitent.
- Permissions backend faisant autorité.

## 4. Modules internes

Les domaines du cahier des charges sont des modules métier internes, pas une prescription de microservices. Chaque module expose des contrats publics minimaux et garde son modèle interne privé.

Un module type :
```text
domain/
application/
infrastructure/
presentation/
contracts/
```

Règles :
- pas d'accès aux repositories privés d'un autre module ;
- pas de dépendance circulaire ;
- contrats explicites ;
- événements versionnés ;
- tests de frontières ;
- migrations possédées par le module concerné ;
- pas de Shared Kernel qui absorbe le métier des modules.

## 5. Communication

- REST/HTTPS pour les commandes et consultations synchrones.
- SSE ou WebSocket pour les mises à jour réellement temps réel.
- Événements asynchrones pour les opérations longues et la propagation d'état.
- Outbox pour publication fiable si nécessaire.
- Inbox/déduplication pour consommation idempotente.
- Correlation ID, trace ID et operation ID sur chaque flux.
- Timeout, retry borné, backoff et circuit breaker.

## 6. Modèle de commande administrative

Toute opération à effet doit être représentée par un objet d'opération :
- `operation_id`
- `operation_type`
- `target_reference`
- `requested_by`
- `requested_at`
- `reason`
- `risk_level`
- `approval_state`
- `execution_state`
- `idempotency_key`
- `expires_at`
- `result_reference`
- `correlation_id`

États indicatifs :
`DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `DISPATCHED`, `ACKNOWLEDGED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `EXPIRED`, `CANCELLED`.

Les transitions doivent être validées côté serveur. Un statut affiché par le frontend ne constitue jamais une preuve d'exécution.

## 7. Stockage

PostgreSQL est la source transactionnelle des données administratives. Les métriques, logs, traces et artefacts peuvent être externalisés dans des systèmes adaptés. Redis et un broker ne sont introduits que si les besoins sont justifiés par ADR.

Séparer :
- données de configuration ;
- données transactionnelles ;
- événements et audit ;
- données d'observabilité ;
- artefacts et sauvegardes ;
- secrets (coffre externe, jamais en clair dans la base applicative).

## 8. Déploiement et disponibilité

Le Control Center doit être déployable indépendamment du Runtime, avec :
- pipeline et version propres ;
- migrations dédiées ;
- configuration externalisée ;
- health checks ;
- sauvegarde/restauration ;
- procédure de rollback ;
- gestion de secrets ;
- surveillance de sa propre disponibilité.

Le mode haute disponibilité, le multi-région et l'orchestration de conteneurs sont dimensionnés selon les objectifs de service validés, pas imposés prématurément.

## 9. Architecture des contrats

Chaque contrat indique :
- propriétaire ;
- version ;
- authentification ;
- autorisation ;
- schéma d'entrée/sortie ;
- erreurs ;
- idempotence ;
- timeout ;
- compatibilité ;
- dépréciation ;
- audit ;
- tests de contrat.

Les API Runtime doivent être des API de contrôle explicitement conçues, non des endpoints internes réutilisés sans analyse.

## 10. Évolutivité

Prévoir :
- SemVer pour les packages et contrats selon politique ;
- compatibilité N/N-1 à confirmer par composant ;
- migrations expand/contract ;
- feature flags ;
- rollout progressif ;
- inventaire SBOM ;
- métadonnées de découverte ;
- registre de capacités et dépendances.
