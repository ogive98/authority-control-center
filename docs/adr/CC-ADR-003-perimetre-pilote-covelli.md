# CC-ADR-003 — Périmètre : pilote Fattorie Covelli d'abord

- Statut : Superseded par CC-ADR-009 (2026-12-17)
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : produit, roadmap

> **Note (2026-12-17)** : le périmètre « pilote Fattorie Covelli » est remplacé par CC-ADR-009 — ce projet est uniquement pour AUTHORITY PRO ; le legacy AUTHORITY est hors périmètre. Ce document est conservé pour l'historique.

## Contexte
Le pack décrit 18 domaines, 10 profils et une plateforme complète ; l'audit montre que la plupart des moteurs ne sont pas implémentés dans le socle et que le seul client réel est Fattorie Covelli (instance desktop 1.0.15). Le pack lui-même exclut « l'implémentation immédiate de toutes les fonctions de la cible ».

## Décision
Le premier périmètre livré est le **pilote Fattorie Covelli** : un opérateur, des clients, une instance desktop 1.0.15, des licences, la séparation licence/entitlement, l'enrôlement et le heartbeat d'agent passif, la révocation, l'audit et la corrélation. Les 18 domaines restent la cible et seront cadrés par phases ; marketplace, billing, IA, support, infrastructure sont différés.

Éléments explicitement exclus du pilote : opérations distantes actives (avant Gate 5), billing, marketplace, AI Gateway, multi-tenant SaaS, OIDC.

## Options considérées
1. **Pilote Fattorie Covelli d'abord** — retenue.
2. Cible AUTHORITY PRO complète dès le départ — rejetée (périmètre/risques).
3. Socle + roadmap cible — compatible, retenue comme principe complémentaire.

## Conséquences
- Positives : valeur rapide, risque contenu, apprentissage sur cas réel.
- Négatives : les capacités non-pilote restent non livrées.
- Risques : R-01 (périmètre), R-04 (compatibilité licence).
- Coûts opérationnels : un seul poste pilote à supporter.

## Sécurité et données
Aucune donnée métier client dans le CC ; réseau sortant uniquement côté instance.

## Compatibilité et migration
La licence desktop doit rester compatible avec le format `AUTH1` pendant la transition (voir gap analysis §5).

## Validation
Gate 4 : parcours complet opérateur → client → licence → agent passif → audit corrélé ; contrôle d'accès négatif prouvé.
