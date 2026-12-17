# Contrats et intégrations

## 1. Principe

Le Control Center consomme des contrats de contrôle explicites. Il ne dépend pas des classes internes, tables, repositories ou endpoints privés du Runtime.

## 2. Familles de contrats

1. Identity & Access Control.
2. Tenant Lifecycle.
3. Instance Inventory.
4. License & Entitlement.
5. Module/Feature Registry.
6. Runtime Health & Telemetry.
7. Release & Deployment.
8. Configuration & Feature Flags.
9. Diagnostics & Repair.
10. Remote Agent Management.
11. Audit & Events.
12. AI Provider Governance.
13. Billing & Subscription.
14. Support Operations.

Toutes les familles ne doivent pas être implémentées en même temps.

## 3. Spécification minimale d'un contrat

- Nom et propriétaire.
- Objectif et périmètre.
- Version.
- Endpoint ou type d'événement.
- Schéma request/response.
- Authentification.
- Autorisation.
- Erreurs normalisées.
- Timeout et limites.
- Idempotence.
- Pagination et filtrage.
- Audit.
- Compatibilité et dépréciation.
- Tests de contrat.

## 4. Exemple conceptuel d'API

```http
GET /control/v1/instances/{instanceId}/health
POST /control/v1/operations
GET /control/v1/operations/{operationId}
POST /control/v1/operations/{operationId}/approve
GET /control/v1/registry/components
```

Ces routes sont des exemples de conception, pas des endpoints existants ou déjà approuvés.

## 5. Événements conceptuels

- `InstanceRegistered`
- `InstanceHeartbeatReceived`
- `InstanceHealthChanged`
- `LicenseStatusChanged`
- `EntitlementAssignmentChanged`
- `DeploymentRequested`
- `DeploymentCompleted`
- `OperationApproved`
- `OperationFailed`
- `AgentRevoked`
- `ComponentVersionChanged`

Chaque événement doit avoir un schéma versionné, un event ID, un timestamp, une source, un correlation ID et des règles de rétention.

## 6. Compatibilité

- Évolution additive privilégiée.
- Champ optionnel avant champ obligatoire.
- Dépréciation annoncée et mesurée.
- Tests de compatibilité consommateurs/producteurs.
- Versions explicites.
- Plan de migration.
- Support N/N-1 seulement si les contrats et tests le prouvent.

## 7. Intégrations externes

Les fournisseurs cloud, paiement, email, IA, observabilité et marketplace sont connectés par adaptateurs. Le domaine métier ne dépend pas du SDK fournisseur directement.

Les clés et secrets sont stockés dans un coffre externe et référencés par identifiant.
