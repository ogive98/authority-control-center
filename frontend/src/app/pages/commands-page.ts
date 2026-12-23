import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { CommandView, ControlApi, InstanceView, newIdempotencyKey } from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import { commandTone, fmtDateTime, isUnauthorized, shortId } from '../core/ui';

interface IssueForm {
  installationId: string;
  commandType: string;
  scope: string;
  includeMetrics: boolean;
  expiresAt: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

const EMPTY_ISSUE: IssueForm = {
  installationId: '',
  commandType: 'HEALTH_CHECK',
  scope: 'ALL',
  includeMetrics: true,
  expiresAt: '',
  reason: '',
  stepUp: '',
};
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };

@Component({
  selector: 'cc-commands-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Commandes</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — commandes allowlistées signées Ed25519 (enveloppe, nonce, expiration, idempotence). Aucun
          shell arbitraire : seuls les types du catalogue sont émis, paramètres stricts.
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
      <h2>Émettre une commande</h2>
      <p class="hint">
        Opération L2 idempotente : motif, code TOTP et clé d’idempotence requis. La commande est
        signée Ed25519 et ne peut être exécutée par l’agent que dans sa fenêtre de validité, une seule
        fois par résultat ; elle expire sinon.
      </p>
      <form class="ops-form" (ngSubmit)="issue()">
        <div class="field">
          <label for="cmd-installation">Installation cible *</label>
          <select
            id="cmd-installation"
            name="installationId"
            required
            [ngModel]="form().installationId"
            (ngModelChange)="patch('installationId', $event)"
          >
            <option value="">— Choisir —</option>
            @for (row of installationOptions(); track row.installationId) {
              <option [value]="row.installationId" [disabled]="!row.eligible">
                {{ row.instanceName }} · {{ editions.label(row.editionCode) }} ·
                {{ row.hostname || shortId(row.installationId) }} · {{ row.installationStatus }}
                {{ row.eligible ? '' : '(non active)' }}
              </option>
            }
          </select>
          @if (installationOptions().length === 0) {
            <span class="hint">Aucune installation enrôlée : enrôlez un agent d’abord.</span>
          }
        </div>
        <div class="field">
          <label for="cmd-type">Type de commande (allowlist) *</label>
          <select
            id="cmd-type"
            name="commandType"
            required
            [ngModel]="form().commandType"
            (ngModelChange)="patch('commandType', $event)"
          >
            @for (t of commandTypes; track t.value) {
              <option [value]="t.value">{{ t.label }}</option>
            }
          </select>
        </div>
        @if (form().commandType === 'SYNC_NOW') {
          <div class="field">
            <label for="cmd-scope">Portée de synchronisation</label>
            <select id="cmd-scope" name="scope" [ngModel]="form().scope" (ngModelChange)="patch('scope', $event)">
              <option value="ALL">ALL — licence et entitlements</option>
              <option value="LICENSE">LICENSE — licence uniquement</option>
              <option value="ENTITLEMENTS">ENTITLEMENTS — entitlements uniquement</option>
            </select>
          </div>
        }
        @if (form().commandType === 'COLLECT_TELEMETRY') {
          <div class="field">
            <label for="cmd-metrics">Options de collecte</label>
            <label class="check-line">
              <input
                id="cmd-metrics"
                name="includeMetrics"
                type="checkbox"
                [ngModel]="form().includeMetrics"
                (ngModelChange)="patchBool('includeMetrics', $event)"
              />
              Inclure les métriques autorisées (includeMetrics)
            </label>
          </div>
        }
        @if (form().commandType === 'HEALTH_CHECK') {
          <div class="field">
            <label>Paramètres</label>
            <span class="hint">HEALTH_CHECK ne prend aucun paramètre.</span>
          </div>
        }
        <div class="field">
          <label for="cmd-expires">Expiration (optionnel — 10 min par défaut, 1 h max.)</label>
          <input
            id="cmd-expires"
            name="expiresAt"
            type="datetime-local"
            [ngModel]="form().expiresAt"
            (ngModelChange)="patch('expiresAt', $event)"
          />
        </div>
        <div class="field">
          <label for="cmd-reason">Motif * (8 caractères min.)</label>
          <input
            id="cmd-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="form().reason"
            (ngModelChange)="patch('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="cmd-stepup">Code TOTP *</label>
          <input
            id="cmd-stepup"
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
          <button class="btn" id="cmd-submit" type="submit" [disabled]="busy()">
            {{ busy() ? 'Émission…' : 'Émettre la commande' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Commandes ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucune commande pour ce périmètre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Commande</th>
                <th>Installation / Instance</th>
                <th>Type</th>
                <th>État</th>
                <th>Émise le</th>
                <th>Expire le</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (c of items(); track c.id) {
                <tr [class.selected]="detail()?.id === c.id">
                  <td>
                    <strong class="mono small">{{ shortId(c.id) }}</strong>
                    <div class="mono muted small">{{ c.nonce }}</div>
                  </td>
                  <td>
                    <strong>{{ instanceName(c.instanceId) }}</strong>
                    <div class="muted small">{{ installationLabel(c.installationId) }}</div>
                  </td>
                  <td>
                    <span class="badge">{{ c.commandType }}</span>
                  </td>
                  <td>
                    <span [class]="badgeClass(commandTone(c.status))">{{ c.status }}</span>
                  </td>
                  <td>{{ fmtDateTime(c.issuedAt) }}</td>
                  <td>{{ fmtDateTime(c.expiresAt) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="open(c)">Détail</button>
                    @if (c.status === 'ISSUED') {
                      <button class="btn danger small" type="button" (click)="pickCancel(c)">Annuler</button>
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

    @if (cancelTarget(); as target) {
      <section class="card">
        <h2>Annuler la commande {{ shortTarget(target.id) }} — {{ target.commandType }}</h2>
        <p class="hint">
          Une commande n’est annulable que tant qu’elle n’a pas été livrée à l’agent. Opération L2
          idempotente.
        </p>
        <form class="ops-form" (ngSubmit)="cancel()">
          <div class="field">
            <label for="cmdc-reason">Motif * (8 caractères min.)</label>
            <input
              id="cmdc-reason"
              name="cancelReason"
              maxlength="500"
              required
              [ngModel]="cancelForm().reason"
              (ngModelChange)="patchCancel('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="cmdc-stepup">Code TOTP *</label>
            <input
              id="cmdc-stepup"
              name="cancelStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="cancelForm().stepUp"
              (ngModelChange)="patchCancel('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer l’annulation</button>
            <button class="btn ghost" type="button" (click)="cancelTarget.set(null)">Fermer</button>
          </div>
        </form>
      </section>
    }

    @if (detail(); as c) {
      <section class="card">
        <div class="ops-head">
          <div>
            <h2>Commande {{ c.commandType }} — {{ shortTarget(c.id) }}</h2>
            <p class="hint">
              <span class="mono">{{ c.id }}</span>
            </p>
          </div>
          <div class="ops-actions">
            <span [class]="badgeClass(commandTone(c.status))">{{ c.status }}</span>
            <button class="btn ghost small" type="button" (click)="detail.set(null)">Fermer</button>
          </div>
        </div>
        <dl class="detail-grid">
          <div>
            <dt>Instance</dt>
            <dd>{{ instanceName(c.instanceId) }} <span class="mono small">{{ shortId(c.instanceId) }}</span></dd>
          </div>
          <div>
            <dt>Installation</dt>
            <dd>{{ installationLabel(c.installationId) }}</dd>
          </div>
          <div>
            <dt>Opération</dt>
            <dd class="mono small">{{ c.operationId }}</dd>
          </div>
          <div>
            <dt>Version de schéma</dt>
            <dd>{{ c.schemaVersion }}</dd>
          </div>
          <div>
            <dt>Émise le</dt>
            <dd>{{ fmtDateTime(c.issuedAt) }}</dd>
          </div>
          <div>
            <dt>Expire le</dt>
            <dd>{{ fmtDateTime(c.expiresAt) }}</dd>
          </div>
          <div>
            <dt>Livrée le</dt>
            <dd>{{ fmtDateTime(c.deliveredAt) }}</dd>
          </div>
          <div>
            <dt>Terminée le</dt>
            <dd>{{ fmtDateTime(c.completedAt) }}</dd>
          </div>
          <div>
            <dt>Nonce</dt>
            <dd class="mono small">{{ c.nonce }}</dd>
          </div>
          <div>
            <dt>Clé de signature</dt>
            <dd class="mono">{{ c.keyId }}</dd>
          </div>
          <div>
            <dt>Empreinte du document</dt>
            <dd class="mono small">{{ c.documentHash }}</dd>
          </div>
        </dl>

        <h3>Paramètres</h3>
        <pre class="json">{{ pretty(c.parameters) }}</pre>

        @if (c.result) {
          <h3>Résultat</h3>
          <pre class="json">{{ pretty(c.result) }}</pre>
        }

        <h3>Événements ({{ c.events?.length ?? 0 }})</h3>
        @if (!c.events || c.events.length === 0) {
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
                @for (e of c.events; track e.id) {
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
          <pre class="json">{{ pretty(c.document) }}</pre>
        </details>
      </section>
    }
  `,
})
export class CommandsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  readonly editions = inject(EditionContext);

  readonly items = signal<CommandView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly instances = signal<InstanceView[]>([]);
  readonly detail = signal<CommandView | null>(null);
  readonly form = signal<IssueForm>({ ...EMPTY_ISSUE });
  readonly cancelTarget = signal<CommandView | null>(null);
  readonly cancelForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly filterInstanceId = signal<string | null>(null);
  private issueKey = '';
  private cancelKey = '';

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly commandTone = commandTone;

  readonly commandTypes = [
    { value: 'HEALTH_CHECK', label: 'HEALTH_CHECK — vérification de santé (sans paramètre)' },
    { value: 'SYNC_NOW', label: 'SYNC_NOW — resynchronisation licence / entitlements' },
    { value: 'COLLECT_TELEMETRY', label: 'COLLECT_TELEMETRY — collecte de télémétrie' },
  ];

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));

  readonly installationOptions = computed(() =>
    this.instances().flatMap((i) =>
      i.installations.map((inst) => ({
        installationId: inst.id,
        instanceId: i.id,
        instanceName: i.name,
        editionCode: i.editionCode,
        hostname: inst.hostname ?? '',
        installationStatus: inst.status,
        eligible: inst.status === 'ACTIVE' && i.status === 'ACTIVE',
      })),
    ),
  );

  constructor() {
    this.filterInstanceId.set(this.route.snapshot.queryParamMap.get('instanceId'));
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.detail.set(null);
        this.cancelTarget.set(null);
        this.reload(selected);
      });
    });
    this.loadReferences();
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  shortTarget(value: string): string {
    return shortId(value);
  }

  instanceName(id: string): string {
    return this.instances().find((i) => i.id === id)?.name ?? shortId(id);
  }

  installationLabel(id: string): string {
    for (const inst of this.instances()) {
      for (const row of inst.installations) {
        if (row.id === id) {
          return `${inst.name} · ${row.hostname || shortId(id)}`;
        }
      }
    }
    return shortId(id);
  }

  pretty(value: unknown): string {
    return JSON.stringify(value ?? {}, null, 2);
  }

  metadataText(metadata: Record<string, unknown> | undefined): string {
    if (!metadata || Object.keys(metadata).length === 0) {
      return '—';
    }
    return JSON.stringify(metadata);
  }

  patch(field: keyof IssueForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  patchBool(field: 'includeMetrics', value: boolean): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  patchCancel(field: keyof SecureForm, value: string): void {
    this.cancelForm.update((f) => ({ ...f, [field]: value }));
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

  reload(edition: string | null = this.editions.selected() || null): void {
    this.loading.set(true);
    this.api.listCommands(edition, this.filters(), null, 100).subscribe({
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
    this.api.listCommands(this.editions.selected() || null, this.filters(), cursor, 100).subscribe({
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

  open(command: CommandView): void {
    this.error.set('');
    this.api.getCommand(command.id).subscribe({
      next: (fresh) => this.detail.set(fresh),
      error: (err) => this.fail(err),
    });
  }

  issue(): void {
    if (this.busy()) {
      return;
    }
    const f = this.form();
    if (!f.installationId || f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez l’installation cible, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    let parameters: Record<string, unknown> | undefined;
    if (f.commandType === 'SYNC_NOW') {
      parameters = { scope: f.scope || 'ALL' };
    } else if (f.commandType === 'COLLECT_TELEMETRY') {
      parameters = { includeMetrics: f.includeMetrics };
    }
    let expiresAt: string | undefined;
    if (f.expiresAt) {
      const exp = new Date(f.expiresAt);
      if (Number.isNaN(exp.getTime()) || exp.getTime() <= Date.now()) {
        this.error.set('La date d’expiration doit être dans le futur.');
        return;
      }
      expiresAt = exp.toISOString();
    }
    if (!this.issueKey) {
      this.issueKey = newIdempotencyKey();
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .issueCommand(
        {
          installationId: f.installationId,
          commandType: f.commandType,
          parameters,
          expiresAt,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.issueKey,
      )
      .subscribe({
        next: (command) => {
          this.busy.set(false);
          this.issueKey = '';
          this.form.set({
            ...EMPTY_ISSUE,
            installationId: f.installationId,
            commandType: f.commandType,
          });
          this.info.set('Commande ' + command.commandType + ' émise (' + shortId(command.id) + ').');
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickCancel(command: CommandView): void {
    this.cancelTarget.set(command);
    this.cancelForm.set({ ...EMPTY_SECURE });
    this.cancelKey = newIdempotencyKey();
  }

  cancel(): void {
    const target = this.cancelTarget();
    const f = this.cancelForm();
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
    this.api.cancelCommand(target.id, f.reason.trim(), f.stepUp.trim(), this.cancelKey).subscribe({
      next: (command) => {
        this.busy.set(false);
        this.cancelKey = '';
        this.cancelTarget.set(null);
        this.info.set('Commande annulée.');
        this.api.getCommand(command.id).subscribe({
          next: (fresh) => this.detail.set(fresh),
          error: () => this.detail.set(command),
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
