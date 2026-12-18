# CC-ADR-010 — Plateforme unique : toutes les éditions AUTHORITY (catalogue extensible)

- Statut : Accepted (décision propriétaire du 2026-12-17, avant le lot L4.2)
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : périmètre, modèle de données, licences, UX
- Remplace : CC-ADR-009 (périmètre AUTHORITY PRO uniquement)

## Contexte

Le Control Center avait été limité à AUTHORITY PRO (CC-ADR-009). Le propriétaire demande désormais **une seule et unique plateforme** qui gère **toutes les versions d'AUTHORITY** (Standard, Standalone, Hybrid, Pro, etc.) avec une **navigation entre les versions depuis la même plateforme**. Quatre arbitrages ont été tranchés le 2026-12-17 :

1. Le catalogue des éditions est **extensible** et géré dans le Control Center (prérempli avec Standard, Standalone, Hybrid, Pro et Classic).
2. Le legacy AUTHORITY (desktop 1.0.15, licence `AUTH1`, `.authupdate`) entre dans le catalogue comme **édition `classic`**, référencée et visible comme les autres ; son intégration technique profonde relève d'un lot dédié.
3. La navigation prend la forme d'un **sélecteur d'édition + vue consolidée** « Toutes éditions ».
4. Les licences utilisent **un contrat unique** (même document signé Ed25519, même endpoint) avec un champ `edition` dans le payload ; l'entitlement reste séparé (CC-ADR-004).

## Décision

1. **Une plateforme, toutes éditions.** L'édition est une dimension du modèle, pas une application séparée : table `cc_edition` (code, libellé, description, statut `ACTIVE|RETIRED`, ordre), administrée depuis le Control Center (création/retrait avec step-up, raison, opération et audit), préremplie avec `standard`, `standalone`, `hybrid`, `pro`, `classic`.
2. **Instance → édition.** Chaque instance supervisée porte une édition obligatoire (`edition_code`, référencée dans `cc_edition`, active à la création). Les vues « par édition » et la vue « Toutes éditions » sont deux filtres sur le même socle.
3. **Licence → édition.** Chaque licence enregistre l'édition de l'instance au moment de l'émission (`edition_code`) et le payload signé gagne un champ `edition` obligatoire. L'enveloppe signée reste `v:1`, `alg:ed25519`. Aucun contrat par édition.
4. **Classic (legacy).** L'édition `classic` est référencée dans le catalogue et utilisable comme toute édition (instance, licence) ; aucun adaptateur `AUTH1`/`.authupdate`, aucune reprise de données legacy n'est livrée dans ce lot — intégration technique dans un lot dédié.
5. **Frontières de sécurité inchangées.** Aucun accès SQL direct aux bases métier ou legacy ; seuls les contrats versionnés `/control/v1` font foi ; le Control Center reste un Control Plane.

## Options considérées

1. **Catalogue extensible + un contrat licence unique avec `edition`** — retenue.
2. Catalogue figé (4 éditions codées en dur) — rejeté : toute nouvelle version imposerait un redéploiement.
3. Plateformes séparées par édition (ou contrats de licence par édition) — rejeté : duplication, navigation impossible depuis une interface unique.
4. Legacy laissé hors catalogue — rejeté par le propriétaire.

## Conséquences

- Positives : un seul référentiel clients/instances/licences/audit pour tout l'écosystème AUTHORITY ; ajout d'une édition sans changement de code ; navigation transverse et par édition sur les mêmes données.
- Négatives : le payload de licence évolue (champ `edition` requis) ; le contrat OpenAPI est mis à jour ; les instances existantes sont rattachées à `pro` par la migration V3.
- Risques : multiplicité des éditions sans règles d'entitlement par édition → les règles par édition restent dans le registre d'entitlements (L5), la licence ne porte que `edition` + `plan`.
- Coûts opérationnels : aucun coût de compatibilité legacy dans ce lot.

## Sécurité et données

Les garde-fous de CC-ADR-009 restent en vigueur : aucun accès aux bases métier/legacy, contrats `/control/v1` uniquement, audit chaîné et corrélé pour chaque opération d'édition.

## Validation

- Migration `V3__editions_catalog.sql` : table `cc_edition`, 5 éditions préremplies, `edition_code` sur instances et licences.
- Tests : payload de licence contient `edition`, catalogue prérempli vérifié, E2E filtré par édition.
- Contrat `docs/contracts/control-v1.openapi.yaml` mis à jour (Edition, `edition` sur Instance/License/LicensePayload, endpoints `/operator/editions`).
