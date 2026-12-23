import { JsonPipe } from '@angular/common';
import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import {
  ControlApi,
  MarketplaceCatalogItem,
  MarketplaceGrant,
  MarketplaceListing,
  MarketplacePublisher,
  MarketplaceVersionItem,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDateTime, isUnauthorized } from '../core/ui';

interface PublisherForm {
  code: string;
  name: string;
  kind: string;
  contactEmail: string;
  reason: string;
  stepUp: string;
}

interface ListingForm {
  publisherId: string;
  code: string;
  name: string;
  category: string;
  summary: string;
  editionCode: string;
  reason: string;
  stepUp: string;
}

interface VersionForm {
  version: string;
  minAppVersion: string;
  maxAppVersion: string;
  artifactName: string;
  artifactSha256: string;
  artifactSizeBytes: string;
  releaseNotes: string;
  reason: string;
  stepUp: string;
}

interface GrantForm {
  listingId: string;
  customerId: string;
  instanceId: string;
  planId: string;
  expiresAt: string;
  reason: string;
  stepUp: string;
}

type ActionKind =
  | 'publisher-suspend'
  | 'publisher-activate'
  | 'listing-withdraw'
  | 'version-review'
  | 'version-certify'
  | 'version-publish'
  | 'version-withdraw'
  | 'grant-revoke';

interface ActionTarget {
  kind: ActionKind;
  id: string;
  label: string;
}

const CATEGORIES = ['MODULE', 'EXTENSION', 'CONNECTOR', 'TEMPLATE', 'COMPONENT'];
const KINDS = ['OFFICIAL', 'PARTNER'];
const EMPTY_PUBLISHER: PublisherForm = { code: '', name: '', kind: 'OFFICIAL', contactEmail: '', reason: '', stepUp: '' };
const EMPTY_LISTING: ListingForm = {
  publisherId: '',
  code: '',
  name: '',
  category: 'MODULE',
  summary: '',
  editionCode: '',
  reason: '',
  stepUp: '',
};
const EMPTY_VERSION: VersionForm = {
  version: '',
  minAppVersion: '',
  maxAppVersion: '',
  artifactName: '',
  artifactSha256: '',
  artifactSizeBytes: '',
  releaseNotes: '',
  reason: '',
  stepUp: '',
};
const EMPTY_GRANT: GrantForm = {
  listingId: '',
  customerId: '',
  instanceId: '',
  planId: '',
  expiresAt: '',
  reason: '',
  stepUp: '',
};

