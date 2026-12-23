import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ControlApi,
  SupervisionConnection,
  SupervisionOperation,
  SupervisionOverview,
  SupervisionThresholds,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import {
  connectionStateTone,
  fmtAgeSeconds,
  fmtDateTime,
  fmtDurationMs,
  fmtLatencySeconds,
  healthTone,
  isUnauthorized,
  riskTone,
  severityTone,
  shortId,
} from '../core/ui';

@Component({
  selector: 'cc-supervision-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Supervision</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — vue de lecture dérivée des installations, commandes et opérations existantes. Le CC
          observe et alerte ; Commander demeure le moteur d’exécution.
        </p>
      </div>
      <div class="ops-actions">
        <button class="btn ghost" type="button" (click)="reloadAll()" [disabled]="loadingOverview()">
          Actualiser
        </button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }

    @if (overview(); as ov) {
      <div class="kpi-grid">
        <article class="metric-card">
          <div class="metric-head">
            <h2>Connexions</h2>
            <span [class]="badgeClass(ov.connections.byState['OFFLINE'] > 0 ? 'danger' : 'ok')">
              {{ ov.connections.byState['OFFLINE'] > 0 ? ov.connections.byState['OFFLINE'] + ' hors ligne' : 'Aucune hors ligne' }}
            </span>
          </div>
          <div class="metric-value">
            {{ ov.connections.active }}<small>actives / {{ ov.connections.total }} installations · {{ ov.connections.revoked }} révoquées</small>
          </div>
          <div class="meter" aria-label="Répartition des états de connexion">
            @for (k of keys(ov.connections.byState); track k) {
              <span [class]="'seg ' + stateSegClass(k)" [style.width.%]="segmentWidth(ov.connections.byState[k], ov.connections.total)"></span>
            }
          </div>
          <div class="chips">
            @for (k of keys(ov.connections.byState); track k) {
              <span [class]="badgeClass(connectionStateTone(k))">{{ k }} · {{ ov.connections.byState[k] }}</span>
            }
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Santé déclarée</span>
              <span>{{ healthLine(ov) }}</span>
            </div>
          </div>
        </article>

        <article class="metric-card">
          <div class="metric-head">
            <h2>Commandes</h2>
            <span [class]="badgeClass(failureTone(ov.commands.failureRatePercent))">
              {{ ov.commands.open }} en cours
            </span>
          </div>
          <div class="metric-value">
            {{ ov.commands.total }}<small>émises · {{ ov.commands.completed }} terminées</small>
          </div>
          <div class="meter" [title]="'Taux d’échec ' + rateLabel(ov.commands.failureRatePercent)">
            <span
              [class]="'seg ' + (failureTone(ov.commands.failureRatePercent) || 'edition')"
              [style.width.%]="failureWidth(ov.commands.failureRatePercent)"
            ></span>
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Taux d’échec (terminées)</span>
              <span><strong>{{ rateLabel(ov.commands.failureRatePercent) }}</strong></span>
            </div>
            <div class="metric-row">
              <span>Latence moyenne livraison</span>
              <span>{{ fmtLatencySeconds(ov.commands.averageDeliverySeconds) }}</span>
            </div>
            <div class="metric-row">
              <span>Latence moyenne exécution</span>
              <span>{{ fmtLatencySeconds(ov.commands.averageCompletionSeconds) }}</span>
            </div>
            <div class="metric-row">
              <span>Dernières 24 h</span>
              <span>{{ last24hLine(ov) }}</span>
            </div>
          </div>
        </article>

        <article class="metric-card">
          <div class="metric-head">
            <h2>Opérations</h2>
            <span class="badge edition">{{ ov.operations.last24h }} sur 24 h</span>
          </div>
          <div class="metric-value">
            {{ ov.operations.total }}<small>opérations tracées</small>
          </div>
          <div class="chips">
            @for (k of keys(ov.operations.byRiskLevel); track k) {
              <span [class]="badgeClass(riskTone(k))">{{ k }} · {{ ov.operations.byRiskLevel[k] }}</span>
            }
          </div>
          <div class="metric-rows">
            @for (t of topOperationTypes(ov); track t.type) {
              <div class="metric-row">
                <span class="mono">{{ t.type }}</span>
                <span>{{ t.count }}</span>
              </div>
            }
          </div>
        </article>
      </div>

      <section class="card">
        <div class="card-head">
          <h2>Alertes ({{ ov.alerts.length }})</h2>
          <div class="chips">
            <span class="badge danger">CRITICAL · {{ alertCount(ov, 'CRITICAL') }}</span>
            <span class="badge warn">WARN · {{ alertCount(ov, 'WARN') }}</span>
            <span class="badge edition">INFO · {{ alertCount(ov, 'INFO') }}</span>
          </div>
        </div>
        @if (ov.alerts.length === 0) {
          <p class="empty">Aucune alerte sur ce périmètre.</p>
        } @else {
          <div class="severity-list">
            @for (a of ov.alerts; track a.code + a.subjectId) {
              <div [class]="'severity-item ' + a.severity">
                <span [class]="badgeClass(severityTone(a.severity))">{{ a.severity }}</span>
                <span class="mono">{{ a.code }}</span>
                <span class="subject">{{ a.subjectLabel }}</span>
                <span class="muted small mono">{{ a.subjectType }} · {{ shortId(a.subjectId) }}</span>
                <span class="when">{{ fmtDateTime(a.observedAt) }}</span>
              </div>
            }
          </div>
        }
      </section>

      @defer (on viewport) {
      <section class="card">
        <h2>Activité des commandes (7 jours, UTC)</h2>
        <div class="bar-legend">
          <span><i class="dot issued"></i>Émises</span>
          <span><i class="dot ok"></i>Réussies</span>
          <span><i class="dot danger"></i>Échouées</span>
          <span class="muted">cumul du jour : émises / réussies / échouées</span>
        </div>
        <div class="bars">
          @for (d of ov.commands.daily; track d.day) {
            <div class="bar-row">
              <span class="bar-day">{{ d.day.slice(5) }}</span>
              <div class="bar-tracks">
                <div class="bar-track" [title]="'Émises : ' + d.issued">
                  <span class="bar issued" [style.width.%]="barWidth(d.issued)"></span>
                </div>
                <div class="bar-track" [title]="'Réussies : ' + d.succeeded">
                  <span class="bar ok" [style.width.%]="barWidth(d.succeeded)"></span>
                </div>
                <div class="bar-track" [title]="'Échouées : ' + d.failed">
                  <span class="bar danger" [style.width.%]="barWidth(d.failed)"></span>
                </div>
              </div>
              <span class="bar-nums">{{ d.issued }} / {{ d.succeeded }} / {{ d.failed }}</span>
            </div>
          }
        </div>
        <p class="hint">
          Expirées : {{ sumDaily(ov, 'expired') }} · annulées : {{ sumDaily(ov, 'cancelled') }} sur la fenêtre.
        </p>
      </section>
      } @placeholder {
        <section class="card"><p class="empty">Activité des commandes chargée à l’affichage…</p></section>
      }

      <section class="card">
        <div class="card-head">
          <h2>Connexions ({{ connections().length }})</h2>
          <div class="filter-row">
            <label for="sup-state">État</label>
            <select id="sup-state" name="state" [ngModel]="connState()" (ngModelChange)="onStateChange($event)">
              <option value="">Tous les états</option>
              <option value="ONLINE">ONLINE</option>
              <option value="STALE">STALE</option>
              <option value="OFFLINE">OFFLINE</option>
              <option value="NEVER">NEVER</option>
              <option value="REVOKED">REVOKED</option>
            </select>
          </div>
        </div>
        <p class="hint">
          Dérivé du dernier contact (heartbeat, télémétrie, registre) et du statut d’installation.
          @if (thresholds(); as th) {
            <strong>ONLINE</strong> ≤ {{ th.staleAfterSeconds }} s, <strong>STALE</strong> ≤
            {{ th.offlineAfterSeconds }} s, au-delà <strong>OFFLINE</strong> ; sans contact =
            <strong>NEVER</strong> ; installation révoquée = <strong>REVOKED</strong>.
          }
        </p>
        @if (connections().length === 0) {
          <p class="empty">{{ loadingConnections() ? 'Chargement…' : 'Aucune connexion pour ce filtre.' }}</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Installation</th>
                  <th>État</th>
                  <th>Santé</th>
                  <th>Version</th>
                  <th>Dernier contact</th>
                  <th>Télémétrie</th>
                  <th>Registre</th>
                </tr>
              </thead>
              <tbody>
                @for (c of connections(); track c.installationId) {
                  <tr>
                    <td>
                      <strong>{{ c.instanceName }}</strong>
                      <div class="small muted">
                        {{ c.customerName }} · <span class="badge edition">{{ c.editionCode }}</span>
                      </div>
                      <div class="small muted mono">{{ shortId(c.installationId) }} · {{ c.installationStatus }}</div>
                    </td>
                    <td>
                      <span [class]="badgeClass(connectionStateTone(c.state))">{{ c.state }}</span>
                    </td>
                    <td>
                      <span [class]="badgeClass(healthTone(c.health))">{{ c.health }}</span>
                    </td>
                    <td>
                      {{ c.appVersion || '—' }}
                      @if (c.clockSkewMs !== null && c.clockSkewMs !== undefined) {
                        <div class="small muted">dérive {{ c.clockSkewMs }} ms</div>
                      }
                    </td>
                    <td>
                      {{ fmtDateTime(c.lastContactAt) }}
                      <div class="small muted">
                        {{ c.ageSeconds !== null && c.ageSeconds !== undefined ? fmtAgeSeconds(c.ageSeconds) : 'aucun contact' }}
                      </div>
                    </td>
                    <td>{{ fmtDateTime(c.telemetryReceivedAt) }}</td>
                    <td>{{ fmtDateTime(c.registryReceivedAt) }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          @if (connectionsCursor()) {
            <div class="ops-actions">
              <button
                class="btn ghost small"
                id="sup-connections-more"
                type="button"
                (click)="loadMoreConnections()"
                [disabled]="loadingConnections()"
              >
                Charger plus
              </button>
            </div>
          }
        }
      </section>

      @defer (on viewport) {
      <section class="card">
        <div class="card-head">
          <h2>Historique des opérations ({{ operations().length }})</h2>
          <div class="filter-row">
            <label for="sup-risk">Risque</label>
            <select id="sup-risk" name="risk" [ngModel]="opRisk()" (ngModelChange)="onRiskChange($event)">
              <option value="">Tous</option>
              <option value="L0">L0</option>
              <option value="L1">L1</option>
              <option value="L2">L2</option>
              <option value="L3">L3</option>
            </select>
            <label for="sup-type">Type</label>
            <select id="sup-type" name="type" [ngModel]="opType()" (ngModelChange)="onTypeChange($event)">
              <option value="">Tous les types</option>
              @for (t of operationTypes(); track t) {
                <option [value]="t">{{ t }}</option>
              }
            </select>
          </div>
        </div>
        <p class="hint">
          Journal en lecture seule des opérations tracées (audit + idempotence). Le rattachement à une
          édition provient de la cible ; les opérations sans édition (clients, tenants, composants) sont
          exclues lorsque le filtre d’édition est actif.
        </p>
        @if (operations().length === 0) {
          <p class="empty">{{ loadingOperations() ? 'Chargement…' : 'Aucune opération pour ces filtres.' }}</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Opération</th>
                  <th>Cible</th>
                  <th>Risque</th>
                  <th>Demandée</th>
                  <th>Exécution</th>
                  <th>Motif</th>
                  <th>Durée</th>
                </tr>
              </thead>
              <tbody>
                @for (o of operations(); track o.id) {
                  <tr>
                    <td>
                      <strong class="mono">{{ o.operationType }}</strong>
                      <div class="small muted mono">{{ shortId(o.id) }} · {{ o.requestedBy ? shortId(o.requestedBy) : '—' }}</div>
                    </td>
                    <td>
                      <span class="mono">{{ o.targetType }}</span>
                      <div class="small muted mono">{{ shortId(o.targetId) }}</div>
                      @if (o.editionCode) {
                        <span class="badge edition">{{ o.editionCode }}</span>
                      }
                    </td>
                    <td>
                      <span [class]="badgeClass(riskTone(o.riskLevel))">{{ o.riskLevel }}</span>
                    </td>
                    <td>{{ fmtDateTime(o.requestedAt) }}</td>
                    <td>
                      {{ o.executionState }}
                      <div class="small muted">
                        {{ o.approvalState }}
                        @if (o.completedAt) {
                          · {{ fmtDateTime(o.completedAt) }}
                        }
                      </div>
                    </td>
                    <td>{{ o.reason || '—' }}</td>
                    <td>{{ fmtDurationMs(o.durationMs) }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          @if (operationsCursor()) {
            <div class="ops-actions">
              <button
                class="btn ghost small"
                id="sup-operations-more"
                type="button"
                (click)="loadMoreOperations()"
                [disabled]="loadingOperations()"
              >
                Charger plus
              </button>
            </div>
          }
        }
      </section>
      } @placeholder {
        <section class="card"><p class="empty">Historique des opérations chargé à l’affichage…</p></section>
      }

      <p class="hint">
        Instantané généré le {{ fmtDateTime(ov.generatedAt) }} — lecture seule, aucune écriture ni
        propagation vers le Runtime.
      </p>
    } @else if (!error()) {
      <p class="empty">Chargement de la supervision…</p>
    }
  `,
})
export class SupervisionPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly overview = signal<SupervisionOverview | null>(null);
  readonly thresholds = signal<SupervisionThresholds | null>(null);
  readonly connections = signal<SupervisionConnection[]>([]);
  readonly connectionsCursor = signal<string | null>(null);
  readonly operations = signal<SupervisionOperation[]>([]);
  readonly operationsCursor = signal<string | null>(null);
  readonly connState = signal('');
  readonly opRisk = signal('');
  readonly opType = signal('');
  readonly loadingOverview = signal(false);
  readonly loadingConnections = signal(false);
  readonly loadingOperations = signal(false);
  readonly error = signal('');

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly connectionStateTone = connectionStateTone;
  protected readonly healthTone = healthTone;
  protected readonly severityTone = severityTone;
  protected readonly riskTone = riskTone;
  protected readonly fmtAgeSeconds = fmtAgeSeconds;
  protected readonly fmtLatencySeconds = fmtLatencySeconds;
  protected readonly fmtDurationMs = fmtDurationMs;

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));
  readonly operationTypes = computed(() => Object.keys(this.overview()?.operations.byType ?? {}));

  constructor() {
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.connState.set('');
        this.opRisk.set('');
        this.opType.set('');
        this.reloadAll(selected);
      });
    });
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  keys(record: Record<string, number>): string[] {
    return Object.keys(record ?? {});
  }

  alertCount(ov: SupervisionOverview, severity: string): number {
    return ov.alerts.filter((a) => a.severity === severity).length;
  }

  healthLine(ov: SupervisionOverview): string {
    return this.keys(ov.connections.byHealth)
      .map((k) => `${k} ${ov.connections.byHealth[k]}`)
      .join(' · ');
  }

  last24hLine(ov: SupervisionOverview): string {
    const w = ov.commands.last24h;
    return `${w['ISSUED'] ?? 0} émises · ${w['SUCCEEDED'] ?? 0} réussies · ${w['FAILED'] ?? 0} échouées · ${w['EXPIRED'] ?? 0} expirées`;
  }

  topOperationTypes(ov: SupervisionOverview): { type: string; count: number }[] {
    return Object.entries(ov.operations.byType)
      .slice(0, 5)
      .map(([type, count]) => ({ type, count }));
  }

  stateSegClass(state: string): string {
    switch (state) {
      case 'ONLINE':
        return 'ok';
      case 'STALE':
        return 'warn';
      case 'OFFLINE':
        return 'danger';
      case 'NEVER':
        return 'edition';
      default:
        return 'revoked';
    }
  }

  segmentWidth(count: number, total: number): number {
    return total > 0 ? Math.round((count * 1000) / total) / 10 : 0;
  }

  failureTone(rate: number | null | undefined): string {
    if (rate === null || rate === undefined) {
      return '';
    }
    if (rate <= 5) {
      return 'ok';
    }
    if (rate <= 20) {
      return 'warn';
    }
    return 'danger';
  }

  rateLabel(rate: number | null | undefined): string {
    return rate === null || rate === undefined ? '—' : rate + ' %';
  }

  failureWidth(rate: number | null | undefined): number {
    if (rate === null || rate === undefined) {
      return 0;
    }
    const clamped = Math.max(0, Math.min(100, rate));
    return clamped > 0 ? Math.max(3, clamped) : 0;
  }

  barWidth(count: number): number {
    const daily = this.overview()?.commands.daily ?? [];
    const max = Math.max(1, ...daily.map((d) => Math.max(d.issued, d.succeeded, d.failed, d.expired, d.cancelled)));
    return count <= 0 ? 0 : Math.max(3, Math.round((count * 100) / max));
  }

  sumDaily(ov: SupervisionOverview, field: 'expired' | 'cancelled'): number {
    return ov.commands.daily.reduce((acc, d) => acc + d[field], 0);
  }

  reloadAll(edition: string | null = this.editions.selected() || null): void {
    this.error.set('');
    this.loadOverview(edition);
    this.reloadConnections(edition);
    this.reloadOperations(edition);
  }

  private overviewSeq = 0;

  private loadOverview(edition: string | null): void {
    const seq = ++this.overviewSeq;
    this.loadingOverview.set(true);
    this.api.getSupervisionOverview(edition).subscribe({
      next: (ov) => {
        if (seq !== this.overviewSeq) {
          return;
        }
        this.overview.set(ov);
        this.thresholds.set(ov.thresholds);
        this.loadingOverview.set(false);
      },
      error: (err) => {
        if (seq !== this.overviewSeq) {
          return;
        }
        this.loadingOverview.set(false);
        this.fail(err);
      },
    });
  }

  private connectionsSeq = 0;

  private reloadConnections(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.connectionsSeq;
    this.loadingConnections.set(true);
    this.api
      .listSupervisionConnections(edition, { state: this.connState() || null }, null, 50)
      .subscribe({
        next: (page) => {
          if (seq !== this.connectionsSeq) {
            return;
          }
          this.connections.set(page.items);
          this.connectionsCursor.set(page.nextCursor ?? null);
          this.thresholds.set(page.thresholds);
          this.loadingConnections.set(false);
        },
        error: (err) => {
          if (seq !== this.connectionsSeq) {
            return;
          }
          this.loadingConnections.set(false);
          this.fail(err);
        },
      });
  }

  loadMoreConnections(): void {
    const cursor = this.connectionsCursor();
    if (!cursor || this.loadingConnections()) {
      return;
    }
    const seq = this.connectionsSeq;
    this.loadingConnections.set(true);
    this.api
      .listSupervisionConnections(
        this.editions.selected() || null,
        { state: this.connState() || null },
        cursor,
        50,
      )
      .subscribe({
        next: (page) => {
          if (seq !== this.connectionsSeq) {
            return;
          }
          this.connections.update((rows) => [...rows, ...page.items]);
          this.connectionsCursor.set(page.nextCursor ?? null);
          this.loadingConnections.set(false);
        },
        error: (err) => {
          if (seq !== this.connectionsSeq) {
            return;
          }
          this.loadingConnections.set(false);
          this.fail(err);
        },
      });
  }

  onStateChange(state: string): void {
    this.connState.set(state);
    this.reloadConnections();
  }

  private operationsSeq = 0;

  private reloadOperations(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.operationsSeq;
    this.loadingOperations.set(true);
    this.api
      .listSupervisionOperations(
        edition,
        { type: this.opType() || null, riskLevel: this.opRisk() || null },
        null,
        50,
      )
      .subscribe({
        next: (page) => {
          if (seq !== this.operationsSeq) {
            return;
          }
          this.operations.set(page.items);
          this.operationsCursor.set(page.nextCursor ?? null);
          this.loadingOperations.set(false);
        },
        error: (err) => {
          if (seq !== this.operationsSeq) {
            return;
          }
          this.loadingOperations.set(false);
          this.fail(err);
        },
      });
  }

  loadMoreOperations(): void {
    const cursor = this.operationsCursor();
    if (!cursor || this.loadingOperations()) {
      return;
    }
    const seq = this.operationsSeq;
    this.loadingOperations.set(true);
    this.api
      .listSupervisionOperations(
        this.editions.selected() || null,
        { type: this.opType() || null, riskLevel: this.opRisk() || null },
        cursor,
        50,
      )
      .subscribe({
        next: (page) => {
          if (seq !== this.operationsSeq) {
            return;
          }
          this.operations.update((rows) => [...rows, ...page.items]);
          this.operationsCursor.set(page.nextCursor ?? null);
          this.loadingOperations.set(false);
        },
        error: (err) => {
          if (seq !== this.operationsSeq) {
            return;
          }
          this.loadingOperations.set(false);
          this.fail(err);
        },
      });
  }

  onRiskChange(risk: string): void {
    this.opRisk.set(risk);
    this.reloadOperations();
  }

  onTypeChange(type: string): void {
    this.opType.set(type);
    this.reloadOperations();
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
