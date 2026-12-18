# CC-ADR-009 — Périmètre : AUTHORITY PRO uniquement (legacy AUTHORITY hors périmètre)

- Statut : Superseded par [CC-ADR-010](CC-ADR-010-plateforme-unique-toutes-editions.md) (2026-12-17 — plateforme unique toutes éditions ; les frontières de sécurité « aucun accès SQL métier/legacy, contrats `/control/v1` uniquement » restent en vigueur)
- Accepté initialement : Gate 1 validé le 2026-12-17 — réaffirmé après archivage de la série ADR-0001…0005 « scope legacy », voir `docs/archive/scope-legacy-authority/`
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : périmètre, intégrations, produit
- Remplace : CC-ADR-003 (dans son volet « pilote Fattorie Covelli »)

## Contexte
Le pack de cadrage s'adresse à « AUTHORITY PRO — Control Center ». L'audit de phase 0 a inclus, à titre de contexte, le dépôt legacy `authority` (ERP pilote Fattorie Covelli, desktop 1.0.15, licence `AUTH1`, `.authupdate`, registre de modules, super-admin retiré au commit `5a85efe`) et la verticale TS gelée. Le propriétaire a précisé le 2026-12-17 que ce projet est **uniquement pour AUTHORITY PRO**, pas pour AUTHORITY (legacy).

## Décision
1. Le Control Center gère **exclusivement** la plateforme **AUTHORITY PRO** : tenants, instances, licences, entitlements, opérations, audit et agents d'instances AUTHORITY PRO, selon les contrats définis avec le socle `C:\Users\admin\Documents\authority-pro`.
2. Le dépôt legacy AUTHORITY (ERP Fattorie Covelli et tout ce qui s'y rattache : licence `AUTH1`, `.authupdate`, desktop Electron 1.0.15, registre de modules legacy, super-admin historique, tables `org_*`/`iam_*`/`lic_*`) est **hors périmètre**. Aucune compatibilité, aucun adaptateur, aucune migration depuis ce format ne sera conçu dans ce projet.
3. Les constats de phase 0 sur le legacy restent dans les documents comme **contexte historique uniquement**, non comme cible d'intégration ni comme contrainte de compatibilité.
4. Le pilote porte sur le premier parcours complet **sur AUTHORITY PRO** : opérateur → tenant/client de référence → instance AUTHORITY PRO → licence → agent passif → révocation → audit corrélé.

## Options considérées
1. **AUTHORITY PRO uniquement** — retenue.
2. Périmètre initial « pilote Fattorie Covelli sur legacy » avec transition `AUTH1` — retirée (CC-ADR-003 superseded).
3. Les deux plateformes — rejetée.

## Conséquences
- Positives : périmètre net, suppression des risques de transition `AUTH1` et de la double chaîne de build desktop ; alignement total sur le socle Spring/Angular.
- Négatives : le legacy ne bénéficie pas du Control Center ; aucune donnée legacy n'est reprise.
- Risques : le contrat de contrôle côté Runtime AUTHORITY PRO reste à concevoir (ADR-0032 non implémenté, ADR-0019–0021) ; c'est le risque majeur du pilote (R-02, R-03, R-06).
- Coûts opérationnels : aucun coût de compatibilité legacy.

## Sécurité et données
Aucun accès aux bases legacy ni aux bases métier AUTHORITY PRO. Seuls les futurs contrats versionnés `/control/v1` font foi.

## Compatibilité et migration
Aucune compatibilité `AUTH1`. La licence et l'entitlement sont de nouveaux objets AUTHORITY PRO (voir CC-ADR-004).

## Validation
Tous les livrables de phase 1 et les lots ne doivent référencer que des entités/contrats AUTHORITY PRO ; la revue Gate 1 vérifie l'absence de dépendance legacy.
