# PARCOURS ET ÉCRANS — Control Center (pilote AUTHORITY PRO)

- **Date** : 2026-12-17 — Phase 2 (UX), Gate 2
- **Statut** : proposition à valider
- **Références** : `FEATURE-SPEC-PILOTE.md` (FEAT-PILOT-01), `CONTRACTS-CONTROL-V1.md`, `DATA-MODEL-CC.md`, `DESIGN-SYSTEM-CC.md`.
- **Prototype** : [`prototype/index.html`](prototype/index.html) (statique, sans réseau, thème sombre/clair, langues FR/EN/IT/AR avec RTL).

## 1. Sitemap (pilote)

```
/                        → redirection /login ou /overview
/login                   → étape 1 : mot de passe (→ mfaRequired, mfaToken)
/login/mfa               → étape 2 : code TOTP (session cc_session + CSRF)
/recovery                → clé de secours → session + nouveau lot de 3 clés (affiché une fois)
/overview                → tableau de bord (santé, KPI, alertes) — implémenté en L8 sous `/supervision` (accueil)
/customers               → clients de plateforme + tenants référencés
/customers/:id           → détail client/tenant
/instances               → instances gérées + installations + jetons d'enrôlement
/instances/:id           → détail, installations, heartbeats, jetons
/licenses                → licences (émission, révocation)
/licenses/:id            → détail licence, document signé, événements
/entitlements            → affectations (lecture/géré en L5.3 ; présente en pilote en lecture)
/operations/:id          → suivi d'opération (états, approbation, résultat)
/audit                   → journal d'audit corrélé, filtrable
/facturation             → facturation (hors pilote, L9.1) : offres, abonnements, factures, encaissements manuels
/settings                → langue, thème, session
```

Les domaines différés (commander, marketplace, IA, etc.) restent absents de la navigation du pilote — aucun lien mort.

