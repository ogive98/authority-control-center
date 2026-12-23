import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ControlApi,
  Customer,
  InstanceView,
  LicenseView,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import { fmtDate, fmtDateTime, isUnauthorized, licenseTone, shortId } from '../core/ui';

interface IssueForm {
  instanceId: string;
  plan: string;
  expiresAt: string;
  graceDays: number;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

function defaultExpiry(): string {
  const d = new Date(Date.now() + 365 * 24 * 3600 * 1000);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function emptyIssue(): IssueForm {
  return {
    instanceId: '',
    plan: 'PRO',
    expiresAt: defaultExpiry(),
    graceDays: 14,
    reason: '',
    stepUp: '',
  };
}

const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };

@Component({
  selector: 'cc-licenses-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Licences</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — documents signés Ed25519, l’édition de l’instance est inscrite dans le payload signé.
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
      <h2>Émettre une licence</h2>
      <p class="hint">
        Opération L2 idempotente : motif, code TOTP et clé d’idempotence requis. La licence reprend
        l’édition de l’instance ciblée.
      </p>
      <form class="ops-form" (ngSubmit)="issue()">
        <div class="field">
          <label for="lic-instance">Instance *</label>
          <select
            id="lic-instance"
            name="instanceId"
            required
            [ngModel]="issueForm().instanceId"
            (ngModelChange)="patchIssue('instanceId', $event)"
          >
            <option value="">— Choisir —</option>
            @for (i of instances(); track i.id) {
              <option [value]="i.id" [disabled]="i.status === 'REVOKED' || i.status === 'DISABLED'">
                {{ i.name }} · {{ editions.label(i.editionCode) }} · {{ i.status }}
              </option>
            }
          </select>
        </div>
        <div class="field">
          <label for="lic-plan">Plan *</label>
          <input
            id="lic-plan"
            name="plan"
            maxlength="60"
            required
            [ngModel]="issueForm().plan"
            (ngModelChange)="patchIssue('plan', $event)"
          />
        </div>
        <div class="field">
          <label for="lic-expires">Expiration *</label>
          <input
            id="lic-expires"
            name="expiresAt"
            type="datetime-local"
            required
            [ngModel]="issueForm().expiresAt"
            (ngModelChange)="patchIssue('expiresAt', $event)"
          />
        </div>
        <div class="field">
          <label for="lic-grace">Jours de grâce</label>
          <input
            id="lic-grace"
            name="graceDays"
            type="number"
            min="0"
            max="365"
            [ngModel]="issueForm().graceDays"
            (ngModelChange)="patchIssueNumber('graceDays', $event)"
          />
        </div>
        <div class="field">
          <label for="lic-reason">Motif * (8 caractères min.)</label>
          <input
            id="lic-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="issueForm().reason"
            (ngModelChange)="patchIssue('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="lic-stepup">Code TOTP *</label>
          <input
            id="lic-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="issueForm().stepUp"
            (ngModelChange)="patchIssue('stepUp', $event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">
            {{ busy() ? 'Émission…' : 'Émettre la licence' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Licences ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucune licence pour ce périmètre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Instance</th>
                <th>Édition</th>
                <th>Plan</th>
                <th>État</th>
                <th>Émise le</th>
                <th>Expire le</th>
                <th>v</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (l of items(); track l.id) {
                <tr [class.selected]="detail()?.id === l.id">
                  <td>
                    <strong>{{ instanceName(l.instanceId) }}</strong>
                    <div class="mono muted small">{{ shortId(l.id) }}</div>
                  </td>
                  <td>
                    <span class="badge edition">{{ editions.label(l.editionCode) }}</span>
                  </td>
                  <td>{{ l.plan }}</td>
                  <td>
                    <span [class]="badgeClass(licenseTone(l.state))">{{ l.state }}</span>
                    @if (l.status === 'REVOKED') {
                      <span class="badge danger">RÉVOQUÉE</span>
                    }
                  </td>
                  <td>{{ fmtDate(l.issuedAt) }}</td>
                  <td>{{ fmtDate(l.expiresAt) }}</td>
                  <td>{{ l.licenseVersion }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="open(l)">Détail</button>
                    @if (l.status === 'ISSUED') {
                      <button class="btn danger small" type="button" (click)="pickRevoke(l)">
                        Révoquer
                      </button>
                    }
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

    @if (revokeTarget(); as target) {
      <section class="card">
        <h2>Révoquer la licence {{ shortId(target.id) }} — {{ instanceName(target.instanceId) }}</h2>
        <p class="hint">
          L’agent recevra l’état REVOKED sans document signé. Opération L2 idempotente.
        </p>
        <form class="ops-form" (ngSubmit)="revoke()">
          <div class="field">
            <label for="licr-reason">Motif * (8 caractères min.)</label>
            <input
              id="licr-reason"
              name="revokeReason"
              maxlength="500"
              required
              [ngModel]="revokeForm().reason"
              (ngModelChange)="patchRevoke('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="licr-stepup">Code TOTP *</label>
            <input
              id="licr-stepup"
              name="revokeStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="revokeForm().stepUp"
              (ngModelChange)="patchRevoke('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer la révocation</button>
            <button class="btn ghost" type="button" (click)="revokeTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }

    @if (detail(); as l) {
      <section class="card">
        <div class="ops-head">
          <div>
            <h2>Licence v{{ l.licenseVersion }} — {{ l.plan }}</h2>
            <p class="hint">
              <span class="mono">{{ l.id }}</span>
            </p>
          </div>
          <div class="ops-actions">
            <span [class]="badgeClass(licenseTone(l.state))">{{ l.state }}</span>
            <button class="btn ghost small" type="button" (click)="detail.set(null)">Fermer</button>
          </div>
        </div>
        <dl class="detail-grid">
          <div>
            <dt>Édition (payload)</dt>
            <dd>
              <span class="badge edition">{{ editions.label(l.editionCode) }}</span>
              <span class="mono small">{{ l.editionCode }}</span>
            </dd>
          </div>
          <div>
            <dt>Client (payload)</dt>
            <dd>{{ customerName(l.customerId) }}</dd>
          </div>
          <div>
            <dt>Instance</dt>
            <dd>{{ instanceName(l.instanceId) }} <span class="mono small">{{ shortId(l.instanceId) }}</span></dd>
          </div>
          <div>
            <dt>Plan</dt>
            <dd>{{ l.plan }}</dd>
          </div>
          <div>
            <dt>Émise le</dt>
            <dd>{{ fmtDateTime(l.issuedAt) }}</dd>
          </div>
          <div>
            <dt>Expire le</dt>
            <dd>{{ fmtDateTime(l.expiresAt) }}</dd>
          </div>
          <div>
            <dt>Jours de grâce</dt>
            <dd>{{ l.graceDays }}</dd>
          </div>
          <div>
            <dt>Clé de signature</dt>
            <dd class="mono">{{ l.keyId }}</dd>
          </div>
          <div>
            <dt>Empreinte du document</dt>
            <dd class="mono small">{{ l.documentHash }}</dd>
          </div>
          @if (l.revokedAt) {
            <div>
              <dt>Révoquée le</dt>
              <dd>{{ fmtDateTime(l.revokedAt) }} — {{ l.revokedReason }}</dd>
            </div>
          }
        </dl>
        <h3>Événements ({{ l.events?.length ?? 0 }})</h3>
        @if (!l.events || l.events.length === 0) {
          <p class="empty">Aucun événement.</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Date</th>
                  <th>Type</th>
                  <th>Acteur</th>
                  <th>Détail</th>
                </tr>
              </thead>
              <tbody>
                @for (e of l.events; track e.id) {
                  <tr>
                    <td>{{ fmtDateTime(e.occurredAt) }}</td>
                    <td>
                      <span class="badge">{{ e.type }}</span>
                    </td>
                    <td class="mono small">{{ shortId(e.actorId) }}</td>
                    <td class="mono small">{{ metadataText(e.metadata) }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
        <details class="raw">
          <summary>Document signé (enveloppe v1 ed25519)</summary>
          <pre class="json">{{ documentJson(l) }}</pre>
        </details>
      </section>
    }
  `,
})
export class LicensesPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly items = signal<LicenseView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly instances = signal<InstanceView[]>([]);
  readonly customers = signal<Customer[]>([]);
  readonly detail = signal<LicenseView | null>(null);
  readonly issueForm = signal<IssueForm>(emptyIssue());
  readonly revokeTarget = signal<LicenseView | null>(null);
  readonly revokeForm = signal<SecureForm>({ ...EMPTY_SECURE });
  private issueKey = '';
  private revokeKey = '';

  protected readonly fmtDate = fmtDate;
  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly licenseTone = licenseTone;

  constructor() {
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.detail.set(null);
        this.reload(selected);
      });
    });
    this.loadReferences();
  }

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  customerName(id: string): string {
    return this.customers().find((c) => c.id === id)?.name ?? shortId(id);
  }

  instanceName(id: string): string {
    return this.instances().find((i) => i.id === id)?.name ?? shortId(id);
  }

  documentJson(l: LicenseView): string {
    return JSON.stringify(l.document, null, 2);
  }

  metadataText(metadata: Record<string, unknown> | undefined): string {
    if (!metadata || Object.keys(metadata).length === 0) {
      return '—';
    }
    return JSON.stringify(metadata);
  }

  patchIssue(field: keyof IssueForm, value: string): void {
    this.issueForm.update((f) => ({ ...f, [field]: value }));
  }

  patchIssueNumber(field: keyof IssueForm, value: number | string): void {
    const num = typeof value === 'number' ? value : Number(value);
    this.issueForm.update((f) => ({ ...f, [field]: Number.isFinite(num) ? num : 0 }));
  }

  patchRevoke(field: keyof SecureForm, value: string): void {
    this.revokeForm.update((f) => ({ ...f, [field]: value }));
  }

  private loadReferences(): void {
    this.api.listCustomers(100).subscribe({
      next: (page) => this.customers.set(page.items),
      error: () => undefined,
    });
    this.api.listInstances(null, null, 100).subscribe({
      next: (page) => this.instances.set(page.items),
      error: () => undefined,
    });
  }

  reload(edition: string | null = this.editions.selected() || null): void {
    this.loading.set(true);
    this.api.listLicenses(edition, null, 100).subscribe({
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
    this.api.listLicenses(this.editions.selected() || null, cursor, 100).subscribe({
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

  open(license: LicenseView): void {
    this.error.set('');
    this.api.getLicense(license.id).subscribe({
      next: (fresh) => this.detail.set(fresh),
      error: (err) => this.fail(err),
    });
  }

  issue(): void {
    if (this.busy()) {
      return;
    }
    const f = this.issueForm();
    if (
      !f.instanceId ||
      !f.plan.trim() ||
      !f.expiresAt ||
      f.reason.trim().length < 8 ||
      !/^\d{6}$/.test(f.stepUp.trim())
    ) {
      this.error.set('Renseignez l’instance, le plan, l’expiration, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    const expiresAt = new Date(f.expiresAt);
    if (Number.isNaN(expiresAt.getTime()) || expiresAt.getTime() <= Date.now()) {
      this.error.set('La date d’expiration doit être dans le futur.');
      return;
    }
    if (!this.issueKey) {
      this.issueKey = newIdempotencyKey();
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .issueLicense(
        {
          instanceId: f.instanceId,
          plan: f.plan.trim(),
          expiresAt: expiresAt.toISOString(),
          graceDays: Number.isFinite(f.graceDays) ? f.graceDays : 0,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.issueKey,
      )
      .subscribe({
        next: (license) => {
          this.busy.set(false);
          this.issueKey = '';
          this.issueForm.set(emptyIssue());
          this.info.set(
            'Licence émise (v' + license.licenseVersion + ', ' + license.editionCode + ', état ' + license.state + ').',
          );
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickRevoke(license: LicenseView): void {
    this.revokeTarget.set(license);
    this.revokeForm.set({ ...EMPTY_SECURE });
    this.revokeKey = newIdempotencyKey();
  }

  revoke(): void {
    const target = this.revokeTarget();
    const f = this.revokeForm();
    if (!target || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.revokeLicense(target.id, f.reason.trim(), f.stepUp.trim(), this.revokeKey).subscribe({
      next: (license) => {
        this.busy.set(false);
        this.revokeKey = '';
        this.revokeTarget.set(null);
        this.info.set('Licence révoquée.');
        this.detail.set(license);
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