@Component({
  selector: 'cc-marketplace-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink, JsonPipe],
  template: `
    <section class="ops-head">
      <div>
        <h1>Marketplace &amp; Extension Center</h1>
        <p>
          Éditeurs, fiches (modules, extensions, connecteurs, templates, composants), versions certifiées et
          manifestes signés Ed25519, publication, retrait et droits commerciaux par client ou instance.
          Chaque action exige un motif, un code TOTP (step-up) et une clé d’idempotence.
        </p>
      </div>
      <div class="ops-actions">
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    @if (info()) {
      <p class="alert success">{{ info() }}</p>
    }

    <section class="card">
      <h2>Éditeurs ({{ publishers().length }})</h2>
      <p class="hint">Éditeur officiel (AUTHORITY) ou partenaire. Un éditeur suspendu ne peut plus créer ni publier de version.</p>
      <form class="ops-form" (ngSubmit)="createPublisher()">
        <div class="field">
          <label for="pub-code">Code * (a-z, 0-9, tirets)</label>
          <input id="pub-code" name="pubCode" maxlength="40" required [ngModel]="publisherForm().code" (ngModelChange)="patchPublisher('code', $event)" />
        </div>
        <div class="field">
          <label for="pub-name">Nom *</label>
          <input id="pub-name" name="pubName" maxlength="120" required [ngModel]="publisherForm().name" (ngModelChange)="patchPublisher('name', $event)" />
        </div>
        <div class="field">
          <label for="pub-kind">Type *</label>
          <select id="pub-kind" name="pubKind" [ngModel]="publisherForm().kind" (ngModelChange)="patchPublisher('kind', $event)">
            @for (kind of kinds; track kind) {
              <option [value]="kind">{{ kind }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="pub-email">Contact (optionnel)</label>
          <input id="pub-email" name="pubEmail" type="email" maxlength="254" [ngModel]="publisherForm().contactEmail" (ngModelChange)="patchPublisher('contactEmail', $event)" />
        </div>
        <div class="field">
          <label for="pub-reason">Motif * (8 caractères min.)</label>
          <input id="pub-reason" name="pubReason" maxlength="500" required [ngModel]="publisherForm().reason" (ngModelChange)="patchPublisher('reason', $event)" />
        </div>
        <div class="field">
          <label for="pub-stepup">Code TOTP *</label>
          <input id="pub-stepup" name="pubStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="publisherForm().stepUp" (ngModelChange)="patchPublisher('stepUp', $event)" />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">Créer l’éditeur</button>
        </div>
      </form>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr><th>Éditeur</th><th>Type</th><th>Contact</th><th>Statut</th><th>Créé le</th><th>Actions</th></tr>
          </thead>
          <tbody>
            @for (p of publishers(); track p.id) {
              <tr>
                <td><strong>{{ p.name }}</strong><div class="small mono">{{ p.code }}</div></td>
                <td><span class="badge">{{ p.kind }}</span></td>
                <td class="small">{{ p.contactEmail || '—' }}</td>
                <td>
                  <span [class]="p.status === 'ACTIVE' ? 'badge ok' : 'badge danger'">{{ p.status }}</span>
                  @if (p.suspendedReason) {
                    <div class="small">{{ p.suspendedReason }}</div>
                  }
                </td>
                <td class="small">{{ fmtDateTime(p.createdAt) }}</td>
                <td class="actions">
                  @if (p.status === 'ACTIVE') {
                    <button class="btn danger small" type="button" (click)="pickAction('publisher-suspend', p.id, p.name)">Suspendre</button>
                  } @else {
                    <button class="btn small" type="button" (click)="pickAction('publisher-activate', p.id, p.name)">Réactiver</button>
                  }
                </td>
              </tr>
            } @empty {
              <tr><td colspan="6" class="small">Aucun éditeur.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    <section class="card">
      <h2>Fiches du catalogue ({{ listings().length }})</h2>
      <p class="hint">Une fiche porte les versions. Elle passe en PUBLISHED à la publication de sa première version et disparaît du catalogue si elle est retirée.</p>
      <form class="ops-form" (ngSubmit)="createListing()">
        <div class="field">
          <label for="ls-publisher">Éditeur *</label>
          <select id="ls-publisher" name="lsPublisher" required [ngModel]="listingForm().publisherId" (ngModelChange)="patchListing('publisherId', $event)">
            <option value="">— choisir —</option>
            @for (p of activePublishers(); track p.id) {
              <option [value]="p.id">{{ p.name }} ({{ p.code }})</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="ls-code">Code * (a-z, 0-9, tirets)</label>
          <input id="ls-code" name="lsCode" maxlength="40" required [ngModel]="listingForm().code" (ngModelChange)="patchListing('code', $event)" />
        </div>
        <div class="field">
          <label for="ls-name">Nom *</label>
          <input id="ls-name" name="lsName" maxlength="120" required [ngModel]="listingForm().name" (ngModelChange)="patchListing('name', $event)" />
        </div>
        <div class="field">
          <label for="ls-cat">Catégorie *</label>
          <select id="ls-cat" name="lsCat" [ngModel]="listingForm().category" (ngModelChange)="patchListing('category', $event)">
            @for (c of categories; track c) {
              <option [value]="c">{{ c }}</option>
            }
          </select>
        </div>
        <div class="field span2">
          <label for="ls-summary">Résumé * (500 caractères max.)</label>
          <input id="ls-summary" name="lsSummary" maxlength="500" required [ngModel]="listingForm().summary" (ngModelChange)="patchListing('summary', $event)" />
        </div>
        <div class="field">
          <label for="ls-edition">Édition (optionnel)</label>
          <input id="ls-edition" name="lsEdition" maxlength="30" placeholder="ex. pro" [ngModel]="listingForm().editionCode" (ngModelChange)="patchListing('editionCode', $event)" />
        </div>
        <div class="field">
          <label for="ls-reason">Motif * (8 caractères min.)</label>
          <input id="ls-reason" name="lsReason" maxlength="500" required [ngModel]="listingForm().reason" (ngModelChange)="patchListing('reason', $event)" />
        </div>
        <div class="field">
          <label for="ls-stepup">Code TOTP *</label>
          <input id="ls-stepup" name="lsStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="listingForm().stepUp" (ngModelChange)="patchListing('stepUp', $event)" />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">Créer la fiche</button>
        </div>
      </form>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr><th>Fiche</th><th>Éditeur</th><th>Catégorie</th><th>Édition</th><th>Statut</th><th>Créée le</th><th>Actions</th></tr>
          </thead>
          <tbody>
            @for (l of listings(); track l.id) {
              <tr [class.selected]="selectedListing()?.id === l.id">
                <td><strong>{{ l.name }}</strong><div class="small mono">{{ l.code }}</div><div class="small">{{ l.summary }}</div></td>
                <td>{{ l.publisherName }} <span class="badge">{{ l.publisherKind }}</span></td>
                <td><span class="badge">{{ l.category }}</span></td>
                <td class="small">{{ l.editionCode || 'toutes' }}</td>
                <td>
                  <span [class]="l.status === 'PUBLISHED' ? 'badge ok' : l.status === 'DRAFT' ? 'badge warn' : 'badge danger'">{{ l.status }}</span>
                  @if (l.withdrawnReason) {
                    <div class="small">{{ l.withdrawnReason }}</div>
                  }
                </td>
                <td class="small">{{ fmtDateTime(l.createdAt) }}</td>
                <td class="actions">
                  <button class="btn ghost small" type="button" (click)="selectListing(l)">Versions</button>
                  @if (l.status !== 'WITHDRAWN') {
                    <button class="btn danger small" type="button" (click)="pickAction('listing-withdraw', l.id, l.name)">Retirer</button>
                  }
                </td>
              </tr>
            } @empty {
              <tr><td colspan="7" class="small">Aucune fiche.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    @if (selectedListing(); as listing) {
      <section class="card">
        <h2>Versions — {{ listing.name }} <span class="mono small">{{ listing.code }}</span></h2>
        <p class="hint">
          Cycle de version : brouillon → revue de sécurité → certification (CERTIFIED exige PASSED) → publication
          (manifeste signé Ed25519) → retrait éventuel. Compatibilité exprimée en semver avec la version d’AUTHORITY.
        </p>
        <form class="ops-form" (ngSubmit)="addVersion()">
          <div class="field">
            <label for="v-version">Version * (semver)</label>
            <input id="v-version" name="vVersion" maxlength="40" placeholder="1.0.0" required [ngModel]="versionForm().version" (ngModelChange)="patchVersion('version', $event)" />
          </div>
          <div class="field">
            <label for="v-min">Version app. min. *</label>
            <input id="v-min" name="vMin" maxlength="40" placeholder="1.0.0" required [ngModel]="versionForm().minAppVersion" (ngModelChange)="patchVersion('minAppVersion', $event)" />
          </div>
          <div class="field">
            <label for="v-max">Version app. max. (optionnel)</label>
            <input id="v-max" name="vMax" maxlength="40" [ngModel]="versionForm().maxAppVersion" (ngModelChange)="patchVersion('maxAppVersion', $event)" />
          </div>
          <div class="field">
            <label for="v-art">Artefact * (nom du paquet)</label>
            <input id="v-art" name="vArt" maxlength="120" placeholder="connecteur-1.0.0.zip" required [ngModel]="versionForm().artifactName" (ngModelChange)="patchVersion('artifactName', $event)" />
          </div>
          <div class="field span2">
            <label for="v-sha">Empreinte SHA-256 de l’artefact * (64 hex)</label>
            <input id="v-sha" name="vSha" maxlength="64" class="mono" required [ngModel]="versionForm().artifactSha256" (ngModelChange)="patchVersion('artifactSha256', $event)" />
          </div>
          <div class="field">
            <label for="v-size">Taille (octets, optionnel)</label>
            <input id="v-size" name="vSize" type="number" min="0" [ngModel]="versionForm().artifactSizeBytes" (ngModelChange)="patchVersion('artifactSizeBytes', $event)" />
          </div>
          <div class="field span2">
            <label for="v-notes">Notes de version (optionnel, 2000 max.)</label>
            <input id="v-notes" name="vNotes" maxlength="2000" [ngModel]="versionForm().releaseNotes" (ngModelChange)="patchVersion('releaseNotes', $event)" />
          </div>
          <div class="field">
            <label for="v-reason">Motif * (8 caractères min.)</label>
            <input id="v-reason" name="vReason" maxlength="500" required [ngModel]="versionForm().reason" (ngModelChange)="patchVersion('reason', $event)" />
          </div>
          <div class="field">
            <label for="v-stepup">Code TOTP *</label>
            <input id="v-stepup" name="vStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="versionForm().stepUp" (ngModelChange)="patchVersion('stepUp', $event)" />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="busy()">Ajouter le brouillon</button>
          </div>
        </form>
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr><th>Version</th><th>Compatibilité</th><th>Artefact</th><th>Revue sécurité</th><th>Certification</th><th>Statut</th><th>Signature</th><th>Actions</th></tr>
            </thead>
            <tbody>
              @for (v of versions(); track v.id) {
                <tr>
                  <td class="mono">{{ v.version }}</td>
                  <td class="small">{{ v.minAppVersion }} → {{ v.maxAppVersion || '∞' }}</td>
                  <td class="small">{{ v.artifactName }}<div class="mono small hash">{{ v.artifactSha256 }}</div></td>
                  <td>
                    <span [class]="v.securityReviewStatus === 'PASSED' ? 'badge ok' : v.securityReviewStatus === 'FAILED' ? 'badge danger' : 'badge warn'">{{ v.securityReviewStatus }}</span>
                    @if (v.securityReviewNote) {
                      <div class="small">{{ v.securityReviewNote }}</div>
                    }
                  </td>
                  <td>
                    <span [class]="v.certificationStatus === 'CERTIFIED' ? 'badge ok' : v.certificationStatus === 'REJECTED' ? 'badge danger' : 'badge warn'">{{ v.certificationStatus }}</span>
                    @if (v.certificationNote) {
                      <div class="small">{{ v.certificationNote }}</div>
                    }
                  </td>
                  <td>
                    <span [class]="v.status === 'PUBLISHED' ? 'badge ok' : v.status === 'DRAFT' ? 'badge warn' : 'badge danger'">{{ v.status }}</span>
                    @if (v.withdrawnReason) {
                      <div class="small">{{ v.withdrawnReason }}</div>
                    }
                  </td>
                  <td class="small">
                    @if (v.keyId) {
                      <span class="mono">{{ v.keyId }}</span>
                      <div class="mono hash">{{ v.documentHash }}</div>
                    } @else { — }
                  </td>
                  <td class="actions">
                    @if (v.status === 'DRAFT' && v.securityReviewStatus === 'PENDING') {
                      <button class="btn ghost small" type="button" (click)="pickAction('version-review', v.id, 'Version ' + v.version)">Revue sécurité</button>
                    }
                    @if (v.status === 'DRAFT' && v.certificationStatus === 'PENDING') {
                      <button class="btn ghost small" type="button" (click)="pickAction('version-certify', v.id, 'Version ' + v.version)">Certifier</button>
                    }
                    @if (v.status === 'DRAFT' && v.certificationStatus === 'CERTIFIED' && v.securityReviewStatus === 'PASSED') {
                      <button class="btn small" type="button" (click)="pickAction('version-publish', v.id, 'Version ' + v.version)">Publier</button>
                    }
                    @if (v.status === 'PUBLISHED') {
                      <button class="btn danger small" type="button" (click)="pickAction('version-withdraw', v.id, 'Version ' + v.version)">Retirer</button>
                    }
                  </td>
                </tr>
              } @empty {
                <tr><td colspan="8" class="small">Aucune version pour cette fiche.</td></tr>
              }
            </tbody>
          </table>
        </div>
      </section>
    }

    @if (actionTarget(); as target) {
      <section class="card">
        <h2>{{ actionTitle(target.kind) }} — {{ target.label }}</h2>
        @if (target.kind === 'version-review' || target.kind === 'version-certify') {
          <p class="hint">
            @if (target.kind === 'version-review') {
              Consigner le résultat de la revue de sécurité ; un échec ou un rejet est définitif pour cette version.
            } @else {
              La certification CERTIFIED exige une revue de sécurité PASSED.
            }
          </p>
        }
        <form class="ops-form" (ngSubmit)="submitAction()">
          @if (target.kind === 'version-review') {
            <div class="field">
              <label for="act-outcome">Résultat *</label>
              <select id="act-outcome" name="actOutcome" [ngModel]="actionForm().outcome" (ngModelChange)="patchAction('outcome', $event)">
                <option value="PASSED">PASSED</option>
                <option value="FAILED">FAILED</option>
              </select>
            </div>
          }
          @if (target.kind === 'version-certify') {
            <div class="field">
              <label for="act-outcome">Décision *</label>
              <select id="act-outcome" name="actOutcome" [ngModel]="actionForm().outcome" (ngModelChange)="patchAction('outcome', $event)">
                <option value="CERTIFIED">CERTIFIED</option>
                <option value="REJECTED">REJECTED</option>
              </select>
            </div>
          }
          @if (target.kind === 'version-review' || target.kind === 'version-certify') {
            <div class="field span2">
              <label for="act-note">Note * (8 caractères min.)</label>
              <input id="act-note" name="actNote" maxlength="500" required [ngModel]="actionForm().note" (ngModelChange)="patchAction('note', $event)" />
            </div>
          }
          <div class="field">
            <label for="act-reason">Motif * (8 caractères min.)</label>
            <input id="act-reason" name="actReason" maxlength="500" required [ngModel]="actionForm().reason" (ngModelChange)="patchAction('reason', $event)" />
          </div>
          <div class="field">
            <label for="act-stepup">Code TOTP *</label>
            <input id="act-stepup" name="actStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="actionForm().stepUp" (ngModelChange)="patchAction('stepUp', $event)" />
          </div>
          <div class="form-actions">
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer</button>
            <button class="btn ghost" type="button" (click)="actionTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }

    <section class="card">
      <h2>Catalogue publié ({{ catalog().length }})</h2>
      <p class="hint">
        Dernière version publiée par fiche, avec son manifeste signé. La distribution à un agent exige en plus un droit
        commercial ACTIF accordé au client (ou à l’instance) via <code>GET /control/v1/installations/current/marketplace</code>.
      </p>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr><th>Fiche</th><th>Éditeur</th><th>Catégorie</th><th>Édition</th><th>Version</th><th>Signature</th><th>Manifeste</th></tr>
          </thead>
          <tbody>
            @for (c of catalog(); track c.listingId) {
              <tr>
                <td><strong>{{ c.name }}</strong><div class="small mono">{{ c.code }}</div></td>
                <td>{{ c.publisherName }} <span class="badge">{{ c.publisherKind }}</span></td>
                <td><span class="badge">{{ c.category }}</span></td>
                <td class="small">{{ c.editionCode || 'toutes' }}</td>
                <td class="mono">{{ c.version.version }}</td>
                <td class="small"><span class="mono">{{ c.version.keyId }}</span><div class="mono hash">{{ c.version.documentHash }}</div></td>
                <td class="small"><details><summary>Voir</summary><pre class="mono doc">{{ c.version.document | json }}</pre></details></td>
              </tr>
            } @empty {
              <tr><td colspan="7" class="small">Aucune version publiée.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    <section class="card">
      <h2>Droits commerciaux ({{ grants().length }})</h2>
      <p class="hint">
        Un droit accorde à un client (ou à une instance de ce client) l’accès aux versions publiées d’une fiche. Il peut
        être rattaché à un plan de facturation (<a routerLink="/facturation">Facturation</a>), expirer et être révoqué.
        Les identifiants client / instance sont visibles dans <a routerLink="/clients">Clients</a> et <a routerLink="/instances">Instances</a>.
      </p>
      <form class="ops-form" (ngSubmit)="createGrant()">
        <div class="field">
          <label for="gr-listing">Fiche *</label>
          <select id="gr-listing" name="grListing" required [ngModel]="grantForm().listingId" (ngModelChange)="patchGrant('listingId', $event)">
            <option value="">— choisir —</option>
            @for (l of grantableListings(); track l.id) {
              <option [value]="l.id">{{ l.name }} ({{ l.code }})</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="gr-customer">Client (UUID) *</label>
          <input id="gr-customer" name="grCustomer" class="mono" maxlength="36" required [ngModel]="grantForm().customerId" (ngModelChange)="patchGrant('customerId', $event)" />
        </div>
        <div class="field">
          <label for="gr-instance">Instance (UUID, optionnel)</label>
          <input id="gr-instance" name="grInstance" class="mono" maxlength="36" [ngModel]="grantForm().instanceId" (ngModelChange)="patchGrant('instanceId', $event)" />
        </div>
        <div class="field">
          <label for="gr-plan">Plan de facturation (UUID, optionnel)</label>
          <input id="gr-plan" name="grPlan" class="mono" maxlength="36" [ngModel]="grantForm().planId" (ngModelChange)="patchGrant('planId', $event)" />
        </div>
        <div class="field">
          <label for="gr-expires">Expiration (ISO-8601 UTC, optionnel)</label>
          <input id="gr-expires" name="grExpires" maxlength="40" placeholder="2027-01-01T00:00:00Z" [ngModel]="grantForm().expiresAt" (ngModelChange)="patchGrant('expiresAt', $event)" />
        </div>
        <div class="field">
          <label for="gr-reason">Motif * (8 caractères min.)</label>
          <input id="gr-reason" name="grReason" maxlength="500" required [ngModel]="grantForm().reason" (ngModelChange)="patchGrant('reason', $event)" />
        </div>
        <div class="field">
          <label for="gr-stepup">Code TOTP *</label>
          <input id="gr-stepup" name="grStepUp" inputmode="numeric" maxlength="6" autocomplete="one-time-code" required [ngModel]="grantForm().stepUp" (ngModelChange)="patchGrant('stepUp', $event)" />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">Accorder le droit</button>
        </div>
      </form>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr><th>Fiche</th><th>Client</th><th>Instance</th><th>Plan</th><th>Statut</th><th>Accordé le</th><th>Expiration</th><th>Actions</th></tr>
          </thead>
          <tbody>
            @for (g of grants(); track g.id) {
              <tr>
                <td><strong>{{ g.listingName }}</strong><div class="small mono">{{ g.listingCode }}</div></td>
                <td class="mono small">{{ g.customerId }}</td>
                <td class="mono small">{{ g.instanceId || 'toutes' }}</td>
                <td class="mono small">{{ g.planId || '—' }}</td>
                <td>
                  <span [class]="g.status === 'ACTIVE' ? 'badge ok' : 'badge danger'">{{ g.status }}</span>
                  @if (g.revokedReason) {
                    <div class="small">{{ g.revokedReason }}</div>
                  }
                </td>
                <td class="small">{{ fmtDateTime(g.grantedAt) }}</td>
                <td class="small">{{ fmtDateTime(g.expiresAt) }}</td>
                <td class="actions">
                  @if (g.status === 'ACTIVE') {
                    <button class="btn danger small" type="button" (click)="pickAction('grant-revoke', g.id, g.listingName)">Révoquer</button>
                  }
                </td>
              </tr>
            } @empty {
              <tr><td colspan="8" class="small">Aucun droit accordé.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </section>
  `,
  styles: `
    .hash { overflow-wrap: anywhere; }
    .doc { max-width: 32rem; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 0.75rem; margin: 0.35rem 0 0; }
    .span2 { grid-column: span 2; }
  `,
})
export class MarketplacePage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly categories = CATEGORIES;
  readonly kinds = KINDS;
  readonly fmtDateTime = fmtDateTime;

  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly publishers = signal<MarketplacePublisher[]>([]);
  readonly listings = signal<MarketplaceListing[]>([]);
  readonly versions = signal<MarketplaceVersionItem[]>([]);
  readonly grants = signal<MarketplaceGrant[]>([]);
  readonly catalog = signal<MarketplaceCatalogItem[]>([]);
  readonly selectedListing = signal<MarketplaceListing | null>(null);
  readonly publisherForm = signal<PublisherForm>({ ...EMPTY_PUBLISHER });
  readonly listingForm = signal<ListingForm>({ ...EMPTY_LISTING });
  readonly versionForm = signal<VersionForm>({ ...EMPTY_VERSION });
  readonly grantForm = signal<GrantForm>({ ...EMPTY_GRANT });
  readonly actionTarget = signal<ActionTarget | null>(null);
  readonly actionForm = signal<{ reason: string; stepUp: string; note: string; outcome: string }>({
    reason: '',
    stepUp: '',
    note: '',
    outcome: 'PASSED',
  });

  constructor() {
    this.reload();
  }

  activePublishers(): MarketplacePublisher[] {
    return this.publishers().filter((p) => p.status === 'ACTIVE');
  }

  grantableListings(): MarketplaceListing[] {
    return this.listings().filter((l) => l.status === 'PUBLISHED');
  }

  reload(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.listMarketplacePublishers().subscribe({
      next: (page) => this.publishers.set(page.items),
      error: (err) => this.fail(err),
    });
    this.api.listMarketplaceListings().subscribe({
      next: (page) => this.listings.set(page.items),
      error: (err) => this.fail(err),
    });
    this.api.listMarketplaceGrants().subscribe({
      next: (page) => this.grants.set(page.items),
      error: (err) => this.fail(err),
    });
    this.api.listMarketplaceCatalog().subscribe({
      next: (page) => {
        this.catalog.set(page.items);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  patchPublisher(field: keyof PublisherForm, value: string): void {
    this.publisherForm.update((f) => ({ ...f, [field]: value }));
  }

  patchListing(field: keyof ListingForm, value: string): void {
    this.listingForm.update((f) => ({ ...f, [field]: value }));
  }

  patchVersion(field: keyof VersionForm, value: string): void {
    this.versionForm.update((f) => ({ ...f, [field]: value }));
  }

  patchGrant(field: keyof GrantForm, value: string): void {
    this.grantForm.update((f) => ({ ...f, [field]: value }));
  }

  patchAction(field: 'reason' | 'stepUp' | 'note' | 'outcome', value: string): void {
    this.actionForm.update((f) => ({ ...f, [field]: value }));
  }

  actionTitle(kind: ActionKind): string {
    switch (kind) {
      case 'publisher-suspend':
        return 'Suspendre l’éditeur';
      case 'publisher-activate':
        return 'Réactiver l’éditeur';
      case 'listing-withdraw':
        return 'Retirer la fiche du catalogue';
      case 'version-review':
        return 'Revue de sécurité de la version';
      case 'version-certify':
        return 'Décision de certification';
      case 'version-publish':
        return 'Publier la version (manifeste signé)';
      case 'version-withdraw':
        return 'Retirer la version publiée';
      case 'grant-revoke':
        return 'Révoquer le droit commercial';
    }
  }

  selectListing(listing: MarketplaceListing): void {
    this.selectedListing.set(listing);
    this.versionForm.set({ ...EMPTY_VERSION });
    this.loadVersions(listing.id);
  }

  loadVersions(listingId: string): void {
    this.api.listMarketplaceVersions(listingId).subscribe({
      next: (items) => this.versions.set(items),
      error: (err) => this.fail(err),
    });
  }

  private stepUpValid(stepUp: string): boolean {
    return /^\d{6}$/.test(stepUp.trim());
  }

  private validCommon(reason: string, stepUp: string): boolean {
    if (reason.trim().length < 8 || !this.stepUpValid(stepUp)) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return false;
    }
    return true;
  }

  private done(message: string): void {
    this.busy.set(false);
    this.info.set(message);
    this.reload();
  }

  createPublisher(): void {
    if (this.busy()) {
      return;
    }
    const f = this.publisherForm();
    if (!f.code.trim() || !f.name.trim() || !this.validCommon(f.reason, f.stepUp)) {
      if (f.code.trim() && f.name.trim()) {
        return;
      }
      this.error.set('Renseignez le code, le nom, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createMarketplacePublisher(
        {
          code: f.code.trim().toLowerCase(),
          name: f.name.trim(),
          kind: f.kind,
          contactEmail: f.contactEmail.trim() || null,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (p) => {
          this.publisherForm.set({ ...EMPTY_PUBLISHER });
          this.done('Éditeur « ' + p.name + ' » créé.');
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  createListing(): void {
    if (this.busy()) {
      return;
    }
    const f = this.listingForm();
    if (!f.publisherId || !f.code.trim() || !f.name.trim() || !f.summary.trim()) {
      this.error.set('Choisissez un éditeur et renseignez le code, le nom et le résumé.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createMarketplaceListing(
        {
          publisherId: f.publisherId,
          code: f.code.trim().toLowerCase(),
          name: f.name.trim(),
          category: f.category,
          summary: f.summary.trim(),
          editionCode: f.editionCode.trim() || null,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (l) => {
          this.listingForm.set({ ...EMPTY_LISTING });
          this.done('Fiche « ' + l.name + ' » créée (DRAFT).');
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  addVersion(): void {
    const listing = this.selectedListing();
    if (!listing || this.busy()) {
      return;
    }
    const f = this.versionForm();
    if (
      !f.version.trim() ||
      !f.minAppVersion.trim() ||
      !f.artifactName.trim() ||
      !/^[0-9a-fA-F]{64}$/.test(f.artifactSha256.trim())
    ) {
      this.error.set('Renseignez la version, la version applicative minimale, l’artefact et une empreinte SHA-256 de 64 caractères hexadécimaux.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    const size = f.artifactSizeBytes.trim();
    const sizeBytes = size === '' ? null : Number(size);
    if (sizeBytes !== null && (!Number.isFinite(sizeBytes) || sizeBytes < 0)) {
      this.error.set('La taille de l’artefact doit être un entier positif ou nul.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .addMarketplaceVersion(
        listing.id,
        {
          version: f.version.trim(),
          minAppVersion: f.minAppVersion.trim(),
          maxAppVersion: f.maxAppVersion.trim() || null,
          artifactName: f.artifactName.trim(),
          artifactSha256: f.artifactSha256.trim().toLowerCase(),
          artifactSizeBytes: sizeBytes,
          releaseNotes: f.releaseNotes.trim() || null,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (v) => {
          this.versionForm.set({ ...EMPTY_VERSION });
          this.busy.set(false);
          this.info.set('Version ' + v.version + ' ajoutée en brouillon.');
          this.loadVersions(listing.id);
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  createGrant(): void {
    if (this.busy()) {
      return;
    }
    const f = this.grantForm();
    if (!f.listingId || !/^[0-9a-fA-F-]{36}$/.test(f.customerId.trim())) {
      this.error.set('Choisissez une fiche publiée et renseignez l’identifiant UUID du client.');
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createMarketplaceGrant(
        {
          listingId: f.listingId,
          customerId: f.customerId.trim(),
          instanceId: f.instanceId.trim() || null,
          planId: f.planId.trim() || null,
          expiresAt: f.expiresAt.trim() || null,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        newIdempotencyKey(),
      )
      .subscribe({
        next: (g) => {
          this.grantForm.set({ ...EMPTY_GRANT });
          this.done('Droit accordé pour « ' + g.listingName + ' ».');
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickAction(kind: ActionKind, id: string, label: string): void {
    this.actionTarget.set({ kind, id, label });
    this.actionForm.set({
      reason: '',
      stepUp: '',
      note: '',
      outcome: kind === 'version-certify' ? 'CERTIFIED' : 'PASSED',
    });
    this.error.set('');
  }

  submitAction(): void {
    const target = this.actionTarget();
    const f = this.actionForm();
    if (!target || this.busy()) {
      return;
    }
    if (!this.validCommon(f.reason, f.stepUp)) {
      return;
    }
    const reason = f.reason.trim();
    const stepUp = f.stepUp.trim();
    const key = newIdempotencyKey();
    const needsNote = target.kind === 'version-review' || target.kind === 'version-certify';
    if (needsNote && f.note.trim().length < 8) {
      this.error.set('La note doit contenir au moins 8 caractères.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const finish = (message: string) => {
      this.actionTarget.set(null);
      this.busy.set(false);
      const listing = this.selectedListing();
      if (listing && message.indexOf('version') !== -1) {
        this.loadVersions(listing.id);
      }
      if (listing && target.id === listing.id) {
        this.selectedListing.set(null);
      }
      this.done(message);
    };
    const failAction = (err: unknown) => {
      this.busy.set(false);
      this.fail(err);
    };
    const note = f.note.trim();
    switch (target.kind) {
      case 'publisher-suspend':
        this.api.suspendMarketplacePublisher(target.id, reason, stepUp, key).subscribe({
          next: (p) => finish('Éditeur « ' + p.name + ' » suspendu.'),
          error: failAction,
        });
        return;
      case 'publisher-activate':
        this.api.activateMarketplacePublisher(target.id, reason, stepUp, key).subscribe({
          next: (p) => finish('Éditeur « ' + p.name + ' » réactivé.'),
          error: failAction,
        });
        return;
      case 'listing-withdraw':
        this.api.withdrawMarketplaceListing(target.id, reason, stepUp, key).subscribe({
          next: (l) => finish('Fiche « ' + l.name + ' » retirée du catalogue.'),
          error: failAction,
        });
        return;
      case 'version-review':
        this.api.reviewMarketplaceVersion(target.id, f.outcome, note, reason, stepUp, key).subscribe({
          next: (v) => finish('Revue de sécurité ' + v.securityReviewStatus + ' pour la version ' + v.version + '.'),
          error: failAction,
        });
        return;
      case 'version-certify':
        this.api.certifyMarketplaceVersion(target.id, f.outcome, note, reason, stepUp, key).subscribe({
          next: (v) => finish('Certification ' + v.certificationStatus + ' pour la version ' + v.version + '.'),
          error: failAction,
        });
        return;
      case 'version-publish':
        this.api.publishMarketplaceVersion(target.id, reason, stepUp, key).subscribe({
          next: (v) => finish('Version ' + v.version + ' publiée et signée (' + v.keyId + ').'),
          error: failAction,
        });
        return;
      case 'version-withdraw':
        this.api.withdrawMarketplaceVersion(target.id, reason, stepUp, key).subscribe({
          next: (v) => finish('Version ' + v.version + ' retirée.'),
          error: failAction,
        });
        return;
      case 'grant-revoke':
        this.api.revokeMarketplaceGrant(target.id, reason, stepUp, key).subscribe({
          next: (g) => finish('Droit révoqué pour « ' + g.listingName + ' ».'),
          error: failAction,
        });
        return;
    }
  }

  private fail(err: unknown): void {
    if (isUnauthorized(err)) {
      this.auth.clear();
      void this.router.navigateByUrl('/login');
      return;
    }
    this.error.set(problemMessage(err));
  }
}
