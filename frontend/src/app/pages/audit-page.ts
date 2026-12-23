import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { Router } from '@angular/router';
import { AuditEvent, ControlApi } from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDateTime, isUnauthorized, shortId } from '../core/ui';

@Component({
  selector: 'cc-audit-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [],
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
        <button class="btn ghost" type="button" (click)="reload()" [disabled]="loading()">Actualiser</button>
      </div>
    </section>

    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    <p class="alert info">
      Le journal d’audit est partagé par toutes les éditions ; chaque événement porte son édition
      dans les métadonnées quand elle s’applique.
    </p>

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

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;

  constructor() {
    this.reload();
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

  reload(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.listAudit(null, 100).subscribe({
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
    this.api.listAudit(cursor, 100).subscribe({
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
