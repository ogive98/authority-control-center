import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ControlApi,
  Customer,
  EntitlementView,
  InstanceView,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import {
  entitlementTone,
  fmtDate,
  fmtDateTime,
  isUnauthorized,
  shortId,
} from '../core/ui';

interface AssignForm {
  instanceId: string;
  modules: string;
  limits: string;
  effectiveFrom: string;
  expiresAt: string;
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

function emptyAssign(): AssignForm {
  return {
    instanceId: '',
    modules: '',
    limits: '',
    effectiveFrom: '',
    expiresAt: defaultExpiry(),
    reason: '',
    stepUp: '',
  };
}

const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };

@Component({
  selector: 'cc-entitlements-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Entitlements</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — capacités (modules, limites) séparées de la licence, document signé Ed25519, une seule
          affectation active par instance.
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
      <h2>Affecter un entitlement</h2>
      <p class="hint">
        Opération L2 idempotente : motif, code TOTP et clé d’idempotence requis. Une nouvelle
        affectation remplace l’affectation active précédente (version suivante) dans la même
        transaction.
      </p>
      <form class="ops-form" (ngSubmit)="assign()">
        <div class="field">
          <label for="ent-instance">Instance *</label>
          <select
            id="ent-instance"
            name="instanceId"
            required
            [ngModel]="form().instanceId"
            (ngModelChange)="patch('instanceId', $event)"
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
          <label for="ent-modules">Modules (séparés par des virgules)</label>
          <input
            id="ent-modules"
            name="modules"
            maxlength="1200"
            placeholder="ex. accounting, invoicing"
            [ngModel]="form().modules"
            (ngModelChange)="patch('modules', $event)"
          />
        </div>
        <div class="field">
          <label for="ent-limits">Limites (une par ligne, clé=valeur)</label>
          <textarea
            id="ent-limits"
            name="limits"
            rows="3"
            placeholder="max_users=25&#10;seats=10"
            [ngModel]="form().limits"
            (ngModelChange)="patch('limits', $event)"
          ></textarea>
        </div>
        <div class="field">
          <label for="ent-from">Début effectif (optionnel — immédiat si vide)</label>
          <input
            id="ent-from"
            name="effectiveFrom"
            type="datetime-local"
            [ngModel]="form().effectiveFrom"
            (ngModelChange)="patch('effectiveFrom', $event)"
          />
        </div>
        <div class="field">
          <label for="ent-expires">Expiration *</label>
          <input
            id="ent-expires"
            name="expiresAt"
            type="datetime-local"
            required
            [ngModel]="form().expiresAt"
            (ngModelChange)="patch('expiresAt', $event)"
          />
        </div>
        <div class="field">
          <label for="ent-reason">Motif * (8 caractères min.)</label>
          <input
            id="ent-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="form().reason"
            (ngModelChange)="patch('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="ent-stepup">Code TOTP *</label>
          <input
            id="ent-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="form().stepUp"
            (ngModelChange)="patch('stepUp', $event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">
            {{ busy() ? 'Affectation…' : 'Affecter l’entitlement' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Affectations ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucune affectation pour ce périmètre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Instance</th>
                <th>Édition</th>
                <th>Modules / Limites</th>
                <th>Période</th>
                <th>État</th>
                <th>v</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (a of items(); track a.id) {
                <tr [class.selected]="detail()?.id === a.id">
                  <td>
                    <strong>{{ instanceName(a.instanceId) }}</strong>
                    <div class="mono muted small">{{ shortId(a.id) }}</div>
                  </td>
                  <td>
                    <span class="badge edition">{{ editions.label(a.editionCode) }}</span>
                  </td>
                  <td>
                    @if (a.modules.length === 0) {
                      <span class="muted">—</span>
                    } @else {
                      <div class="chips">
                        @for (m of a.modules; track m) {
                          <span class="badge">{{ m }}</span>
                        }
                      </div>
                    }
                    @if (limitEntries(a).length > 0) {
                      <div class="small muted">{{ limitsSummary(a) }}</div>
                    }
                  </td>
                  <td>
                    <div>{{ fmtDate(a.effectiveFrom) }} → {{ fmtDate(a.expiresAt) }}</div>
                  </td>
                  <td>
                    <span [class]="badgeClass(entitlementTone(a.state))">{{ a.state }}</span>
                    @if (a.status === 'REVOKED') {
                      <span class="badge danger">RÉVOQUÉE</span>
                    }
                  </td>
                  <td>{{ a.assignmentVersion }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="open(a)">Détail</button>
                    @if (a.status === 'ASSIGNED') {
                      <button class="btn danger small" type="button" (click)="pickRevoke(a)">Révoquer</button>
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
        <h2>Révoquer l’entitlement {{ shortId(target.id) }} — {{ instanceName(target.instanceId) }}</h2>
        <p class="hint">L’agent recevra un état sans document signé. Opération L2 idempotente.</p>
        <form class="ops-form" (ngSubmit)="revoke()">
          <div class="field">
            <label for="entr-reason">Motif * (8 caractères min.)</label>
            <input
              id="entr-reason"
              name="revokeReason"
              maxlength="500"
              required
              [ngModel]="revokeForm().reason"
              (ngModelChange)="patchRevoke('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="entr-stepup">Code TOTP *</label>
            <input
              id="entr-stepup"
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

    @if (detail(); as a) {
      <section class="card">
        <div class="ops-head">
          <div>
            <h2>Affectation v{{ a.assignmentVersion }} — {{ instanceName(a.instanceId) }}</h2>
            <p class="hint">
              <span class="mono">{{ a.id }}</span>
            </p>
          </div>
          <div class="ops-actions">
            <span [class]="badgeClass(entitlementTone(a.state))">{{ a.state }}</span>
            <button class="btn ghost small" type="button" (click)="detail.set(null)">Fermer</button>
          </div>
        </div>
        <dl class="detail-grid">
          <div>
            <dt>Édition</dt>
            <dd>
              <span class="badge edition">{{ editions.label(a.editionCode) }}</span>
              <span class="mono small">{{ a.editionCode }}</span>
            </dd>
          </div>
          <div>
            <dt>Client</dt>
            <dd>{{ customerName(a.customerId) }}</dd>
          </div>
          <div>
            <dt>Instance</dt>
            <dd>{{ instanceName(a.instanceId) }} <span class="mono small">{{ shortId(a.instanceId) }}</span></dd>
          </div>
          <div>
            <dt>Version</dt>
            <dd>{{ a.assignmentVersion }}</dd>
          </div>
          <div>
            <dt>Début effectif</dt>
            <dd>{{ fmtDateTime(a.effectiveFrom) }}</dd>
          </div>
          <div>
            <dt>Expire le</dt>
            <dd>{{ fmtDateTime(a.expiresAt) }}</dd>
          </div>
          <div>
            <dt>Affectée le</dt>
            <dd>{{ fmtDateTime(a.assignedAt) }}</dd>
          </div>
          <div>
            <dt>Clé de signature</dt>
            <dd class="mono">{{ a.keyId }}</dd>
          </div>
          <div>
            <dt>Empreinte du document</dt>
            <dd class="mono small">{{ a.documentHash }}</dd>
          </div>
          @if (a.revokedAt) {
            <div>
              <dt>Révoquée le</dt>
              <dd>{{ fmtDateTime(a.revokedAt) }} — {{ a.revokedReason }}</dd>
            </div>
          }
        </dl>

        <h3>Modules</h3>
        @if (a.modules.length === 0) {
          <p class="empty">Aucun module.</p>
        } @else {
          <div class="chips">
            @for (m of a.modules; track m) {
              <span class="badge edition">{{ m }}</span>
            }
          </div>
        }

        <h3>Limites</h3>
        @if (limitEntries(a).length === 0) {
          <p class="empty">Aucune limite.</p>
        } @else {
          <div class="chips">
            @for (entry of limitEntries(a); track entry[0]) {
              <span class="badge">{{ entry[0] }} = {{ entry[1] }}</span>
            }
          </div>
        }

        <h3>Événements ({{ a.events?.length ?? 0 }})</h3>
        @if (!a.events || a.events.length === 0) {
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
                @for (e of a.events; track e.id) {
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
          <pre class="json">{{ documentJson(a) }}</pre>
        </details>
      </section>
    }
  `,
})
export class EntitlementsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly items = signal<EntitlementView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly instances = signal<InstanceView[]>([]);
  readonly customers = signal<Customer[]>([]);
  readonly detail = signal<EntitlementView | null>(null);
  readonly form = signal<AssignForm>(emptyAssign());
  readonly revokeTarget = signal<EntitlementView | null>(null);
  readonly revokeForm = signal<SecureForm>({ ...EMPTY_SECURE });
  private assignKey = '';
  private revokeKey = '';

  protected readonly fmtDate = fmtDate;
  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly entitlementTone = entitlementTone;

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));

  constructor() {
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.detail.set(null);
        this.revokeTarget.set(null);
        this.reload(selected);
      });
    });
    this.loadReferences();
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  customerName(id: string): string {
    return this.customers().find((c) => c.id === id)?.name ?? shortId(id);
  }

  instanceName(id: string): string {
    return this.instances().find((i) => i.id === id)?.name ?? shortId(id);
  }

  limitEntries(a: EntitlementView): [string, number][] {
    return Object.entries(a.limits ?? {});
  }

  limitsSummary(a: EntitlementView): string {
    return this.limitEntries(a)
      .map(([k, v]) => `${k}=${v}`)
      .join(', ');
  }

  documentJson(a: EntitlementView): string {
    return JSON.stringify(a.document, null, 2);
  }

  metadataText(metadata: Record<string, unknown> | undefined): string {
    if (!metadata || Object.keys(metadata).length === 0) {
      return '—';
    }
    return JSON.stringify(metadata);
  }

  patch(field: keyof AssignForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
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
    this.api.listEntitlements(edition, null, null, 100).subscribe({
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
    this.api.listEntitlements(this.editions.selected() || null, null, cursor, 100).subscribe({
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

  open(assignment: EntitlementView): void {
    this.error.set('');
    this.api.getEntitlement(assignment.id).subscribe({
      next: (fresh) => this.detail.set(fresh),
      error: (err) => this.fail(err),
    });
  }

  private parseLimits(raw: string): Record<string, number> | null {
    const limits: Record<string, number> = {};
    for (const line of raw.split(/\r?\n/)) {
      const trimmed = line.trim();
      if (!trimmed) {
        continue;
      }
      const eq = trimmed.indexOf('=');
      if (eq <= 0) {
        return null;
      }
      const keyPart = trimmed.slice(0, eq).trim();
      const valuePart = trimmed.slice(eq + 1).trim();
      if (!keyPart || !/^\d+$/.test(valuePart)) {
        return null;
      }
      const value = Number(valuePart);
      if (!Number.isSafeInteger(value) || value < 0 || value > 1_000_000_000) {
        return null;
      }
      limits[keyPart] = value;
    }
    return limits;
  }

  assign(): void {
    if (this.busy()) {
      return;
    }
    const f = this.form();
    if (
      !f.instanceId ||
      !f.expiresAt ||
      f.reason.trim().length < 8 ||
      !/^\d{6}$/.test(f.stepUp.trim())
    ) {
      this.error.set('Renseignez l’instance, l’expiration, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    const modules = f.modules
      .split(',')
      .map((m) => m.trim())
      .filter((m) => m.length > 0);
    const limits = this.parseLimits(f.limits);
    if (limits === null) {
      this.error.set('Limites invalides : une ligne « clé=valeur » avec une valeur entière positive par ligne.');
      return;
    }
    if (modules.length === 0 && Object.keys(limits).length === 0) {
      this.error.set('Indiquez au moins un module ou une limite.');
      return;
    }
    const expiresAt = new Date(f.expiresAt);
    if (Number.isNaN(expiresAt.getTime()) || expiresAt.getTime() <= Date.now()) {
      this.error.set('La date d’expiration doit être dans le futur.');
      return;
    }
    let effectiveFrom: string | undefined;
    if (f.effectiveFrom) {
      const from = new Date(f.effectiveFrom);
      if (Number.isNaN(from.getTime()) || from.getTime() < Date.now() - 60_000) {
        this.error.set('Le début effectif ne peut pas être dans le passé.');
        return;
      }
      if (from.getTime() >= expiresAt.getTime()) {
        this.error.set('L’expiration doit être après le début effectif.');
        return;
      }
      effectiveFrom = from.toISOString();
    }
    if (!this.assignKey) {
      this.assignKey = newIdempotencyKey();
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .assignEntitlement(
        {
          instanceId: f.instanceId,
          modules,
          limits,
          effectiveFrom,
          expiresAt: expiresAt.toISOString(),
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.assignKey,
      )
      .subscribe({
        next: (assignment) => {
          this.busy.set(false);
          this.assignKey = '';
          this.form.set(emptyAssign());
          this.info.set(
            'Entitlement affecté (v' +
              assignment.assignmentVersion +
              ', ' +
              assignment.editionCode +
              ', état ' +
              assignment.state +
              ').',
          );
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickRevoke(assignment: EntitlementView): void {
    this.revokeTarget.set(assignment);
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
    this.api.revokeEntitlement(target.id, f.reason.trim(), f.stepUp.trim(), this.revokeKey).subscribe({
      next: (assignment) => {
        this.busy.set(false);
        this.revokeKey = '';
        this.revokeTarget.set(null);
        this.info.set('Entitlement révoqué.');
        this.api.getEntitlement(assignment.id).subscribe({
          next: (fresh) => this.detail.set(fresh),
          error: () => this.detail.set(assignment),
        });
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
