import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  AuditAnchorsPage,
  AuditEvent,
  AuditFilters,
  ControlApi,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDateTime, freshnessTone, isUnauthorized, shortId } from '../core/ui';

@Component({
  selector: 'cc-audit-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Audit</h1>
        <p>
          Journal append-only chaîné par empreinte, consolidé toutes éditions et corrélé par
          <code>X-Request-Id</code>.
        </p>
      </div>
      <div class="ops-actions">
        <button class="btn ghost" type="button" (click)="exportCsv()" [disabled]="exporting()">
          {{ exporting() ? 'Export…' : 'Exporter CSV' }}
        </button>
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    @if (info()) {
      <p class="alert info" role="status">{{ info() }}</p>
    }
    <p class="alert info">
      Le journal d’audit est partagé par toutes les éditions ; chaque événement porte son édition
      dans les métadonnées quand elle s’applique.
    </p>


    <section class="card">
      <h2>Ancrage signé de la chaîne</h2>
      @if (anchors(); as a) {
        <div class="ops-actions">
          <span class="badge" [class]="anchorStateTone(a.state)">Ancrage {{ anchorStateLabel(a.state) }}</span>
          <span class="badge">Tête {{ a.headSequence }}</span>
          <span class="badge">{{ a.total }} ancre(s)</span>
          <span class="badge" [class]="a.witness.configured ? 'ok' : ''">
            Témoin {{ a.witness.configured ? 'configuré' : 'désactivé' }}
          </span>
          <button class="btn ghost" type="button" (click)="exportAnchors()" [disabled]="exportingAnchors()">
            {{ exportingAnchors() ? 'Export…' : 'Exporter ancres (JSONL)' }}
          </button>
          <button class="btn ghost" type="button" (click)="loadAnchors()" [disabled]="anchorsLoading()">
            Actualiser
          </button>
        </div>
        <p class="hint">
          Chaque ancre scelle la tête du journal (séquence, empreinte, nombre d’événements) avec la clé
          Ed25519 active, chaînée par <code>prevAnchorHash</code>. Vérification hors ligne avec
          <code>/control/v1/keys/history</code> et l’export CSV du journal. Fraîcheur : {{ a.maxAgeSeconds }} s max.
        </p>
        @if (a.witness.lastError) {
          <p class="alert error" role="alert">Témoin : {{ a.witness.lastError }}</p>
        }
        @if (a.lastAnchor; as last) {
          <p class="hint">
            Dernière ancre {{ shortId(last.anchorId) }} scellée le {{ fmtDateTime(last.createdAt) }} —
            tête {{ last.headSequence }}, {{ last.eventCount }} événements, clé {{ last.keyId }},
            déclencheur {{ last.trigger === 'MANUAL' ? 'manuel' : 'planifié' }}.
          </p>
        }
        @if (a.items.length === 0) {
          <p class="empty">Aucune ancre scellée pour le moment.</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>#</th>
                  <th>Horodatage</th>
                  <th>Tête</th>
                  <th>Événements</th>
                  <th>Déclencheur</th>
                  <th>Ancre</th>
                  <th>Clé</th>
                </tr>
              </thead>
              <tbody>
                @for (anchor of a.items; track anchor.anchorId) {
                  <tr>
                    <td class="mono">{{ anchor.sequence }}</td>
                    <td>{{ fmtDateTime(anchor.createdAt) }}</td>
                    <td class="mono">{{ anchor.headSequence }} · {{ shortId(anchor.headHash) }}</td>
                    <td class="mono">{{ anchor.eventCount }}</td>
                    <td>
                      <span class="badge">{{ anchor.trigger === 'MANUAL' ? 'Manuel' : 'Planifié' }}</span>
                      @if (anchor.reason) {
                        <div class="muted small">{{ anchor.reason }}</div>
                      }
                    </td>
                    <td class="mono small">{{ shortId(anchor.anchorHash) }}</td>
                    <td class="mono small">{{ anchor.keyId }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      } @else {
        <p class="empty">{{ anchorsLoading() ? 'Chargement…' : 'Ancrage indisponible.' }}</p>
      }
      @if (canAdmin()) {
        <form class="ops-form" (ngSubmit)="sealAnchor()">
          <div class="field">
            <label for="anchor-reason">Motif du scellement manuel</label>
            <input
              id="anchor-reason"
              name="anchorReason"
              maxlength="500"
              placeholder="Clôture mensuelle, contrôle avant sauvegarde…"
              [ngModel]="anchorReason()"
              (ngModelChange)="anchorReason.set($event)"
            />
          </div>
          <div class="field">
            <label for="anchor-step-up">Code TOTP (6 chiffres)</label>
            <input
              id="anchor-step-up"
              name="anchorStepUp"
              maxlength="6"
              inputmode="numeric"
              autocomplete="one-time-code"
              [ngModel]="anchorStepUp()"
              (ngModelChange)="anchorStepUp.set($event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="anchorsLoading()">Sceller une ancre</button>
          </div>
        </form>
      }
    </section>

    <section class="card">
      <h2>Filtres</h2>
      <form class="ops-form" (ngSubmit)="applyFilters()">
        <div class="field">
          <label for="audit-target-type">Type de cible</label>
          <input
            id="audit-target-type"
            name="auditTargetType"
            maxlength="40"
            placeholder="INSTALLATION"
            [ngModel]="targetType()"
            (ngModelChange)="targetType.set($event)"
          />
        </div>
        <div class="field">
          <label for="audit-target-id">Identifiant de cible</label>
          <input
            id="audit-target-id"
            name="auditTargetId"
            maxlength="128"
            placeholder="UUID de l’installation"
            [ngModel]="targetId()"
            (ngModelChange)="targetId.set($event)"
          />
        </div>
        <div class="field">
          <label for="audit-action">Action</label>
          <input
            id="audit-action"
            name="auditAction"
            maxlength="80"
            placeholder="RUNTIME_BOOTSTRAP_PULLED"
            [ngModel]="action()"
            (ngModelChange)="action.set($event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="loading()">Filtrer</button>
          <button class="btn ghost" type="button" (click)="clearFilters()" [disabled]="loading()">Effacer</button>
        </div>
      </form>
      <p class="hint">
        Filtres serveur appliqués avant la pagination : la cible (type requis dès que l’identifiant est
        renseigné) et l’action, en majuscules. L’export CSV reprend les filtres actifs, par séquence
        croissante, avec les champs du chaînage (métadonnées canoniques, prevHash, hash).
      </p>
    </section>

    <section class="card">
      <h2>Événements ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucun événement.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>#</th>
                <th>Horodatage</th>
                <th>Acteur</th>
                <th>Action</th>
                <th>Cible</th>
                <th>Métadonnées</th>
                <th>Corrélation</th>
              </tr>
            </thead>
            <tbody>
              @for (e of items(); track e.id) {
                <tr>
                  <td class="mono">{{ e.sequence }}</td>
                  <td>{{ fmtDateTime(e.occurredAt) }}</td>
                  <td>
                    <span class="badge">{{ e.actorType }}</span>
                    <div class="mono muted small">{{ shortId(e.actorId) }}</div>
                  </td>
                  <td>
                    <strong class="mono">{{ e.action }}</strong>
                  </td>
                  <td>
                    {{ e.targetType || '—' }}
                    <div class="mono muted small">{{ shortId(e.targetId) }}</div>
                  </td>
                  <td class="mono small">{{ metaText(e) }}</td>
                  <td class="mono muted small">{{ shortId(e.correlationId) }}</td>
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
  `,
})
export class AuditPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly items = signal<AuditEvent[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly targetType = signal('');
  readonly targetId = signal('');
  readonly action = signal('');
  private readonly filters = signal<AuditFilters>({});
  readonly exporting = signal(false);
  readonly info = signal('');
  readonly anchors = signal<AuditAnchorsPage | null>(null);
  readonly anchorsLoading = signal(false);
  readonly exportingAnchors = signal(false);
  readonly anchorReason = signal('');
  readonly anchorStepUp = signal('');

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;

  constructor() {
    this.reload();
    this.loadAnchors();
  }

  canAdmin(): boolean {
    return this.auth.permissions().includes('admin');
  }

  anchorStateTone(state: string): string {
    return freshnessTone(state);
  }

  anchorStateLabel(state: string): string {
    switch (state) {
      case 'FRESH':
        return 'frais';
      case 'STALE':
        return 'en retard';
      case 'NONE':
        return 'absent';
      default:
        return state;
    }
  }

  loadAnchors(): void {
    this.anchorsLoading.set(true);
    this.error.set('');
    this.api.listAuditAnchors().subscribe({
      next: (page) => {
        this.anchors.set(page);
        this.anchorsLoading.set(false);
      },
      error: (err) => {
        this.anchorsLoading.set(false);
        this.fail(err);
      },
    });
  }

  sealAnchor(): void {
    if (this.anchorsLoading()) {
      return;
    }
    const reason = this.anchorReason().trim();
    const stepUp = this.anchorStepUp().trim();
    if (reason.length < 8) {
      this.error.set('Le motif doit contenir au moins 8 caractères.');
      return;
    }
    if (!/^[0-9]{6}$/.test(stepUp)) {
      this.error.set('Le code TOTP (6 chiffres) est obligatoire.');
      return;
    }
    this.anchorsLoading.set(true);
    this.error.set('');
    this.info.set('');
    this.api.sealAuditAnchor(reason, stepUp, newIdempotencyKey()).subscribe({
      next: (anchor) => {
        this.anchorsLoading.set(false);
        this.anchorReason.set('');
        this.anchorStepUp.set('');
        this.info.set(
          'Ancre scellée : tête ' + anchor.headSequence + ', ' + anchor.eventCount + ' événements (journalisée et rejouable).',
        );
        this.loadAnchors();
        this.reload();
      },
      error: (err) => {
        this.anchorsLoading.set(false);
        this.fail(err);
      },
    });
  }

  exportAnchors(): void {
    if (this.exportingAnchors()) {
      return;
    }
    this.exportingAnchors.set(true);
    this.error.set('');
    this.info.set('');
    this.api.auditAnchorsExport().subscribe({
      next: (jsonl) => {
        this.exportingAnchors.set(false);
        const blob = new Blob([jsonl], { type: 'application/x-ndjson;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = 'audit-anchors-' + new Date().toISOString().slice(0, 10) + '.jsonl';
        link.click();
        URL.revokeObjectURL(url);
        this.info.set('Ancres exportées en JSONL (vérifiables hors ligne avec les clés publiques publiées).');
      },
      error: (err) => {
        this.exportingAnchors.set(false);
        this.fail(err);
      },
    });
  }

  metaText(e: AuditEvent): string {
    const entries = Object.entries(e.metadata ?? {});
    if (entries.length === 0) {
      return '—';
    }
    return entries
      .map(([k, v]) => k + '=' + (typeof v === 'string' ? v : JSON.stringify(v)))
      .join(' · ');
  }

  applyFilters(): void {
    this.filters.set({
      targetType: this.targetType().trim() || null,
      targetId: this.targetId().trim() || null,
      action: this.action().trim() || null,
    });
    this.reload();
  }

  clearFilters(): void {
    this.targetType.set('');
    this.targetId.set('');
    this.action.set('');
    this.filters.set({});
    this.reload();
  }

  exportCsv(): void {
    if (this.exporting()) {
      return;
    }
    this.exporting.set(true);
    this.error.set('');
    this.info.set('');
    this.api.auditExportCsv(this.filters()).subscribe({
      next: (csv) => {
        this.exporting.set(false);
        const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = 'audit-export-' + new Date().toISOString().slice(0, 10) + '.csv';
        link.click();
        URL.revokeObjectURL(url);
        this.info.set('Journal d’audit exporté (lecture seule, export audité, intégrité vérifiable hors ligne).');
      },
      error: (err) => {
        this.exporting.set(false);
        this.fail(err);
      },
    });
  }

  reload(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.listAudit(null, 100, this.filters()).subscribe({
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
    this.api.listAudit(cursor, 100, this.filters()).subscribe({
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

  private fail(err: unknown): void {
    if (isUnauthorized(err)) {
      this.auth.clear();
      void this.router.navigateByUrl('/login');
      return;
    }
    this.error.set(problemMessage(err));
  }
}
