import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import {
  AgentCertificateView,
  BootstrapDiagnostics,
  ControlApi,
  Customer,
  Edition,
  InstallationTelemetry,
  InstanceRegistryView,
  InstanceTelemetryView,
  InstanceView,
  IssuedTokenView,
  RuntimeClientPolicy,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import {
  bootstrapTone,
  componentTone,
  fmtDate,
  fmtDateTime,
  freshnessTone,
  installationTone,
  instanceTone,
  isUnauthorized,
  lifecycleTone,
  shortId,
  syncAgeLabel,
  tokenTone,
} from '../core/ui';

interface CreateForm {
  customerId: string;
  tenantId: string;
  name: string;
  editionCode: string;
  environment: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

interface RotateKeyForm {
  publicKey: string;
  reason: string;
  stepUp: string;
}

const EMPTY_CREATE: CreateForm = {
  customerId: '',
  tenantId: '',
  name: '',
  editionCode: '',
  environment: 'production',
  reason: '',
  stepUp: '',
};
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };
const EMPTY_ROTATE_KEY: RotateKeyForm = { publicKey: '', reason: '', stepUp: '' };

@Component({
  selector: 'cc-instances-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink],
  template: `
    <section class="ops-head">
      <div>
        <h1>Instances</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — instances supervisées, installations et jetons d’enrôlement.
        </p>
      </div>
      <div class="ops-actions">
        <button class="btn ghost" type="button" (click)="exportReport()" [disabled]="exporting()">
          {{ exporting() ? 'Export…' : 'Exporter CSV' }}
        </button>
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    @if (info()) {
      <p class="alert success">{{ info() }}</p>
    }
    @if (clientPolicyError()) {
      <p class="alert error" role="alert">{{ clientPolicyError() }}</p>
    }

    @if (clientPolicy(); as policy) {
      <section class="card">
        <h2>Client runtime — protection de clé</h2>
        <p class="hint">
          Chaque installation conserve sa clé privée dans le coffre OS/TPM. Aucun repli vers un fichier
          en clair n’est autorisé ; le cache reste atomique et sans secret.
        </p>
        <div class="chips">
          <span class="badge">{{ policy.keyProtection.requirement }}</span>
          <span class="badge">repli logiciel : {{ policy.keyProtection.softwareFallbackAllowed ? 'autorisé' : 'refusé' }}</span>
          <span class="badge">cache atomique {{ policy.cache.fileMode }}</span>
          <span class="badge">jeton à usage unique</span>
        </div>
        <p class="hint">
          Fournisseurs acceptés : {{ policy.keyProtection.acceptedProviders.join(' · ') }}.
          Le client de référence se lance avec <span class="mono">tools/runtime-client/cc-runtime-client.mjs</span>
          et le jeton d’enrôlement fourni par variable d’environnement ou fichier, jamais en clair dans l’état.
        </p>
      </section>
    }

    <section class="card">
      <h2>Nouvelle instance</h2>
      <p class="hint">
        L’édition choisie est fixée à la création et reportée dans chaque licence signée. Opération L1 :
        motif et code TOTP requis.
      </p>
      <form class="ops-form" (ngSubmit)="create()">
        <div class="field">
          <label for="in-customer">Client *</label>
          <select
            id="in-customer"
            name="customerId"
            required
            [ngModel]="createForm().customerId"
            (ngModelChange)="selectCustomer($event)"
          >
            <option value="">— Choisir —</option>
            @for (c of customers(); track c.id) {
              <option [value]="c.id">{{ c.name }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="in-tenant">Tenant</label>
          <select
            id="in-tenant"
            name="tenantId"
            [ngModel]="createForm().tenantId"
            (ngModelChange)="patchCreate('tenantId', $event)"
          >
            <option value="">— Aucun —</option>
            @for (t of selectedCustomerTenants(); track t.id) {
              <option [value]="t.id">{{ t.name }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="in-name">Nom *</label>
          <input
            id="in-name"
            name="name"
            maxlength="120"
            required
            [ngModel]="createForm().name"
            (ngModelChange)="patchCreate('name', $event)"
          />
        </div>
        <div class="field">
          <label for="in-edition">Édition AUTHORITY *</label>
          <select
            id="in-edition"
            name="editionCode"
            required
            [ngModel]="createForm().editionCode"
            (ngModelChange)="patchCreate('editionCode', $event)"
          >
            <option value="">— Choisir —</option>
            @for (e of editions.active(); track e.code) {
              <option [value]="e.code">{{ e.label }} ({{ e.code }})</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="in-env">Environnement</label>
          <input
            id="in-env"
            name="environment"
            maxlength="40"
            [ngModel]="createForm().environment"
            (ngModelChange)="patchCreate('environment', $event)"
          />
        </div>
        <div class="field">
          <label for="in-reason">Motif * (8 caractères min.)</label>
          <input
            id="in-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="createForm().reason"
            (ngModelChange)="patchCreate('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="in-stepup">Code TOTP *</label>
          <input
            id="in-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="createForm().stepUp"
            (ngModelChange)="patchCreate('stepUp', $event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">
            {{ busy() ? 'Création…' : 'Créer l’instance' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Instances ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">
          {{ loading() ? 'Chargement…' : 'Aucune instance pour ce périmètre.' }}
        </p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Nom</th>
                <th>Client</th>
                <th>Édition</th>
                <th>Environnement</th>
                <th>Statut</th>
                <th>Installations</th>
                <th>Créée le</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (i of items(); track i.id) {
                <tr [class.selected]="detail()?.id === i.id">
                  <td>
                    <strong>{{ i.name }}</strong>
                    <div class="mono muted small">{{ shortId(i.id) }}</div>
                  </td>
                  <td>{{ customerName(i.customerId) }}</td>
                  <td>
                    <span class="badge edition">{{ editions.label(i.editionCode) }}</span>
                  </td>
                  <td>{{ i.environment }}</td>
                  <td>
                    <span [class]="badgeClass(instanceTone(i.status))">{{ i.status }}</span>
                  </td>
                  <td>
                    {{ activeInstallations(i) }} active(s) / {{ i.installations.length }}
                  </td>
                  <td>{{ fmtDate(i.createdAt) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="open(i.id)">Ouvrir</button>
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        @if (nextCursor()) {
          <div class="ops-actions">
            <button class="btn ghost small" type="button" (click)="loadMore()" [disabled]="loading()">
              Charger plus
            </button>
          </div>
        }
      }
    </section>

    @if (detail(); as d) {
      <section class="card">
        <div class="ops-head">
          <div>
            <h2>{{ d.name }}</h2>
            <p class="hint">
              Instance <span class="mono">{{ d.id }}</span>
            </p>
          </div>
          <div class="ops-actions">
            <a class="btn ghost small" [routerLink]="['/commands']" [queryParams]="{ instanceId: d.id }">
              Commandes
            </a>
            <a class="btn ghost small" [routerLink]="['/registry']" [queryParams]="{ instanceId: d.id }">
              Registre
            </a>
            <button class="btn ghost small" type="button" (click)="close()">Fermer</button>
          </div>
        </div>

        <dl class="detail-grid">
          <div>
            <dt>Édition</dt>
            <dd><span class="badge edition">{{ editions.label(d.editionCode) }}</span></dd>
          </div>
          <div>
            <dt>Statut</dt>
            <dd><span [class]="badgeClass(instanceTone(d.status))">{{ d.status }}</span></dd>
          </div>
          <div>
            <dt>Client</dt>
            <dd>{{ customerName(d.customerId) }}</dd>
          </div>
          <div>
            <dt>Environnement</dt>
            <dd>{{ d.environment }}</dd>
          </div>
          <div>
            <dt>Créée le</dt>
            <dd>{{ fmtDateTime(d.createdAt) }}</dd>
          </div>
          <div>
            <dt>Mise à jour</dt>
            <dd>{{ fmtDateTime(d.updatedAt) }}</dd>
          </div>
        </dl>

        <div class="ops-actions">
          @if (d.status === 'ACTIVE') {
            <button class="btn danger small" type="button" (click)="pickStatus('DISABLE')">
              Désactiver l’instance
            </button>
          } @else if (d.status === 'DISABLED') {
            <button class="btn small" type="button" (click)="pickStatus('ENABLE')">Réactiver l’instance</button>
          } @else if (d.status === 'PENDING') {
            <span class="hint">
              En attente d’enrôlement : l’instance devient ACTIVE au premier heartbeat de l’agent.
            </span>
          }
        </div>
        @if (statusAction(); as act) {
          <form class="ops-form" (ngSubmit)="submitStatus()">
            <div class="field">
              <label>{{ act === 'DISABLE' ? 'Désactivation' : 'Réactivation' }} de l’instance</label>
              <span class="hint">
                Opération L2 : motif et code TOTP requis. Une instance révoquée ne peut plus changer
                de statut.
              </span>
            </div>
            <div class="field">
              <label for="ins-st-reason">Motif * (8 caractères min.)</label>
              <input
                id="ins-st-reason"
                name="statusReason"
                maxlength="500"
                required
                [ngModel]="statusForm().reason"
                (ngModelChange)="patchStatus('reason', $event)"
              />
            </div>
            <div class="field">
              <label for="ins-st-stepup">Code TOTP *</label>
              <input
                id="ins-st-stepup"
                name="statusStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="statusForm().stepUp"
                (ngModelChange)="patchStatus('stepUp', $event)"
              />
            </div>
            <div class="form-actions">
              <button [class]="act === 'DISABLE' ? 'btn danger' : 'btn'" type="submit" [disabled]="busy()">
                {{ act === 'DISABLE' ? 'Confirmer la désactivation' : 'Confirmer la réactivation' }}
              </button>
              <button class="btn ghost" type="button" (click)="statusAction.set(null)">Annuler</button>
            </div>
          </form>
        }

        <h3>Jeton d’enrôlement</h3>
        @if (issuedToken(); as t) {
          <div class="token-box">
            <div>
              <div class="small" style="opacity: 0.75">
                Jeton affiché une seule fois — expire le {{ fmtDateTime(t.expiresAt) }}
              </div>
              <div class="token-value">{{ t.token }}</div>
            </div>
            <div class="ops-actions">
              <button class="btn small" type="button" (click)="copyToken(t.token)">Copier</button>
              <button class="btn small" type="button" (click)="issuedToken.set(null)">J’ai noté</button>
            </div>
          </div>
        }
        <form class="ops-form" (ngSubmit)="issueToken()">
          <div class="field">
            <label for="tok-reason">Motif du jeton *</label>
            <input
              id="tok-reason"
              name="tokenReason"
              maxlength="500"
              required
              [ngModel]="tokenForm().reason"
              (ngModelChange)="patchToken('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="tok-stepup">Code TOTP *</label>
            <input
              id="tok-stepup"
              name="tokenStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="tokenForm().stepUp"
              (ngModelChange)="patchToken('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="busy()">Émettre un jeton</button>
          </div>
        </form>

        <h3>Jetons ({{ d.enrollmentTokens.length }})</h3>
        @if (d.enrollmentTokens.length === 0) {
          <p class="empty">Aucun jeton émis pour cette instance.</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Jeton</th>
                  <th>Statut</th>
                  <th>Expire le</th>
                  <th>Créé le</th>
                  <th></th>
                </tr>
              </thead>
              <tbody>
                @for (t of d.enrollmentTokens; track t.id) {
                  <tr>
                    <td class="mono">{{ shortId(t.id) }}</td>
                    <td>
                      <span [class]="badgeClass(tokenTone(t.status))">{{ t.status }}</span>
                    </td>
                    <td>{{ fmtDateTime(t.expiresAt) }}</td>
                    <td>{{ fmtDateTime(t.createdAt) }}</td>
                    <td class="actions">
                      @if (t.status === 'ACTIVE') {
                        <button
                          class="btn danger small"
                          type="button"
                          (click)="pickToken(t.id)"
                          [disabled]="tokenTarget() === t.id"
                        >
                          Révoquer
                        </button>
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
        @if (tokenTarget()) {
          <form class="ops-form" (ngSubmit)="revokeToken()">
            <div class="field">
              <label>Révocation du jeton {{ shortId(tokenTarget()) }}</label>
              <span class="hint">Le jeton devient inutilisable immédiatement (opération L2).</span>
            </div>
            <div class="field">
              <label for="tokr-reason">Motif *</label>
              <input
                id="tokr-reason"
                name="tokenRevokeReason"
                maxlength="500"
                required
                [ngModel]="tokenRevoke().reason"
                (ngModelChange)="patchTokenRevoke('reason', $event)"
              />
            </div>
            <div class="field">
              <label for="tokr-stepup">Code TOTP *</label>
              <input
                id="tokr-stepup"
                name="tokenRevokeStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="tokenRevoke().stepUp"
                (ngModelChange)="patchTokenRevoke('stepUp', $event)"
              />
            </div>
            <div class="form-actions">
              <button class="btn danger" type="submit" [disabled]="busy()">Confirmer la révocation</button>
              <button class="btn ghost" type="button" (click)="tokenTarget.set(null)">Annuler</button>
            </div>
          </form>
        }

        <h3>Installations ({{ d.installations.length }})</h3>
        @if (d.installations.length === 0) {
          <p class="empty">Aucune installation enrôlée. Émettez un jeton puis lancez l’agent.</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Installation</th>
                  <th>Version / Plateforme</th>
                  <th>Santé</th>
                  <th>Dernier contact</th>
                  <th>Statut</th>
                  <th></th>
                </tr>
              </thead>
              <tbody>
                @for (inst of d.installations; track inst.id) {
                  <tr>
                    <td>
                      <strong>{{ inst.hostname || '—' }}</strong>
                      <div class="mono muted small">{{ shortId(inst.id) }}</div>
                      <div class="mono muted small" [attr.title]="inst.keyFingerprint">clé {{ inst.keyFingerprint.slice(0, 16) }}…</div>
                    </td>
                    <td>{{ inst.appVersion }} · {{ inst.platform }}</td>
                    <td>{{ inst.lastHealth || '—' }}</td>
                    <td>{{ fmtDateTime(inst.lastSeenAt) }}</td>
                    <td>
                      <span [class]="badgeClass(installationTone(inst.status))">{{ inst.status }}</span>
                      @if (diagnostics(); as diag) {
                        @if (diag.installation.id === inst.id) {
                          <div class="diag-state">
                            <span [class]="badgeClass(bootstrapTone(diag.state))">{{ diag.state }}</span>
                          </div>
                        }
                      }
                    </td>
                    <td class="actions">
                      <button
                        class="btn ghost small"
                        type="button"
                        (click)="loadDiagnostics(inst.id)"
                        [disabled]="diagnosticsLoading() === inst.id"
                      >
                        {{ diagnosticsLoading() === inst.id ? 'Chargement…' : 'Diagnostic' }}
                      </button>
                      @if (inst.status === 'ACTIVE') {
                        <button
                          class="btn ghost small"
                          type="button"
                          (click)="pickInstallationRotate(inst.id)"
                          [disabled]="installationRotateTarget() === inst.id"
                        >
                          Rotation clé
                        </button>
                        <button
                          class="btn danger small"
                          type="button"
                          (click)="pickInstallation(inst.id)"
                          [disabled]="installationTarget() === inst.id"
                        >
                          Révoquer
                        </button>
                      }
                      <button
                        class="btn ghost small"
                        type="button"
                        (click)="loadCertificates(inst.id)"
                        [disabled]="certificatesLoading()"
                      >
                        Certificats
                      </button>
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
        @if (installationTarget()) {
          <form class="ops-form" (ngSubmit)="revokeInstallation()">
            <div class="field">
              <label>Révocation de l’installation {{ shortId(installationTarget()) }}</label>
              <span class="hint">
                Si c’est la dernière installation active, l’instance passe à REVOKED (opération L2,
                idempotente).
              </span>
            </div>
            <div class="field">
              <label for="insr-reason">Motif *</label>
              <input
                id="insr-reason"
                name="installationRevokeReason"
                maxlength="500"
                required
                [ngModel]="installationRevoke().reason"
                (ngModelChange)="patchInstallationRevoke('reason', $event)"
              />
            </div>
            <div class="field">
              <label for="insr-stepup">Code TOTP *</label>
              <input
                id="insr-stepup"
                name="installationRevokeStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="installationRevoke().stepUp"
                (ngModelChange)="patchInstallationRevoke('stepUp', $event)"
              />
            </div>
            <div class="form-actions">
              <button class="btn danger" type="submit" [disabled]="busy()">Confirmer la révocation</button>
              <button class="btn ghost" type="button" (click)="installationTarget.set(null)">Annuler</button>
            </div>
          </form>
        }
        @if (installationRotateTarget()) {
          <form class="ops-form" (ngSubmit)="rotateInstallationKey()">
            <div class="field">
              <label>Rotation de clé de l’installation {{ shortId(installationRotateTarget()) }}</label>
              <span class="hint">
                Remplace la clé publique Ed25519 SPKI (base64) ; l’ancienne clé est refusée dès la rotation
                (opération L2, idempotente).
              </span>
            </div>
            <div class="field">
              <label for="insrk-public">Nouvelle clé publique SPKI (base64) *</label>
              <textarea
                id="insrk-public"
                name="installationRotatePublicKey"
                rows="3"
                maxlength="512"
                required
                [ngModel]="installationRotate().publicKey"
                (ngModelChange)="patchInstallationRotate('publicKey', $event)"
              ></textarea>
            </div>
            <div class="field">
              <label for="insrk-reason">Motif *</label>
              <input
                id="insrk-reason"
                name="installationRotateReason"
                maxlength="500"
                required
                [ngModel]="installationRotate().reason"
                (ngModelChange)="patchInstallationRotate('reason', $event)"
              />
            </div>
            <div class="field">
              <label for="insrk-stepup">Code TOTP *</label>
              <input
                id="insrk-stepup"
                name="installationRotateStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="installationRotate().stepUp"
                (ngModelChange)="patchInstallationRotate('stepUp', $event)"
              />
            </div>
            <div class="form-actions">
              <button class="btn" type="submit" [disabled]="busy()">Confirmer la rotation</button>
              <button class="btn ghost" type="button" (click)="installationRotateTarget.set(null)">Annuler</button>
            </div>
          </form>
        }

        @if (certificatesInstallation(); as certInstallation) {
          <div class="diag-panel">
            <div class="ops-head">
              <div>
                <h3>Certificats mTLS — {{ hostnameOf(certInstallation) }}</h3>
                <p class="hint">
                  Certificats X.509 émis par la CA du Control Center pour cette installation. La rotation
                  révoque l’ancien certificat ; la révocation opérateur est immédiate sur le connecteur mTLS.
                </p>
              </div>
              <div class="ops-actions">
                <button
                  class="btn ghost small"
                  type="button"
                  (click)="loadCertificates(certInstallation)"
                  [disabled]="certificatesLoading()"
                >
                  Actualiser
                </button>
                <button class="btn ghost small" type="button" (click)="closeCertificates()">Fermer</button>
              </div>
            </div>
            @if (certificatesLoading()) {
              <p class="empty">Chargement…</p>
            } @else if (certificates().length === 0) {
              <p class="empty">
                Aucun certificat. L’agent demande son certificat après enrôlement
                (<span class="mono">POST /control/v1/installations/current/agent-certificate</span>).
              </p>
            } @else {
              <div class="table-wrap">
                <table class="ops-table">
                  <thead>
                    <tr>
                      <th>Série</th>
                      <th>Empreinte</th>
                      <th>Émis</th>
                      <th>Expire</th>
                      <th>Statut</th>
                      <th></th>
                    </tr>
                  </thead>
                  <tbody>
                    @for (cert of certificates(); track cert.id) {
                      <tr>
                        <td><span class="mono">{{ cert.serialNumber }}</span></td>
                        <td class="mono muted small" [attr.title]="cert.fingerprintSha256">
                          {{ cert.fingerprintSha256.slice(0, 16) }}…
                        </td>
                        <td>{{ fmtDateTime(cert.issuedAt) }}</td>
                        <td>{{ fmtDateTime(cert.expiresAt) }}</td>
                        <td>
                          <span [class]="badgeClass(installationTone(cert.status))">{{ cert.status }}</span>
                          @if (cert.revocationReason) {
                            <div class="muted small">{{ cert.revocationReason }}</div>
                          }
                        </td>
                        <td class="actions">
                          @if (cert.status === 'ACTIVE') {
                            <button
                              class="btn danger small"
                              type="button"
                              (click)="pickCertificate(cert.id)"
                              [disabled]="certificateTarget() === cert.id"
                            >
                              Révoquer
                            </button>
                          }
                        </td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            }
            @if (certificateTarget()) {
              <form class="ops-form" (ngSubmit)="revokeCertificate()">
                <div class="field">
                  <label>Révocation du certificat {{ shortId(certificateTarget()) }}</label>
                  <span class="hint">
                    Opération L2 idempotente : le certificat est refusé dès la révocation, à la requête
                    suivante sur le connecteur mTLS.
                  </span>
                </div>
                <div class="field">
                  <label for="cert-reason">Motif *</label>
                  <input
                    id="cert-reason"
                    name="certificateRevokeReason"
                    maxlength="500"
                    required
                    [ngModel]="certificateRevoke().reason"
                    (ngModelChange)="patchCertificateRevoke('reason', $event)"
                  />
                </div>
                <div class="field">
                  <label for="cert-stepup">Code TOTP *</label>
                  <input
                    id="cert-stepup"
                    name="certificateRevokeStepUp"
                    inputmode="numeric"
                    maxlength="6"
                    autocomplete="one-time-code"
                    required
                    [ngModel]="certificateRevoke().stepUp"
                    (ngModelChange)="patchCertificateRevoke('stepUp', $event)"
                  />
                </div>
                <div class="form-actions">
                  <button class="btn danger" type="submit" [disabled]="busy()">Confirmer la révocation</button>
                  <button class="btn ghost" type="button" (click)="certificateTarget.set(null)">Annuler</button>
                </div>
              </form>
            }
          </div>
        }

        @if (diagnostics(); as diag) {
          <div class="diag-panel">
            <div class="ops-head">
              <div>
                <h3>Diagnostic de démarrage — {{ diag.installation.hostname || shortId(diag.installation.id) }}</h3>
                <p class="hint">
                  Lecture seule dérivée du journal d’audit ; aucun événement n’est écrit. Fraîcheur exigée :
                  {{ diag.staleAfterSeconds }} s après le dernier pull réussi.
                </p>
              </div>
              <div class="ops-actions">
                <span [class]="badgeClass(bootstrapTone(diag.state))">{{ diag.state }}</span>
                <button
                  class="btn ghost small"
                  type="button"
                  (click)="loadDiagnostics(diag.installation.id)"
                  [disabled]="diagnosticsLoading() === diag.installation.id"
                >
                  Actualiser
                </button>
                <button class="btn ghost small" type="button" (click)="clearDiagnostics()">Fermer</button>
              </div>
            </div>
            <div class="table-wrap">
              <table class="ops-table">
                <tbody>
                  <tr>
                    <th>Instance</th>
                    <td>
                      {{ diag.installation.instanceName }} · {{ diag.installation.edition }} ·
                      {{ diag.installation.environment }}
                    </td>
                  </tr>
                  <tr>
                    <th>Installation</th>
                    <td>
                      <span class="mono">{{ shortId(diag.installation.id) }}</span>
                      <span [class]="badgeClass(installationTone(diag.installation.status))">
                        {{ diag.installation.status }}
                      </span>
                      <div class="small muted">
                        clé {{ diag.installation.keyFingerprint.slice(0, 16) }}… · enrôlée
                        {{ fmtDateTime(diag.installation.enrolledAt) }} · dernier contact
                        {{ fmtDateTime(diag.installation.lastSeenAt) }}
                      </div>
                    </td>
                  </tr>
                  <tr>
                    <th>Dernier pull réussi</th>
                    <td>
                      @if (diag.lastPull; as pull) {
                        <div>
                          {{ fmtDateTime(pull.occurredAt) }}
                          <span class="badge">{{ pull.licenseState || '—' }} / {{ pull.entitlementState || '—' }}</span>
                        </div>
                        <div class="small muted">
                          édition {{ pull.edition || '—' }} · clé {{ pull.keyId || '—' }} · séquence
                          {{ pull.sequence }} · corrélation {{ shortId(pull.correlationId) }}
                        </div>
                      } @else {
                        <span class="muted">Aucun pull réussi.</span>
                      }
                    </td>
                  </tr>
                  <tr>
                    <th>Dernier refus</th>
                    <td>
                      @if (diag.lastRefusal; as refusal) {
                        <div>
                          {{ fmtDateTime(refusal.occurredAt) }}
                          <span class="badge danger">{{ refusal.action }}</span>
                        </div>
                        <div class="small muted">
                          raison {{ refusal.reason || '—' }} · séquence {{ refusal.sequence }} · corrélation
                          {{ shortId(refusal.correlationId) }}
                        </div>
                      } @else {
                        <span class="muted">Aucun refus journalisé.</span>
                      }
                    </td>
                  </tr>
                  <tr>
                    <th>Cache hors ligne</th>
                    <td>
                      @if (diag.offlineCacheUntil) {
                        <span [class]="badgeClass(diag.offlineCacheActive ? 'ok' : 'warn')">
                          {{ diag.offlineCacheActive ? 'ACTIF' : 'EXPIRÉ' }}
                        </span>
                        jusqu’au {{ fmtDateTime(diag.offlineCacheUntil) }}
                      } @else {
                        <span class="muted">—</span>
                      }
                    </td>
                  </tr>
                  <tr>
                    <th>Compteurs</th>
                    <td>
                      pulls {{ diag.counts.pulledTotal }} (24 h : {{ diag.counts.pulled24h }}) · refus
                      {{ diag.counts.refusedTotal }} (24 h : {{ diag.counts.refused24h }}) · rejets
                      d’authentification {{ diag.counts.authRejectedTotal }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <h3>Événements récents ({{ diag.recentEvents.length }})</h3>
            @if (diag.recentEvents.length === 0) {
              <p class="empty">Aucun événement de bootstrap.</p>
            } @else {
              <div class="table-wrap">
                <table class="ops-table">
                  <thead>
                    <tr>
                      <th>#</th>
                      <th>Horodatage</th>
                      <th>Action</th>
                      <th>Métadonnées</th>
                      <th>Corrélation</th>
                    </tr>
                  </thead>
                  <tbody>
                    @for (ev of diag.recentEvents; track ev.sequence) {
                      <tr>
                        <td class="mono">{{ ev.sequence }}</td>
                        <td>{{ fmtDateTime(ev.occurredAt) }}</td>
                        <td class="mono">{{ ev.action }}</td>
                        <td class="mono small">{{ eventMeta(ev.metadata) }}</td>
                        <td class="mono muted small">{{ shortId(ev.correlationId) }}</td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            }
          </div>
        }

        <h3>Télémétrie ({{ telemetry()?.installations?.length ?? 0 }})</h3>
        @if (telemetry(); as t) {
          @for (row of t.installations; track row.installationId) {
            @if (row.freshness === 'OFFLINE') {
              <p class="alert error" role="status">
                Hors ligne — {{ syncAgeLabel(row.lastContactAt) }}.
              </p>
            }
          }
          @if (t.installations.length === 0) {
            <p class="empty">Aucune installation enrôlée.</p>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Installation</th>
                    <th>Fraîcheur</th>
                    <th>Dernière synchro</th>
                    <th>Version / Santé</th>
                    <th>Composants</th>
                    <th>Métriques</th>
                  </tr>
                </thead>
                <tbody>
                  @for (row of t.installations; track row.installationId) {
                    <tr>
                      <td>
                        <strong>{{ hostnameOf(row.installationId) }}</strong>
                        <div class="mono muted small">{{ shortId(row.installationId) }}</div>
                      </td>
                      <td>
                        <span [class]="badgeClass(freshnessTone(row.freshness))">{{ row.freshness }}</span>
                        <div class="small muted">{{ syncAgeLabel(row.lastContactAt) }}</div>
                      </td>
                      <td>{{ fmtDateTime(row.lastContactAt) }}</td>
                      <td>
                        @if (row.telemetry; as snap) {
                          <div>{{ snap.appVersion }} · {{ snap.health }}</div>
                          <div class="small muted">collecté {{ fmtDateTime(snap.collectedAt) }}</div>
                        } @else {
                          <span class="muted">—</span>
                        }
                      </td>
                      <td>
                        @if (row.telemetry && row.telemetry.components.length > 0) {
                          <div class="chips">
                            @for (comp of row.telemetry.components; track comp.name) {
                              <span [class]="badgeClass(componentTone(comp.status))" [attr.title]="comp.message || ''">
                                {{ comp.name }} · {{ comp.status }}
                              </span>
                            }
                          </div>
                        } @else {
                          <span class="muted">—</span>
                        }
                      </td>
                      <td>
                        @if (row.telemetry && metricEntries(row).length > 0) {
                          <div class="chips">
                            @for (m of metricEntries(row); track m[0]) {
                              <span class="badge">{{ m[0] }} = {{ m[1] }}</span>
                            }
                          </div>
                        } @else {
                          <span class="muted">—</span>
                        }
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            <p class="hint">
              Fraîcheur dérivée du dernier contact (heartbeat ou télémétrie) : FRESH ≤ {{ t.staleAfterSeconds }} s,
              STALE ≤ {{ t.offlineAfterSeconds }} s, sinon OFFLINE.
            </p>
          }
        } @else {
          <p class="empty">{{ telemetryLoading() ? 'Chargement…' : 'Aucune télémétrie chargée.' }}</p>
        }

        <h3>Registre déclaré ({{ registry()?.installations?.length ?? 0 }})</h3>
        @if (registry(); as reg) {
          @if (reg.installations.length === 0) {
            <p class="empty">Aucune installation enrôlée.</p>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Installation</th>
                    <th>Déclaration</th>
                    <th>Composants déclarés</th>
                    <th>Collecté le</th>
                    <th>Reçu le</th>
                  </tr>
                </thead>
                <tbody>
                  @for (row of reg.installations; track row.installationId) {
                    <tr>
                      <td>
                        <strong>{{ hostnameOf(row.installationId) }}</strong>
                        <div class="mono muted small">{{ shortId(row.installationId) }}</div>
                      </td>
                      <td>
                        @if (row.declared) {
                          <span class="badge ok">DÉCLARÉ</span>
                        } @else {
                          <span class="muted">Jamais déclaré</span>
                        }
                      </td>
                      <td>
                        @if (row.components.length > 0) {
                          <div class="chips">
                            @for (comp of row.components; track comp.key) {
                              <span
                                [class]="badgeClass(lifecycleTone(comp.lifecycle))"
                                [attr.title]="comp.note || ''"
                              >
                                {{ comp.key }} · {{ comp.version }}{{ comp.lifecycle ? ' · ' + comp.lifecycle : '' }}
                              </span>
                            }
                          </div>
                        } @else {
                          <span class="muted">—</span>
                        }
                      </td>
                      <td>{{ fmtDateTime(row.collectedAt) }}</td>
                      <td>{{ fmtDateTime(row.receivedAt) }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        } @else {
          <p class="empty">{{ registryLoading() ? 'Chargement…' : 'Aucun registre chargé.' }}</p>
        }
      </section>
    }
  `,
})
export class InstancesPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly items = signal<InstanceView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly customers = signal<Customer[]>([]);
  readonly detail = signal<InstanceView | null>(null);
  readonly issuedToken = signal<IssuedTokenView | null>(null);
  readonly telemetry = signal<InstanceTelemetryView | null>(null);
  readonly telemetryLoading = signal(false);
  readonly registry = signal<InstanceRegistryView | null>(null);
  readonly registryLoading = signal(false);
  readonly diagnostics = signal<BootstrapDiagnostics | null>(null);
  readonly diagnosticsLoading = signal<string | null>(null);
  readonly clientPolicy = signal<RuntimeClientPolicy | null>(null);
  readonly clientPolicyError = signal('');
  readonly exporting = signal(false);

  readonly createForm = signal<CreateForm>({ ...EMPTY_CREATE });
  readonly tokenForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly tokenTarget = signal<string | null>(null);
  readonly tokenRevoke = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly installationTarget = signal<string | null>(null);
  readonly installationRevoke = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly installationRotateTarget = signal<string | null>(null);
  readonly installationRotate = signal<RotateKeyForm>({ ...EMPTY_ROTATE_KEY });
  readonly certificates = signal<AgentCertificateView[]>([]);
  readonly certificatesInstallation = signal<string | null>(null);
  readonly certificatesLoading = signal(false);
  readonly certificateTarget = signal<string | null>(null);
  readonly certificateRevoke = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly statusAction = signal<'DISABLE' | 'ENABLE' | null>(null);
  readonly statusForm = signal<SecureForm>({ ...EMPTY_SECURE });
  private installationKey = '';
  private installationRotateKeyValue = '';
  private certificateKey = '';

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));
  readonly selectedCustomerTenants = computed(
    () => this.customers().find((c) => c.id === this.createForm().customerId)?.tenants ?? [],
  );

  protected readonly fmtDate = fmtDate;
  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly instanceTone = instanceTone;
  protected readonly tokenTone = tokenTone;
  protected readonly installationTone = installationTone;
  protected readonly bootstrapTone = bootstrapTone;
  protected readonly freshnessTone = freshnessTone;
  protected readonly componentTone = componentTone;
  protected readonly lifecycleTone = lifecycleTone;
  protected readonly syncAgeLabel = syncAgeLabel;

  constructor() {
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.detail.set(null);
        this.issuedToken.set(null);
        this.clearDiagnostics();
        this.reload(selected);
      });
    });
    effect(() => {
      const selected = this.editions.selected();
      const active = this.editions.active();
      untracked(() => {
        const f = this.createForm();
        if (!f.editionCode || !active.some((e) => e.code === f.editionCode)) {
          const fallback = active.some((e) => e.code === selected) ? selected : (active[0]?.code ?? '');
          if (fallback !== f.editionCode) {
            this.createForm.set({ ...f, editionCode: fallback });
          }
        }
      });
    });
    this.loadCustomers();
    this.loadClientPolicy();
  }

  private loadClientPolicy(): void {
    this.api.runtimeClientPolicy().subscribe({
      next: (policy) => {
        this.clientPolicy.set(policy);
        this.clientPolicyError.set('');
      },
      error: (err) => {
        this.clientPolicyError.set(problemMessage(err));
      },
    });
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  customerName(id: string): string {
    return this.customers().find((c) => c.id === id)?.name ?? shortId(id);
  }

  activeInstallations(i: InstanceView): number {
    return i.installations.filter((x) => x.status === 'ACTIVE').length;
  }

  hostnameOf(installationId: string): string {
    const inst = this.detail()?.installations.find((x) => x.id === installationId);
    return inst?.hostname || shortId(installationId);
  }

  metricEntries(row: InstallationTelemetry): [string, number][] {
    return Object.entries(row.telemetry?.metrics ?? {});
  }

  patchCreate(field: keyof CreateForm, value: string): void {
    this.createForm.update((f) => ({ ...f, [field]: value }));
  }

  selectCustomer(customerId: string): void {
    this.createForm.update((f) => ({ ...f, customerId, tenantId: '' }));
  }

  patchToken(field: keyof SecureForm, value: string): void {
    this.tokenForm.update((f) => ({ ...f, [field]: value }));
  }

  patchTokenRevoke(field: keyof SecureForm, value: string): void {
    this.tokenRevoke.update((f) => ({ ...f, [field]: value }));
  }

  patchInstallationRevoke(field: keyof SecureForm, value: string): void {
    this.installationRevoke.update((f) => ({ ...f, [field]: value }));
  }

  patchInstallationRotate(field: keyof RotateKeyForm, value: string): void {
    this.installationRotate.update((f) => ({ ...f, [field]: value }));
  }

  patchStatus(field: keyof SecureForm, value: string): void {
    this.statusForm.update((f) => ({ ...f, [field]: value }));
  }

  pickStatus(action: 'DISABLE' | 'ENABLE'): void {
    this.statusAction.set(action);
    this.statusForm.set({ ...EMPTY_SECURE });
    this.error.set('');
    this.info.set('');
  }

  submitStatus(): void {
    const d = this.detail();
    const act = this.statusAction();
    const f = this.statusForm();
    if (!d || !act || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const status = act === 'DISABLE' ? 'DISABLED' : 'ACTIVE';
    this.api.updateInstanceStatus(d.id, { status, reason: f.reason.trim() }, f.stepUp.trim()).subscribe({
      next: (instance) => {
        this.busy.set(false);
        this.statusAction.set(null);
        this.statusForm.set({ ...EMPTY_SECURE });
        this.detail.set(instance);
        this.info.set(status === 'DISABLED' ? 'Instance désactivée.' : 'Instance réactivée.');
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  reload(edition: string | null = this.editions.selected() || null): void {
    this.loading.set(true);
    this.api.listInstances(edition, null, 100).subscribe({
      next: (page) => {
        this.items.set(page.items);
        this.nextCursor.set(page.nextCursor ?? null);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  loadMore(): void {
    const cursor = this.nextCursor();
    if (!cursor || this.loading()) {
      return;
    }
    this.loading.set(true);
    this.api.listInstances(this.editions.selected() || null, cursor, 100).subscribe({
      next: (page) => {
        this.items.update((rows) => [...rows, ...page.items]);
        this.nextCursor.set(page.nextCursor ?? null);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  private loadCustomers(): void {
    this.api.listCustomers(100).subscribe({
      next: (page) => this.customers.set(page.items),
      error: () => undefined,
    });
  }

  create(): void {
    if (this.busy()) {
      return;
    }
    const f = this.createForm();
    if (
      !f.customerId ||
      !f.name.trim() ||
      !f.editionCode ||
      f.reason.trim().length < 8 ||
      !/^\d{6}$/.test(f.stepUp.trim())
    ) {
      this.error.set('Renseignez le client, le nom, l’édition, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createInstance(
        {
          customerId: f.customerId,
          tenantId: f.tenantId || null,
          name: f.name.trim(),
          editionCode: f.editionCode,
          environment: f.environment.trim() || undefined,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
      )
      .subscribe({
        next: (instance) => {
          this.busy.set(false);
          this.createForm.set({
            ...EMPTY_CREATE,
            customerId: f.customerId,
            editionCode: f.editionCode,
          });
          this.info.set('Instance « ' + instance.name + ' » créée (' + instance.editionCode + ').');
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  open(id: string): void {
    this.error.set('');
    this.tokenTarget.set(null);
    this.installationTarget.set(null);
    this.statusAction.set(null);
    this.issuedToken.set(null);
    this.telemetry.set(null);
    this.registry.set(null);
    this.clearDiagnostics();
    this.api.getInstance(id).subscribe({
      next: (instance) => {
        this.detail.set(instance);
        this.loadTelemetry(id);
        this.loadRegistry(id);
      },
      error: (err) => this.fail(err),
    });
  }

  close(): void {
    this.detail.set(null);
    this.telemetry.set(null);
    this.registry.set(null);
    this.issuedToken.set(null);
    this.tokenTarget.set(null);
    this.installationTarget.set(null);
    this.statusAction.set(null);
    this.clearDiagnostics();
  }

  private refreshDetail(): void {
    const d = this.detail();
    if (!d) {
      return;
    }
    this.clearDiagnostics();
    this.api.getInstance(d.id).subscribe({
      next: (instance) => this.detail.set(instance),
      error: (err) => this.fail(err),
    });
    this.loadTelemetry(d.id);
    this.loadRegistry(d.id);
  }

  loadTelemetry(instanceId: string): void {
    this.telemetryLoading.set(true);
    this.api.getInstanceTelemetry(instanceId).subscribe({
      next: (view) => {
        this.telemetry.set(view);
        this.telemetryLoading.set(false);
      },
      error: (err) => {
        this.telemetryLoading.set(false);
        this.fail(err);
      },
    });
  }

  loadRegistry(instanceId: string): void {
    this.registryLoading.set(true);
    this.api.getInstanceRegistry(instanceId).subscribe({
      next: (view) => {
        this.registry.set(view);
        this.registryLoading.set(false);
      },
      error: (err) => {
        this.registryLoading.set(false);
        this.fail(err);
      },
    });
  }

  loadDiagnostics(installationId: string): void {
    this.diagnosticsLoading.set(installationId);
    this.error.set('');
    this.api.bootstrapDiagnostics(installationId).subscribe({
      next: (view) => {
        this.diagnosticsLoading.set(null);
        this.diagnostics.set(view);
      },
      error: (err) => {
        this.diagnosticsLoading.set(null);
        this.fail(err);
      },
    });
  }

  clearDiagnostics(): void {
    this.diagnostics.set(null);
    this.diagnosticsLoading.set(null);
  }

  exportReport(): void {
    if (this.exporting()) {
      return;
    }
    this.exporting.set(true);
    this.error.set('');
    this.api.bootstrapReportCsv(this.editions.selected() || null).subscribe({
      next: (csv) => {
        this.exporting.set(false);
        const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = 'fleet-bootstrap-report-' + new Date().toISOString().slice(0, 10) + '.csv';
        link.click();
        URL.revokeObjectURL(url);
        this.info.set('Rapport de flotte exporté (lecture seule, export audité).');
      },
      error: (err) => {
        this.exporting.set(false);
        this.fail(err);
      },
    });
  }

  eventMeta(metadata: Record<string, unknown>): string {
    const entries = Object.entries(metadata ?? {});
    if (entries.length === 0) {
      return '—';
    }
    return entries
      .map(([k, v]) => k + '=' + (typeof v === 'string' ? v : JSON.stringify(v)))
      .join(' · ');
  }

  copyToken(token: string): void {
    if (navigator.clipboard) {
      void navigator.clipboard.writeText(token).then(
        () => this.info.set('Jeton copié dans le presse-papiers.'),
        () => this.info.set('Copie indisponible — sélectionnez le jeton manuellement.'),
      );
    }
  }

  issueToken(): void {
    const d = this.detail();
    const f = this.tokenForm();
    if (!d || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.issueToken(d.id, f.reason.trim(), f.stepUp.trim()).subscribe({
      next: (issued) => {
        this.busy.set(false);
        this.issuedToken.set(issued);
        this.tokenForm.set({ ...EMPTY_SECURE });
        this.info.set('Jeton émis : il n’est affiché qu’une seule fois.');
        this.refreshDetail();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  pickToken(id: string): void {
    this.tokenTarget.set(id);
    this.tokenRevoke.set({ ...EMPTY_SECURE });
  }

  revokeToken(): void {
    const d = this.detail();
    const tokenId = this.tokenTarget();
    const f = this.tokenRevoke();
    if (!d || !tokenId || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.revokeToken(d.id, tokenId, f.reason.trim(), f.stepUp.trim()).subscribe({
      next: () => {
        this.busy.set(false);
        this.tokenTarget.set(null);
        this.info.set('Jeton révoqué.');
        this.refreshDetail();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  pickInstallation(id: string): void {
    this.installationTarget.set(id);
    this.installationRevoke.set({ ...EMPTY_SECURE });
    this.installationKey = newIdempotencyKey();
  }

  pickInstallationRotate(id: string): void {
    this.installationRotateTarget.set(id);
    this.installationRotate.set({ ...EMPTY_ROTATE_KEY });
    this.installationRotateKeyValue = newIdempotencyKey();
  }

  loadCertificates(installationId: string): void {
    this.certificatesInstallation.set(installationId);
    this.certificatesLoading.set(true);
    this.api.agentCertificates(installationId).subscribe({
      next: (rows) => {
        this.certificates.set(rows);
        this.certificatesLoading.set(false);
      },
      error: (err) => {
        this.certificatesLoading.set(false);
        this.certificates.set([]);
        this.fail(err);
      },
    });
  }

  closeCertificates(): void {
    this.certificatesInstallation.set(null);
    this.certificates.set([]);
    this.certificateTarget.set(null);
    this.certificateKey = '';
  }

  pickCertificate(id: string): void {
    this.certificateTarget.set(id);
    this.certificateRevoke.set({ ...EMPTY_SECURE });
    this.certificateKey = newIdempotencyKey();
  }

  patchCertificateRevoke(field: keyof SecureForm, value: string): void {
    this.certificateRevoke.update((f) => ({ ...f, [field]: value }));
  }

  revokeCertificate(): void {
    const installationId = this.certificatesInstallation();
    const certificateId = this.certificateTarget();
    const f = this.certificateRevoke();
    if (!installationId || !certificateId || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .revokeAgentCertificate(installationId, certificateId, f.reason.trim(), f.stepUp.trim(), this.certificateKey)
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.certificateTarget.set(null);
          this.certificateKey = '';
          this.info.set('Certificat mTLS révoqué : les requêtes agent sont refusées immédiatement.');
          this.loadCertificates(installationId);
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  rotateInstallationKey(): void {
    const installationId = this.installationRotateTarget();
    const f = this.installationRotate();
    if (!installationId || this.busy()) {
      return;
    }
    if (f.publicKey.trim().length < 32 || f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez la clé publique SPKI, un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .rotateInstallationKey(
        installationId,
        { publicKey: f.publicKey.trim(), reason: f.reason.trim() },
        f.stepUp.trim(),
        this.installationRotateKeyValue,
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.installationRotateTarget.set(null);
          this.installationRotateKeyValue = '';
          this.info.set('Clé d’installation rotée.');
          this.refreshDetail();
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  revokeInstallation(): void {
    const installationId = this.installationTarget();
    const f = this.installationRevoke();
    if (!installationId || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .revokeInstallation(installationId, f.reason.trim(), f.stepUp.trim(), this.installationKey)
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.installationTarget.set(null);
          this.installationKey = '';
          this.info.set('Installation révoquée.');
          this.refreshDetail();
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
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
