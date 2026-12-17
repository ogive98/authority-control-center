# ADR du Control Center AUTHORITY

## Série en vigueur (2026-12-17)

| ADR | Titre | Statut |
|---|---|---|
| [ADR-0001](ADR-0001-cible-multi-clients-pilote-premier-client.md) | Cible multi-clients, Fattorie Covelli premier client | Accepted (propriétaire, 2026-12-17) |
| [ADR-0002](ADR-0002-stack-angular-spring-boot.md) | Stack Angular + Spring Boot | Accepted (propriétaire, 2026-12-17) |
| [ADR-0003](ADR-0003-licence-document-signe-ed25519.md) | Licence : document signé Ed25519, séparation licence/entitlement | Accepted (propriétaire, 2026-12-17) |
| [ADR-0004](ADR-0004-liaison-instance-vers-cc-api-signee.md) | Liaison instance → CC par API signée sortante | Accepted (propriétaire, 2026-12-17) |
| [ADR-0005](ADR-0005-decisions-complementaires.md) | Décisions complémentaires (transition AUTH1, `.authupdate`, clés, base, archivage) | Accepted (2026-12-17) |

## Série antérieure (session phase 0/1 du 2026-12-17, conservée pour l'historique)

| ADR | Titre | Statut |
|---|---|---|
| [CC-ADR-001](CC-ADR-001-stack-angular-spring-boot.md) | Stack Angular + Spring Boot | Accepted — repris par ADR-0002 |
| [CC-ADR-002](CC-ADR-002-verticale-ts-gelee.md) | Verticale TS gelée, aucun code repris | Accepted — archivée par ADR-0005 |
| [CC-ADR-003](CC-ADR-003-perimetre-pilote-covelli.md) | Périmètre pilote Fattorie Covelli d'abord | Superseded (par CC-ADR-009 puis ADR-0001) |
| [CC-ADR-004](CC-ADR-004-separation-licence-entitlement.md) | Séparation licence / entitlement | Accepted — repris par ADR-0003 |
| [CC-ADR-005](CC-ADR-005-identite-operateur-autonome.md) | Identité opérateur autonome | Proposed — applicable (principe repris en L2) |
| [CC-ADR-006](CC-ADR-006-agent-mtls-phase-passive.md) | Agent : mTLS, enveloppe signée, passif d'abord | Proposed |
| [CC-ADR-007](CC-ADR-007-modele-operation-administrative.md) | Modèle d'opération administrative | Proposed |
| [CC-ADR-008](CC-ADR-008-contrats-api-audit-correle.md) | Contrats `/control/v1`, OpenAPI, audit corrélé | Proposed — appliqué en L2 pour `/control/v1` |
| [CC-ADR-009](CC-ADR-009-perimetre-authority-pro-uniquement.md) | Périmètre : AUTHORITY PRO uniquement | **Superseded par ADR-0001 et ADR-0005** |

Les ADR `ADR-0001` → `ADR-0034` du dépôt `authority-pro` restent la référence du socle AUTHORITY PRO ; les ADR ci-dessus sont propres au Control Center.
