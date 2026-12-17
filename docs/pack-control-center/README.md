# AUTHORITY PRO — CONTROL CENTER
## Pack de cadrage, cahier des charges et méthode de construction

**Statut :** proposition de référence — à valider après audit du dépôt AUTHORITY PRO  
**Version documentaire :** 1.0.0  
**Date :** 17 décembre 2026  
**Stack cible :** Angular + Spring Boot  
**Approche :** Control Plane indépendant, modular monolith, DDD, architecture hexagonale, contrats explicites.

> Ce pack définit la cible fonctionnelle et technique du Control Center. Il ne prétend pas que les fonctionnalités décrites existent déjà dans AUTHORITY PRO. Leur statut réel doit être établi par audit du dépôt et des environnements.

## Contenu du pack

- [`CAHIER-DES-CHARGES.md`](CAHIER-DES-CHARGES.md) — besoin, périmètre, fonctionnalités, rôles et exigences.
- [`docs/ARCHITECTURE-CIBLE.md`](docs/ARCHITECTURE-CIBLE.md) — architecture logique, technique et frontières.
- [`docs/METHODOLOGIE-CONSTRUCTION.md`](docs/METHODOLOGIE-CONSTRUCTION.md) — construction progressive et découplée par étapes.
- [`docs/SECURITE-ET-GOUVERNANCE.md`](docs/SECURITE-ET-GOUVERNANCE.md) — sécurité, autorisations et opérations sensibles.
- [`docs/REMOTE-AGENT.md`](docs/REMOTE-AGENT.md) — architecture de l'agent distant.
- [`docs/CONTRATS-ET-INTEGRATIONS.md`](docs/CONTRATS-ET-INTEGRATIONS.md) — contrats et intégrations avec AUTHORITY PRO.
- [`docs/ROADMAP-ET-CRITERES.md`](docs/ROADMAP-ET-CRITERES.md) — phases, livrables et critères de sortie.
- [`docs/REGISTRE-DECISIONS.md`](docs/REGISTRE-DECISIONS.md) — décisions architecturales à valider.
- [`templates/ADR-TEMPLATE.md`](templates/ADR-TEMPLATE.md) — modèle de décision d'architecture.
- [`templates/FEATURE-SPEC-TEMPLATE.md`](templates/FEATURE-SPEC-TEMPLATE.md) — modèle de spécification de fonctionnalité.
- [`QODER-INSTRUCTIONS.md`](QODER-INSTRUCTIONS.md) — consignes strictes pour Qoder.

## Règle de lecture essentielle

Le Control Center est une application d'administration et de gouvernance de la plateforme. Il n'est pas un ERP, ne remplace pas AUTHORITY PRO Core, n'héberge pas les moteurs métier à la place du Runtime et ne doit pas contourner les contrats de sécurité existants.

## Statuts documentaires

Chaque capacité doit recevoir un statut vérifié :
- `EXISTING_VERIFIED` : présente et prouvée dans le code ou l'environnement.
- `DOCUMENTED_ONLY` : décrite dans une documentation, non prouvée dans le code.
- `PARTIALLY_IMPLEMENTED` : partiellement présente, avec preuves et limites.
- `TO_DESIGN` : conception nécessaire.
- `PLANNED` : approuvée, non commencée.
- `DEFERRED` : volontairement reportée.
- `REJECTED` : écartée avec justification.

Ne jamais transformer une hypothèse, une intention ou une documentation en preuve d'implémentation.