**Implémenté L8 (`/supervision`, libellé « Supervision »)** : lecture seule — cartes KPI encadrées (connexions avec jauge segmentée et seuils de fraîcheur, commandes avec jauge de taux d'échec et latences, opérations par risque et top types), alertes calculées colorées par sévérité, activité 7 jours en barres, table Connexions filtrable par état, table Opérations filtrable par risque/type, pagination « Charger plus », sélecteur d'édition et Actualiser.

**Implémenté L9.1 (`/facturation`, libellé « Facturation », hors pilote)** : domaine commercial autonome séparé du métier ERP (DEC-014) — bandeau de périmètre avec mention « aucun connecteur de paiement, aucune donnée comptable client » ; 3 cartes KPI encadrées (Revenu récurrent MRR/ARR par devise avec jauge mensuel/annuel ; Factures avec jauge de taux d'encaissement à seuils 90 %/70 %, encours et retard ; Encaissements 30 jours et derniers paiements) ; activité mensuelle 6 mois en barres facturé/encaissé avec sélecteur de devise ; formulaires et tableaux Offres (création, retrait), Abonnements (création, résiliation, MRR normalisé), Factures (brouillon par période, filtres statut/retard) ; panneau détail facture avec historique des paiements et actions contextuelles (émettre, encaisser, annuler) ; pagination « Charger plus », sélecteur d'édition et Actualiser.

## 2. Navigation et disposition

- **Rail latéral** (gauche en LTR, droite en RTL) : logo Control Center, groupes :
  - *Supervision* : Vue d'ensemble, Audit
  - *Plateforme* : Clients & tenants, Instances, Licences, Entitlements
  - *Compte* : Paramètres, Déconnexion
- **Barre supérieure** : recherche/palette (`Ctrl+K`), indicateur d'état serveur (en ligne / hors ligne / stale), langue, thème, opérateur.
- Les entrées sont **filtrées par permissions** (`read`, `create`, `revoke`) ; le backend reste seul contrôleur de sécurité (401/403).
- Fil d'Ariane sur toutes les vues de détail ; retour à la liste parente visible.
- **Actions répétées sur chaque tableau** : exporter/copier, imprimer, filtrer — pas seulement en haut de page.

## 3. Matrice des écrans et permissions

| Écran | `read` | `create` (step-up TOTP) | `revoke` (step-up TOTP) | Notes |
|---|---|---|---|---|
| `/overview` | oui | — | — | KPI cliquables vers listes filtrées |
| `/customers` | oui | Créer client + tenant de référence → opération persistée | — | |
| `/instances` | oui | Créer instance (`PENDING`) ; générer jeton d'enrôlement (affiché **une fois**) | Révoquer jeton ; révoquer installation | |
| `/licenses` | oui | Émettre licence signée (idempotente) | Révoquer licence | Document signé téléchargeable/copiable |
| `/entitlements` | oui | Hors pilote (L5.3) | Hors pilote | Vue lecture + mention « géré en L5.3 » |
| `/operations/:id` | oui | — | — | États complets du modèle d'opération |
| `/audit` | oui | — | — | Filtres acteur/action/cible/résultat/période + traceId |
| `/settings` | oui | — | — | Langue, thème, session |

Toute action `create`/`revoke` passe par une **modale de confirmation** : résumé, cible, **raison obligatoire** (≥ 8 caractères), **code TOTP step-up**, bouton d'action nommé. En cas de code erroné : erreur `CC.STEP_UP_REQUIRED` (403), aucune mutation, opération non créée.

## 4. Écrans principaux (wireframes textuels)

### 4.1 Connexion (`/login` → `/login/mfa`)

```
┌──────────────────────────────────────────────────────────┐
│  [Panneau marque graphite + points lime/cyan]  │  Formulaire │
│                                                 │  Email       │
│                                                 │  Mot de passe│
│                                                 │  [Se connecter]
│                                                 │              │
└──────────────────────────────────────────────────────────┘
Étape 2 : « Entrez le code à 6 chiffres de votre application d'authentification »
- champ code (6 chiffres, autofocus, auto-submit désactivé), lien « Utiliser une clé de secours »
- erreurs : CC.SESSION_REQUIRED, identifiants invalides (message générique), compte verrouillé (429)
```

Règles : message d'erreur **générique** (« Identifiants invalides ») quel que soit le champ fautif ; limitation de débit affichée (« Nouvelle tentative dans 60 s ») sur 429 ; après MFA, redirection vers la page demandée initialement. Déconnexion = `POST /logout` + purge locale.

### 4.2 Vue d'ensemble (`/overview`)

- Rangée 1 — cartes KPI encadrées : **Instances actives** (x/y), **Licences actives** (x/y), **En grâce** (ambre si > 0), **Installations actives**, **Opérations en échec (24 h)** ; chaque carte : valeur tabulaire, variation, jauge ou seuil coloré, clic → liste filtrée.
- Rangée 2 — **Santé des installations** (table compacte : instance, dernier heartbeat, décalage horaire, version, statut) et **Activité récente** (audit 10 dernières lignes, lien « Tout l'audit »).
- Rangée 3 — **Alertes** : licences expirant sous 30 jours, licences en grâce, installations sans heartbeat > 24 h, jetons d'enrôlement non consommés expirés.
- États : squelette au chargement, état vide (« Aucune instance enregistrée — Créer une instance »), erreur avec code + traceId + Réessayer.

### 4.3 Clients & tenants (`/customers`, `/customers/:id`)

- Table : nom, type (client / tenant), contact, nombre d'instances, créé le, actions ligne (voir, copier l'ID).
- Bouton primaire **Créer un client** → modale (nom, pays, contact, référence tenant) + raison + step-up → opération → redirection détail.
- Détail : entête (nom, statut, identifiants), onglets *Instances*, *Licences*, *Audit*.
- Filtres : recherche nom/ID, type. État vide explicite.

### 4.4 Instances (`/instances`, `/instances/:id`)

- Table : nom, client/tenant, état (`PENDING`, `ACTIVE`, `REVOKED`, `DISABLED`), dernière activité (heartbeat), version, licence courante (badge), actions ligne.
- Bouton primaire **Créer une instance** (client, tenant, nom, environnement) → modale + raison + step-up.
- Détail — sections :
  1. **Informations et état** (statut, premier heartbeat, dernier heartbeat, décalage horaire, santé).
  2. **Installations** (installationId, clé publique courte, version, dernière requête, état) + action **Révoquer l'installation** (danger, raison + step-up).
  3. **Jetons d'enrôlement** : bouton **Générer un jeton** → modale de confirmation → résultat affiché **une seule fois** (encadré `CCENR-…`, bouton copier, avertissement « Ce jeton ne sera plus jamais affiché ») + date d'expiration ; action Révoquer sur les jetons actifs.
  4. **Licence courante** et lien vers la licence.
- État sans installation : message et rappel de la séquence (générer un jeton → enrôler l'agent).

### 4.5 Licences (`/licenses`, `/licenses/:id`)

- Table : identifiant court, client, plan, état (`ACTIVE`, `GRACE`, `EXPIRED`, `REVOKED`), émission, expiration, version, actions ligne (voir, copier l'ID, télécharger le document).
- Bouton primaire **Émettre une licence** → modale : client, tenant/instance, plan, expiration, jours de grâce (0–30), **raison**, step-up TOTP → opération → licence créée (`ISSUED`), événement `LicenseIssued` dans l'audit.
- Détail : métadonnées, **document signé** (bloc JSON avec `keyId`, signature tronquée + copier), **événements** (chronologie), action **Révoquer la licence** (danger, raison + step-up) ; l'état passe à `REVOKED` et le pull agent reflète l'état immédiatement.
- Rappel visible : « La licence porte le droit contractuel ; les modules et limites relèvent de l'entitlement. »

### 4.6 Entitlements (`/entitlements`)

- Vue lecture seule au pilote : table affectations (instance, modules, limites, période, statut), bandeau « L'affectation et l'application sont livrées au lot L5.3 ». Aucune action inactive sans explication.

### 4.7 Audit (`/audit`)

- Table : horodatage UTC + fuseau local, acteur (opérateur/agent/système), action, cible (type#id), résultat (succès/échec), `correlation_id`, `traceId`, source.
- Filtres : période, acteur, action, cible, résultat ; recherche par `correlation_id` / `traceId`.
- Ligne dépliable → détail JSON (policy context, métadonnées), lien vers l'opération reliée.
- Export CSV/JSON de la page courante ; pagination curseur ; **lecture seule** (aucune suppression).

### 4.8 Opération (`/operations/:id`)

- Entête : type d'opération, cible, demandeur, date, risque (`L0`–`L3`), raison.
- Frise d'états : `DRAFT → PENDING_APPROVAL → APPROVED → RUNNING → SUCCEEDED | FAILED | EXPIRED | CANCELLED` (au pilote : `PENDING_APPROVAL → APPROVED → RUNNING → SUCCEEDED|FAILED`).
- Cartes : approbation, exécution, résultat (`resultReference`), `idempotencyKey` (masquée partiellement), `correlationId`.
- Si `FAILED` : code d'erreur stable + traceId + bouton copier.

## 5. États transverses

| État | Rendu |
|---|---|
| **Loading** | squelettes (lignes de tableau, cartes KPI), libellé accessible « Chargement… » |
| **Empty** | illustration légère + phrase + action primaire pertinente (jamais un tableau vide muet) |
| **Error** | bandeau/carte `role="alert"` : titre lisible, code stable (`urn:authority-cc:problem:*` → libellé traduit), `traceId` copiable, bouton Réessayer |
| **Offline** | bandeau ambre permanent « Hors ligne — actions sensibles désactivées » ; lecture des dernières données en cache marquées `stale` ; boutons créer/révoquer/émettre désactivés avec `aria-disabled` et infobulle expliquant pourquoi |
| **Stale** | horodatage relatif + badge « Données synchronisées il y a X min » ; rafraîchissement manuel |
| **Forbidden (403)** | écran/carte « Action non autorisée » + code stable, sans divulgation d'existence d'objet |
| **Not Found (404)** | page simple + retour à la vue parente |

Mappage erreurs → messages (extrait) : `CC.SESSION_REQUIRED` (session expirée, retour login), `CC.STEP_UP_REQUIRED` (code invalide ou absent), `CC.ENROLLMENT_TOKEN_INVALID`, `CC.INSTALLATION_REVOKED`, `CC.SIGNATURE_INVALID`, `CC.SIGNATURE_TIMESTAMP_SKEW`, `CC.NOT_FOUND`, `CC.CONFLICT`, `CC.VALIDATION_FAILED` (messages par champ), `CC.RATE_LIMITED`.

## 6. Tables, filtres, recherche, pagination

- Pagination **curseur** (`?cursor=&limit=`, 25/50/100), jamais de compteur total supposé ; chargement incrémental « Charger plus » ou page suivante.
- Filtres combinables conservés dans l'URL (partage de lien) ; bouton « Réinitialiser ».
- Recherche : champ local à chaque liste (nom/ID) + palette globale `Ctrl+K` (écrans, actions autorisées, entités par nom/ID).
- Tri par en-tête sur colonnes admises ; tri par défaut = plus récent d'abord.
- Responsive : tableaux à défilement horizontal encadré sur mobile (< 960 px) ou bascule en cartes pour les écrans clés (licences, instances) ; actions toujours accessibles.

## 7. Parcours clés (résumé)

1. **Boucle opérateur** : `/login` → TOTP → `/overview` → `/instances` → Créer une instance (raison + TOTP) → `/instances/:id` → Générer un jeton (affiché une fois) → copier.
2. **Émission de licence** : `/licenses` → Émettre une licence → modale (raison + TOTP) → `/licenses/:id` → document signé → audit corrélé.
3. **Révocation** : `/licenses/:id` ou `/instances/:id` → Révoquer → modale (raison + TOTP) → état mis à jour → événement d'audit et opération reliés.
4. **Clé de secours** : `/login` → « Utiliser une clé de secours » → saisie → nouvel ensemble de 3 clés affiché **une seule fois** avec case à cocher « Je les ai enregistrées ».
5. **Session expirée** : toute action → 401 `CC.SESSION_REQUIRED` → redirection `/login` avec `returnUrl`, message discret.

## 8. Hors périmètre UX de cette phase

Design détaillé des domaines différés (commander, marketplace, IA, support, notifications) ; écrans agent (pas d'interface) ; personnalisation avancée. La facturation (`/facturation`) est traitée hors pilote en L9.1 (voir §1 et CC-ADR-015).
