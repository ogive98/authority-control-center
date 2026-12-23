import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ControlApi, Edition, ReleaseView, newIdempotencyKey } from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import { fmtDateTime, isUnauthorized, releaseTone, shortId } from '../core/ui';

interface ReleaseForm {
  editionCode: string;
  version: string;
  channel: string;
  minSupportedVersion: string;
  notes: string;
  artifactsText: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

interface PublishArtifact {
  name: string;
  sha256: string;
  platform?: string;
  url?: string;
}

const EMPTY_RELEASE: ReleaseForm = {
  editionCode: '',
  version: '',
  channel: 'STABLE',
  minSupportedVersion: '',
  notes: '',
  artifactsText: '',
  reason: '',
  stepUp: '',
};
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };

@Component({
  selector: 'cc-releases-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Releases</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — manifestes de release signés Ed25519 (version, canal, artéfacts avec empreinte SHA-256,
          provenance). Gouvernance seule : aucun déploiement ni mise à jour distante n’est exécuté.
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
      <h2>Publier un manifeste de release</h2>
      <p class="hint">
        Opération L2 idempotente : motif, code TOTP et clé d’idempotence requis. Un même couple
        édition / version / canal ne peut être publié deux fois (409). Le manifeste est signé
        Ed25519 et servi aux agents par pull (canal STABLE par défaut).
      </p>
      <form class="ops-form" (ngSubmit)="publish()">
        <div class="field">
          <label for="rel-edition">Édition</label>
          <select
            id="rel-edition"
            name="editionCode"
            [ngModel]="form().editionCode"
            (ngModelChange)="patch('editionCode', $event)"
          >
            <option value="">Toutes éditions (any)</option>
            @for (e of activeEditions(); track e.code) {
              <option [value]="e.code">{{ e.label }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="rel-version">Version * (semver, ex. 1.0.15)</label>
          <input
            id="rel-version"
            name="version"
            maxlength="40"
            required
            [ngModel]="form().version"
            (ngModelChange)="patch('version', $event)"
          />
        </div>
        <div class="field">
          <label for="rel-channel">Canal *</label>
          <select id="rel-channel" name="channel" [ngModel]="form().channel" (ngModelChange)="patch('channel', $event)">
            <option value="STABLE">STABLE</option>
            <option value="BETA">BETA</option>
          </select>
        </div>
        <div class="field">
          <label for="rel-min">Version minimale supportée (optionnel, semver)</label>
          <input
            id="rel-min"
            name="minSupportedVersion"
            maxlength="40"
            [ngModel]="form().minSupportedVersion"
            (ngModelChange)="patch('minSupportedVersion', $event)"
          />
        </div>
        <div class="field full">
          <label for="rel-notes">Notes de version (optionnel, 1000 caractères max.)</label>
          <textarea
            id="rel-notes"
            name="notes"
            rows="2"
            maxlength="1000"
            [ngModel]="form().notes"
            (ngModelChange)="patch('notes', $event)"
          ></textarea>
        </div>
        <div class="field full">
          <label for="rel-artifacts">Artéfacts * (un par ligne : nom | sha256 | plateforme | url)</label>
          <textarea
            id="rel-artifacts"
            name="artifactsText"
            rows="3"
            required
            placeholder="AuthorityPro-Setup.exe | 64 caractères hexadécimaux | WINDOWS | https://…"
            [ngModel]="form().artifactsText"
            (ngModelChange)="patch('artifactsText', $event)"
          ></textarea>
          <span class="hint">
            Plateforme parmi WINDOWS, LINUX, MACOS, ANY (défaut ANY) ; url https facultative. 1 à 20
            artéfacts, noms uniques.
          </span>
        </div>
        <div class="field">
          <label for="rel-reason">Motif * (8 caractères min.)</label>
          <input
            id="rel-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="form().reason"
            (ngModelChange)="patch('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="rel-stepup">Code TOTP *</label>
          <input
            id="rel-stepup"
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
          <button class="btn" id="rel-submit" type="submit" [disabled]="busy()">
            {{ busy() ? 'Publication…' : 'Publier le manifeste' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <div class="ops-head">
        <h2>Manifestes ({{ items().length }})</h2>
        <div class="ops-actions">
          <select
            id="rel-f-channel"
            name="filterChannel"
            aria-label="Filtrer par canal"
            [ngModel]="filterChannel()"
            (ngModelChange)="setFilterChannel($event)"
          >
            <option value="">Tous canaux</option>
            <option value="STABLE">STABLE</option>
            <option value="BETA">BETA</option>
          </select>
          <select
            id="rel-f-status"
            name="filterStatus"
            aria-label="Filtrer par statut"
            [ngModel]="filterStatus()"
            (ngModelChange)="setFilterStatus($event)"
          >
            <option value="">Tous statuts</option>
            <option value="PUBLISHED">PUBLISHED</option>
            <option value="REVOKED">REVOKED</option>
          </select>
        </div>
      </div>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucun manifeste pour ce périmètre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Version</th>
                <th>Édition</th>
                <th>Canal</th>
                <th>Statut</th>
                <th>Artéfacts</th>
                <th>Publié le</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (r of items(); track r.id) {
                <tr [class.selected]="detail()?.id === r.id">
                  <td>
                    <strong>{{ r.version }}</strong>
                    <div class="mono muted small">{{ shortId(r.id) }}</div>
                  </td>
                  <td>
                    @if (r.editionCode) {
                      <span class="badge edition">{{ editions.label(r.editionCode) }}</span>
                    } @else {
                      <span class="badge">Toutes éditions</span>
                    }
                  </td>
                  <td>
                    <span class="badge">{{ r.channel }}</span>
                  </td>
                  <td>
                    <span [class]="badgeClass(releaseTone(r.status))">{{ r.status }}</span>
                  </td>
                  <td>{{ r.artifacts.length }}</td>
                  <td>{{ fmtDateTime(r.publishedAt) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="open(r)">Détail</button>
                    @if (r.status === 'PUBLISHED') {
                      <button class="btn danger small" type="button" (click)="pickRevoke(r)">Révoquer</button>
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
        <h2>Révoquer le manifeste {{ target.version }} — {{ target.channel }}</h2>
        <p class="hint">
          Un manifeste révoqué n’est plus servi aux agents par pull (il garde son enregistrement et
          ses événements). Opération L2 idempotente.
        </p>
        <form class="ops-form" (ngSubmit)="revoke()">
          <div class="field">
            <label for="relr-reason">Motif * (8 caractères min.)</label>
            <input
              id="relr-reason"
              name="revokeReason"
              maxlength="500"
              required
              [ngModel]="revokeForm().reason"
              (ngModelChange)="patchRevoke('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="relr-stepup">Code TOTP *</label>
            <input
              id="relr-stepup"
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
            <button class="btn ghost" type="button" (click)="revokeTarget.set(null)">Fermer</button>
          </div>
        </form>
      </section>
    }

    @if (detail(); as r) {
      <section class="card">
        <div class="ops-head">
          <div>
            <h2>Manifeste {{ r.version }} — {{ r.channel }}</h2>
            <p class="hint">
              <span class="mono">{{ r.id }}</span>
            </p>
          </div>
          <div class="ops-actions">
            <span [class]="badgeClass(releaseTone(r.status))">{{ r.status }}</span>
            <button class="btn ghost small" type="button" (click)="detail.set(null)">Fermer</button>
          </div>
        </div>
        <dl class="detail-grid">
          <div>
            <dt>Édition</dt>
            <dd>
              @if (r.editionCode) {
                <span class="badge edition">{{ editions.label(r.editionCode) }}</span>
              } @else {
                <span class="badge">Toutes éditions</span>
              }
            </dd>
          </div>
          <div>
            <dt>Version</dt>
            <dd>{{ r.version }}</dd>
          </div>
          <div>
            <dt>Canal</dt>
            <dd>{{ r.channel }}</dd>
          </div>
          <div>
            <dt>Version minimale supportée</dt>
            <dd>{{ r.minSupportedVersion || '—' }}</dd>
          </div>
          <div>
            <dt>Publié le</dt>
            <dd>{{ fmtDateTime(r.publishedAt) }}</dd>
          </div>
          <div>
            <dt>Opération</dt>
            <dd class="mono small">{{ r.operationId }}</dd>
          </div>
          <div>
            <dt>Clé de signature</dt>
            <dd class="mono">{{ r.keyId }}</dd>
          </div>
          <div>
            <dt>Empreinte du document</dt>
            <dd class="mono small">{{ r.documentHash }}</dd>
          </div>
          <div>
            <dt>Révoqué le</dt>
            <dd>{{ fmtDateTime(r.revokedAt) }}</dd>
          </div>
          <div>
            <dt>Motif de révocation</dt>
            <dd>{{ r.revokedReason || '—' }}</dd>
          </div>
        </dl>

        @if (r.notes) {
          <h3>Notes de version</h3>
          <p>{{ r.notes }}</p>
        }

        <h3>Artéfacts ({{ r.artifacts.length }})</h3>
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Nom</th>
                <th>SHA-256</th>
                <th>Plateforme</th>
                <th>Taille</th>
                <th>URL</th>
              </tr>
            </thead>
            <tbody>
              @for (a of r.artifacts; track a.name) {
                <tr>
                  <td>
                    <strong class="mono">{{ a.name }}</strong>
                  </td>
                  <td class="mono small">{{ a.sha256 }}</td>
                  <td>
                    <span class="badge">{{ a.platform }}</span>
                  </td>
                  <td>{{ a.sizeBytes ?? '—' }}</td>
                  <td class="mono small">{{ a.url || '—' }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>

        <h3>Événements ({{ r.events?.length ?? 0 }})</h3>
        @if (!r.events || r.events.length === 0) {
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
                @for (e of r.events; track e.id) {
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
          <pre class="json">{{ pretty(r.document) }}</pre>
        </details>
      </section>
    }
  `,
})
export class ReleasesPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly items = signal<ReleaseView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly detail = signal<ReleaseView | null>(null);
  readonly form = signal<ReleaseForm>({ ...EMPTY_RELEASE });
  readonly filterChannel = signal('');
  readonly filterStatus = signal('');
  readonly revokeTarget = signal<ReleaseView | null>(null);
  readonly revokeForm = signal<SecureForm>({ ...EMPTY_SECURE });
  private publishKey = '';
  private revokeKey = '';

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly shortId = shortId;
  protected readonly releaseTone = releaseTone;

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));

  readonly activeEditions = computed<Edition[]>(() =>
    this.editions.editions().filter((e) => e.status === 'ACTIVE'),
  );

  constructor() {
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.detail.set(null);
        this.revokeTarget.set(null);
        this.form.set({ ...EMPTY_RELEASE, editionCode: selected || '' });
        this.publishKey = '';
        this.reload(selected);
      });
    });
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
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

  patch(field: keyof ReleaseForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  patchRevoke(field: keyof SecureForm, value: string): void {
    this.revokeForm.update((f) => ({ ...f, [field]: value }));
  }

  setFilterChannel(value: string): void {
    this.filterChannel.set(value);
    this.reload();
  }

  setFilterStatus(value: string): void {
    this.filterStatus.set(value);
    this.reload();
  }

  private filters(): { channel: string | null; status: string | null } {
    return {
      channel: this.filterChannel() || null,
      status: this.filterStatus() || null,
    };
  }

  private reloadSeq = 0;

  reload(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.reloadSeq;
    this.loading.set(true);
    this.api.listReleases(edition, this.filters(), null, 100).subscribe({
      next: (page) => {
        if (seq !== this.reloadSeq) {
          return;
        }
        this.items.set(page.items);
        this.nextCursor.set(page.nextCursor ?? null);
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
    this.api.listReleases(this.editions.selected() || null, this.filters(), cursor, 100).subscribe({
      next: (page) => {
        if (seq !== this.reloadSeq) {
          return;
        }
        this.items.update((rows) => [...rows, ...page.items]);
        this.nextCursor.set(page.nextCursor ?? null);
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

  open(release: ReleaseView): void {
    this.error.set('');
    this.api.getRelease(release.id).subscribe({
      next: (fresh) => this.detail.set(fresh),
      error: (err) => this.fail(err),
    });
  }

  private parseArtifacts(text: string): PublishArtifact[] | null {
    const artifacts: PublishArtifact[] = [];
    for (const rawLine of text.split(/\r?\n/)) {
      const line = rawLine.trim();
      if (!line) {
        continue;
      }
      const parts = line.split('|').map((p) => p.trim());
      if (parts.length < 2 || !parts[0] || !parts[1] || parts.length > 4) {
        this.error.set(
          'Artéfact invalide : format attendu « nom | sha256 | plateforme | url » (une ligne par artéfact).',
        );
        return null;
      }
      const artifact: PublishArtifact = { name: parts[0], sha256: parts[1], platform: parts[2] || 'ANY' };
      if (parts[3]) {
        artifact.url = parts[3];
      }
      artifacts.push(artifact);
    }
    if (artifacts.length === 0 || artifacts.length > 20) {
      this.error.set('Indiquez entre 1 et 20 artéfacts.');
      return null;
    }
    return artifacts;
  }

  publish(): void {
    if (this.busy()) {
      return;
    }
    const f = this.form();
    if (!f.version.trim() || f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez la version, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    this.error.set('');
    const artifacts = this.parseArtifacts(f.artifactsText);
    if (!artifacts) {
      return;
    }
    if (!this.publishKey) {
      this.publishKey = newIdempotencyKey();
    }
    this.busy.set(true);
    this.info.set('');
    this.api
      .publishRelease(
        {
          editionCode: f.editionCode || undefined,
          version: f.version.trim(),
          channel: f.channel,
          minSupportedVersion: f.minSupportedVersion.trim() || undefined,
          notes: f.notes.trim() || undefined,
          artifacts,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.publishKey,
      )
      .subscribe({
        next: (release) => {
          this.busy.set(false);
          this.publishKey = '';
          this.form.set({ ...EMPTY_RELEASE, editionCode: f.editionCode, channel: f.channel });
          this.info.set('Manifeste ' + release.version + ' (' + release.channel + ') publié.');
          this.reload();
          this.open(release);
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickRevoke(release: ReleaseView): void {
    this.revokeTarget.set(release);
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
    this.api.revokeRelease(target.id, f.reason.trim(), f.stepUp.trim(), this.revokeKey).subscribe({
      next: (release) => {
        this.busy.set(false);
        this.revokeKey = '';
        this.revokeTarget.set(null);
        this.info.set('Manifeste ' + release.version + ' révoqué.');
        this.api.getRelease(release.id).subscribe({
          next: (fresh) => this.detail.set(fresh),
          error: () => this.detail.set(release),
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
