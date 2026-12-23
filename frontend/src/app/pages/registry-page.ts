import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import {
  ControlApi,
  InstanceView,
  RegistryComponentSummary,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import { fmtDateTime, isUnauthorized, lifecycleTone, shortId } from '../core/ui';

interface LifecycleForm {
  lifecycle: string;
  note: string;
  reason: string;
  stepUp: string;
}

const EMPTY_LIFECYCLE: LifecycleForm = { lifecycle: 'SUPPORTED', note: '', reason: '', stepUp: '' };

@Component({
  selector: 'cc-registry-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Registre</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — composants déclarés par les installations (contrat agent → CC) et qualification de leur
          cycle de vie. Vue de gouvernance agrégée : le CC ne duplique pas le read model métier.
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
    @if (filterInstanceId()) {
      <p class="alert info">
        Filtre : instance {{ instanceName(filterInstanceId()!) }}
        <button class="btn ghost small" type="button" (click)="clearInstanceFilter()">Retirer le filtre</button>
      </p>
    }

    <section class="card">
      <h2>Composants déclarés ({{ items().length }})</h2>
      <p class="hint">
        Seules les installations actives sont comptées. La qualification (SUPPORTED, DEPRECATED,
        RETIRED) est une décision de gouvernance tracée (opération L1 + audit) ; elle n’est pas
        propagée automatiquement au Runtime.
      </p>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucun composant déclaré pour ce périmètre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Composant</th>
                <th>Cycle de vie</th>
                <th>Versions déclarées</th>
                <th>Installations</th>
                <th>Dernière réception</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (c of items(); track c.key) {
                <tr [class.selected]="lifecycleTarget() === c.key">
                  <td>
                    <strong class="mono">{{ c.key }}</strong>
                  </td>
                  <td>
                    @if (c.lifecycle) {
                      <span [class]="badgeClass(lifecycleTone(c.lifecycle))">{{ c.lifecycle }}</span>
                      @if (c.note) {
                        <div class="small muted">{{ c.note }}</div>
                      }
                    } @else {
                      <span class="muted">Non qualifié</span>
                    }
                  </td>
                  <td>
                    <div class="chips">
                      @for (v of c.versions; track v.version) {
                        <span class="badge">{{ v.version }} · {{ v.installations }} inst.</span>
                      }
                    </div>
                  </td>
                  <td>{{ c.installationCount }}</td>
                  <td>{{ fmtDateTime(c.lastReceivedAt) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="pick(c)">Qualifier</button>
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

    @if (lifecycleTarget(); as key) {
      <section class="card">
        <h2>Qualifier le composant <span class="mono">{{ key }}</span></h2>
        <p class="hint">
          Opération L1 tracée : motif, code TOTP et note facultative. Le cycle de vie qualifie le
          composant dans le catalogue de gouvernance.
        </p>
        <form class="ops-form" (ngSubmit)="saveLifecycle()">
          <div class="field">
            <label for="reg-lifecycle">Cycle de vie *</label>
            <select
              id="reg-lifecycle"
              name="lifecycle"
              required
              [ngModel]="form().lifecycle"
              (ngModelChange)="patch('lifecycle', $event)"
            >
              <option value="SUPPORTED">SUPPORTED — supporté</option>
              <option value="DEPRECATED">DEPRECATED — déprécié</option>
              <option value="RETIRED">RETIRED — retiré</option>
            </select>
          </div>
          <div class="field">
            <label for="reg-note">Note (optionnel, 500 caractères max.)</label>
            <input
              id="reg-note"
              name="note"
              maxlength="500"
              [ngModel]="form().note"
              (ngModelChange)="patch('note', $event)"
            />
          </div>
          <div class="field">
            <label for="reg-reason">Motif * (8 caractères min.)</label>
            <input
              id="reg-reason"
              name="reason"
              maxlength="500"
              required
              [ngModel]="form().reason"
              (ngModelChange)="patch('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="reg-stepup">Code TOTP *</label>
            <input
              id="reg-stepup"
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
            <button class="btn" id="reg-submit" type="submit" [disabled]="busy()">
              {{ busy() ? 'Enregistrement…' : 'Enregistrer la qualification' }}
            </button>
            <button class="btn ghost" type="button" (click)="lifecycleTarget.set(null)">Fermer</button>
          </div>
        </form>
      </section>
    }
  `,
})
export class RegistryPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  readonly editions = inject(EditionContext);

  readonly items = signal<RegistryComponentSummary[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly instances = signal<InstanceView[]>([]);
  readonly lifecycleTarget = signal<string | null>(null);
  readonly form = signal<LifecycleForm>({ ...EMPTY_LIFECYCLE });
  readonly filterInstanceId = signal<string | null>(null);

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly lifecycleTone = lifecycleTone;

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));

  constructor() {
    this.filterInstanceId.set(this.route.snapshot.queryParamMap.get('instanceId'));
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.lifecycleTarget.set(null);
        this.reload(selected);
      });
    });
    this.loadReferences();
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  instanceName(id: string): string {
    return this.instances().find((i) => i.id === id)?.name ?? shortId(id);
  }

  patch(field: keyof LifecycleForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  clearInstanceFilter(): void {
    this.filterInstanceId.set(null);
    this.reload();
  }

  private loadReferences(): void {
    this.api.listInstances(null, null, 100).subscribe({
      next: (page) => this.instances.set(page.items),
      error: () => undefined,
    });
  }

  private filters(): { instanceId: string | null } {
    return { instanceId: this.filterInstanceId() };
  }

  private reloadSeq = 0;

  reload(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.reloadSeq;
    this.loading.set(true);
    this.api.listRegistryComponents(edition, this.filters(), null, 100).subscribe({
      next: (view) => {
        if (seq !== this.reloadSeq) {
          return;
        }
        this.items.set(view.items);
        this.nextCursor.set(view.nextCursor ?? null);
        this.loading.set(false);
      },
      error: (err) => {
        if (seq !== this.reloadSeq) {
          return;
        }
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
    const seq = this.reloadSeq;
    this.loading.set(true);
    this.api.listRegistryComponents(this.editions.selected() || null, this.filters(), cursor, 100).subscribe({
      next: (view) => {
        if (seq !== this.reloadSeq) {
          return;
        }
        this.items.update((rows) => [...rows, ...view.items]);
        this.nextCursor.set(view.nextCursor ?? null);
        this.loading.set(false);
      },
      error: (err) => {
        if (seq !== this.reloadSeq) {
          return;
        }
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  pick(component: RegistryComponentSummary): void {
    this.lifecycleTarget.set(component.key);
    this.form.set({
      lifecycle: component.lifecycle || 'SUPPORTED',
      note: component.note || '',
      reason: '',
      stepUp: '',
    });
    this.error.set('');
    this.info.set('');
  }

  saveLifecycle(): void {
    const key = this.lifecycleTarget();
    const f = this.form();
    if (!key || this.busy()) {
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
      .setComponentLifecycle(
        key,
        {
          lifecycle: f.lifecycle,
          note: f.note.trim() || undefined,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
      )
      .subscribe({
        next: (view) => {
          this.busy.set(false);
          this.lifecycleTarget.set(null);
          this.form.set({ ...EMPTY_LIFECYCLE });
          this.info.set('Composant ' + view.key + ' qualifié ' + view.lifecycle + '.');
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
