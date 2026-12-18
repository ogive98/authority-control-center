# CC-ADR-007 — Modèle d'opération administrative, approbation et idempotence

- Statut : Accepted (Gate 1 validé le 2026-12-17)
- Date : 2026-12-17
- Décideurs : propriétaire + architecture
- Domaines concernés : opérations, gouvernance, audit

## Contexte
Le pack exige que toute action sensible soit tracée et corrélée, et définit un modèle d'opération (operation_id, operation_type, target_reference, requested_by, requested_at, reason, risk_level, approval_state, execution_state, idempotency_key, expires_at, result_reference, correlation_id) avec des états `DRAFT → PENDING_APPROVAL → APPROVED → DISPATCHED → ACKNOWLEDGED → RUNNING → SUCCEEDED | FAILED | EXPIRED | CANCELLED`. Le pilote est mono-opérateur ; les niveaux L0 (lecture), L1 (réversible faible impact), L2 (opérationnel avec approbation selon contexte), L3 (critique double contrôle) sont requis par le pack.

## Décision
- Les mutations sensibles (émission/révocation de licence, de jeton, d'installation, affectation d'entitlement) créent une **opération** persistée avec les champs du pack et un `correlation_id` propagé bout en bout ; les événements d'audit y font référence.
- `idempotency_key` obligatoire pour toute création d'action sensible ; rejeu idempotent sans double effet.
- **Pilote mono-opérateur** : l'approbation L2/L3 est assurée par step-up TOTP + raison explicite ; la séparation demandeur/approbateur/exécutant et le double contrôle deviennent obligatoires dès qu'un second opérateur existe (le modèle de données le prévoit). Ce résidu est accepté et audité.
- Les actions de lecture (L0) ne créent pas d'opération.
- L'exécution distante réelle reste hors pilote (Gate 5) ; l'orchestration Runtime reste possédée par le Commander (ADR-0031), le CC n'exécute que des opérations administratives sur ses propres données et, plus tard, des commandes allowlistées via l'agent.

## Options considérées
1. **Opération persistée dès le squelette, approbation simplifiée au pilote** — proposée.
2. Actions synchrones directes sans objet opération — insuffisant au regard du pack (critères d'acceptation).
3. Workflow d'approbation multi-acteurs dès le pilote — impossible avec un seul opérateur.

## Conséquences
- Positives : traçabilité, idempotence, base prête pour RBAC/ABAC et séparation des rôles.
- Négatives : surcoût de conception ; un objet de plus à maintenir.
- Risques : R-05 (résidu mono-opérateur).
- Coûts opérationnels : volumétrie d'opérations et d'audit à purger selon rétention.

## Sécurité et données
Chaque opération porte auteur, raison, cible, risque, résultat et contexte de politique ; refus/erreurs tracés ; aucune opération sans autorisation serveur.

## Compatibilité et migration
Sans objet (nouveau).

## Validation
Tests : cycle d'états, rejeu idempotent, expiration, refus d'accès négatif par rôle, corrélation visible dans l'audit.
