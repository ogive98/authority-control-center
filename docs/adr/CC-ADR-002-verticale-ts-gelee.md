# CC-ADR-002 — Verticale TS gelée : preuve technique, aucun code repris

- Statut : Accepted
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : processus, historique

## Contexte
La verticale 1 (NestJS/Next.js/Prisma + agent TS) a été réalisée avant réception du pack et vérifiée localement (`scripts/e2e-vertical.mjs`, 30 assertions). Le pack impose l'ordre audit → documentation → validation → implémentation, et le propriétaire a décidé de migrer vers Angular + Spring Boot.

## Décision
La verticale TS est **gelée** : elle n'est ni étendue ni réutilisée. Elle reste un **spike / preuve technique** conservée localement (`C:\Users\admin\Documents\Authority Control Center\server|web|agent|scripts`) et non committée comme base du produit cible. Seuls ses **critères d'acceptation** (parcours opérateur/MFA, enrôlement, licence signée, révocation, audit, contrôle d'accès négatif) servent de référence pour les tests de la cible.

Éléments explicitement exclus : copier, porter ou réinterpréter le code TS dans le projet Angular/Spring ; réutiliser ses identifiants de test.

## Options considérées
1. Conserver comme base et migrer progressivement — rejetée.
2. **Geler et repartir de la phase 0** — retenue.
3. Continuer les lots TS en parallèle — rejetée.

## Conséquences
- Positives : discipline de gates respectée, pas de dette mixte.
- Négatives : effort de réécriture complet.
- Risques : R-11 (rechute) ; nettoyage des secrets locaux (R-19).

## Sécurité et données
Les fichiers de test locaux (`scratch/e2e-operator.json`, journaux) restent gitignored et ne doivent jamais être lus, copiés ou committés.

## Compatibilité et migration
Sans objet — aucun livrable de la cible.

## Validation
Conformité au pack vérifiée par les documents de phase 0 ; le spike peut être cité comme preuve d'acceptation de faisabilité uniquement.
