# DESIGN SYSTEM — Control Center (AUTHORITY PRO)

- **Date** : 2026-12-17 — Phase 2 (UX), Gate 2
- **Statut** : proposition à valider
- **Identité** : graphite / noir en surfaces, **lime** équilibré en action primaire, **cyan** en accent informationnel.
- **Mode** : sombre par défaut, clair complet. **Langues** : FR / EN / IT / AR (RTL). **Base** : WCAG 2.1 AA.
- **Portée** : prototype de phase 2 et futurs tokens Angular (`frontend/`). Aucun code d'application livré ici.

## 1. Couleurs (tokens sémantiques)

### 1.1 Mode sombre (défaut)

| Token | Valeur | Usage |
|---|---|---|
| `--cc-bg` | `#0E1113` | fond application |
| `--cc-surface` | `#151B1E` | cartes, panneaux, tableaux |
| `--cc-surface-raised` | `#1D262A` | menus, popovers, lignes survolées |
| `--cc-border` | `#2A353A` | séparateurs, contours |
| `--cc-border-strong` | `#3D4C52` | champs actifs, focus neutre |
| `--cc-text` | `#E8EEF0` | texte principal |
| `--cc-text-muted` | `#9BA9AE` | texte secondaire, labels |
| `--cc-text-faint` | `#6E7D82` | placeholders, méta |
| `--cc-lime` | `#A8E63A` | action primaire, état actif, indicateur sain |
| `--cc-lime-strong` | `#8FCC24` | survol/pression primaire |
| `--cc-lime-ink` | `#101611` | texte sur lime |
| `--cc-lime-soft` | `rgba(168,230,58,.14)` | fonds de badge/actif |
| `--cc-cyan` | `#2CD4E8` | information, liens, foyer, graphiques |
| `--cc-cyan-soft` | `rgba(44,212,232,.14)` | fonds info |
| `--cc-warn` | `#F5B942` | avertissement, licence en grâce |
| `--cc-warn-soft` | `rgba(245,185,66,.15)` | fonds avertissement |
| `--cc-danger` | `#FF6B6B` | erreur, révoqué, destructive |
| `--cc-danger-soft` | `rgba(255,107,107,.15)` | fonds erreur |
| `--cc-ok` | `#5FE0A0` | succès |
| `--cc-focus` | `#2CD4E8` | anneau de focus (2 px + offset 2 px) |

### 1.2 Mode clair

| Token | Valeur |
|---|---|
| `--cc-bg` | `#F2F5F4` |
| `--cc-surface` | `#FFFFFF` |
| `--cc-surface-raised` | `#EAF0EF` |
| `--cc-border` | `#D5DEDC` |
| `--cc-border-strong` | `#B4C3C0` |
| `--cc-text` | `#0F1719` |
| `--cc-text-muted` | `#4E5F63` |
| `--cc-text-faint` | `#7C8C90` |
| `--cc-lime` | `#3F7A00` (lime assombri pour contraste texte/fond clair) |
| `--cc-lime-strong` | `#2F5C00` |
| `--cc-lime-ink` | `#FFFFFF` |
| `--cc-lime-soft` | `rgba(63,122,0,.12)` |
| `--cc-cyan` | `#087E8B` |
| `--cc-cyan-soft` | `rgba(8,126,139,.12)` |
| `--cc-warn` | `#9A6400` |
| `--cc-warn-soft` | `rgba(154,100,0,.12)` |
| `--cc-danger` | `#C62828` |
| `--cc-danger-soft` | `rgba(198,40,40,.10)` |
| `--cc-ok` | `#1B7F4C` |
| `--cc-focus` | `#087E8B` |

### 1.3 Règles d'usage

- Le lime est **rare** : une seule action primaire par vue ; jamais lime sur lime.
- Le cyan ne sert jamais d'action primaire : liens, foyer, sélection, courbes.
- Les statuts sémantiques (licence `ACTIVE`, `GRACE`, `EXPIRED`, `REVOKED` ; installation `ACTIVE`, `REVOKED` ; opération `SUCCEEDED`…) utilisent toujours **icône + libellé + couleur**, jamais la couleur seule.
- Contraste minimum vérifié : texte principal ≥ 7:1 sur surfaces sombres ; texte muted ≥ 4.5:1 ; `--cc-lime` sur `--cc-bg` sombre ≥ 9:1.

## 2. Typographie

| Token | Valeur |
|---|---|
| `--cc-font-sans` | `"Inter", "Segoe UI", system-ui, sans-serif` |
| `--cc-font-mono` | `"JetBrains Mono", ui-monospace, monospace` (identifiants, jetons, hashes, signatures) |
| `--cc-fs-xs` / `--cc-lh-xs` | 12 px / 16 px — méta, badges |
| `--cc-fs-sm` / `--cc-lh-sm` | 13 px / 18 px — tableaux denses, labels |
| `--cc-fs-md` / `--cc-lh-md` | 14 px / 20 px — corps |
| `--cc-fs-lg` | 16 px / 24 px — titres de carte |
| `--cc-fs-xl` | 20 px / 28 px — titres de page |
| `--cc-fs-kpi` | 28 px / 32 px, tabulaire, `font-variant-numeric: tabular-nums` |

Poids : 400 texte, 500 labels/actions, 600 titres. Pas d'italique hors citation.

## 3. Espacement, grille, rayon, élévation

- Échelle 4 px : `--space-1` 4, `2` 8, `3` 12, `4` 16, `5` 20, `6` 24, `8` 32, `10` 40, `12` 48.
- Grille app : rail latéral 240 px (réduit à 64 px < 1280 px) + contenu max 1440 px, gouttières 24 px ; mobile : colonne unique, navigation en tiroir.
- Rayons : `--radius-sm` 6 px (champs, badges), `--radius-md` 10 px (cartes, boutons), `--radius-lg` 14 px (modales, tiroirs).
- Élévation : `--shadow-1` `0 1px 2px rgba(0,0,0,.35)` ; `--shadow-2` `0 8px 24px rgba(0,0,0,.35)` (popovers, tiroirs).
- Points de rupture : `sm` 640, `md` 960, `lg` 1280, `xl` 1600 px.

## 4. Composants de base

| Composant | Spécification |
|---|---|
| **Bouton primaire** | fond `--cc-lime`, texte `--cc-lime-ink`, rayon md, hauteur 36 px (44 px mobile), label + verbe explicite (« Émettre la licence ») |
| **Bouton secondaire** | fond transparent, bordure `--cc-border-strong`, texte `--cc-text` |
| **Bouton fantôme / icône** | pas de fond, fond `--cc-surface-raised` au survol, `aria-label` obligatoire |
| **Bouton danger** | texte `--cc-danger`, bordure `--cc-danger` ; confirmation explicite obligatoire |
| **Champ** | hauteur 36 px, fond `--cc-surface`, bordure `--cc-border`, label au-dessus (jamais de placeholder seul), aide en `--cc-text-muted`, erreur en `--cc-danger` sous le champ + `aria-describedby` |
| **Tableau** | en-têtes 12 px majuscules `--cc-text-muted`, lignes 44 px, tri indiqué par chevron, actions ligne à droite (imprimer/exporter/copier), pagination curseur en pied (`Précédent` / `Suivant`, `25 / 50 / 100`), état vide dédié |
| **Badge de statut** | pastille 6 px + libellé ; variantes `ok`, `warn`, `danger`, `info`, `neutral` en `-soft` |
| **Carte KPI** | libellé, valeur tabulaire, variation, jauge ou sparkline, seuil coloré ; cliquable vers la liste filtrée |
| **Tiroir latéral** | 480 px (100 % mobile), détail d'une entité sans quitter la liste, `Échap` ferme, focus piégé, retour au déclencheur |
| **Modale de confirmation** | titre, résumé de l'action, cible, champ **raison** (obligatoire, min 8 caractères), étape **step-up TOTP** intégrée, bouton danger nommé (« Révoquer la licence ») |
| **Bandeau d'état** | `offline` (ambre, « Hors ligne — les actions sensibles sont désactivées »), `stale` (ambre, « Données de synchronisation vieilles de X min »), `error` (rouge, code stable + `traceId` + bouton copier) |
| **Toast** | bas droite, 4 s, succès/échec, jamais pour une information critique seule |
| **Palette de commandes** | `Ctrl/Cmd + K`, navigation et actions autorisées seulement, résultats groupés (Écrans / Actions / Entités), `Échap` ferme |
| **Bascule thème** | sombre/clair/système, persistée localement |
| **Sélecteur de langue** | FR / EN / IT / AR, changement immédiat, mémorisé |

## 5. Mouvement

- Durées : 120 ms (survol), 200 ms (tiroir, modale), 250 ms (toast). Courbe `cubic-bezier(.2,.7,.2,1)`.
- `prefers-reduced-motion: reduce` : aucune transition non essentielle, pas de spinner animé (libellé « Chargement… »).
- Squelettes de chargement pour les listes et cartes (pas de saut de mise en page).

## 6. Accessibilité (exigences)

1. Tout élément interactif atteignable au clavier, ordre logique, anneau de focus visible (`--cc-focus`).
2. Formulaires : labels associés, erreurs annoncées (`role="alert"`), aucune erreur signalée par la couleur seule.
3. Modales et tiroirs : `role="dialog"`, `aria-modal="true"`, focus piégé, retour du focus au déclencheur.
4. Tableaux : `<caption>` ou titre associé, `scope="col"`, tri annoncé (`aria-sort`).
5. Zoom 200 % sans perte de fonction ; cibles tactiles ≥ 44 px sur mobile.
6. Aucune information portée par une image seule ; contrastes AA vérifiés en CI (axe-core en E2E au lot L3.1).
7. Langue déclarée (`<html lang>` / `dir`) et titres de page traduits.

## 7. Implémentation future (indicatif)

- Tokens exposés en CSS custom properties + feuille SCSS Angular ; thème par `data-theme="dark|light"` sur `<html>`.
- Arborescence : `frontend/src/styles/tokens.css`, `frontend/src/app/shared/ui/*` (bouton, champ, tableau, badge, carte, tiroir, modale, palette).
- Aucun langage de design tiers par défaut ; toute dépendance UI soumise à ADR.
