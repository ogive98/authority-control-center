import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ControlApi, Edition } from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import { editionTone, fmtDateTime, isUnauthorized } from '../core/ui';

interface CreateForm {
  code: string;
  label: string;
  description: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

const EMPTY_CREATE: CreateForm = { code: '', label: '', description: '', reason: '', stepUp: '' };
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };

@Component({
  selector: 'cc-editions-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Éditions AUTHORITY</h1>
        <p>
          Catalogue extensible : chaque édition (Standard, Standalone, Hybrid, Pro, Classic, …) est
          gérée depuis cette plateforme unique. Sélectionnez une édition pour naviguer dans ses
          instances et licences.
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
      <h2>Ajouter une édition</h2>
      <p class="hint">
        Le code est normalisé en minuscules ([a-z][a-z0-9-], 2 à 30 caractères). Une édition retirée
        reste visible dans l’historique mais ne peut plus accueillir de nouvelle instance.
      </p>
      <form class="ops-form" (ngSubmit)="create()">
        <div class="field">
          <label for="ed-code">Code *</label>
          <input
            id="ed-code"
            name="code"
            maxlength="30"
            placeholder="ex. campus"
            required
            [ngModel]="createForm().code"
            (ngModelChange)="patchCreate('code', $event)"
          />
        </div>
        <div class="field">
          <label for="ed-label">Libellé *</label>
          <input
            id="ed-label"
            name="label"
            maxlength="80"
            required
            [ngModel]="createForm().label"
            (ngModelChange)="patchCreate('label', $event)"
          />
        </div>
        <div class="field span2">
          <label for="ed-description">Description</label>
          <input
            id="ed-description"
            name="description"
            maxlength="500"
            [ngModel]="createForm().description"
            (ngModelChange)="patchCreate('description', $event)"
          />
        </div>
        <div class="field">
          <label for="ed-reason">Motif * (8 caractères min.)</label>
          <input
            id="ed-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="createForm().reason"
            (ngModelChange)="patchCreate('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="ed-stepup">Code TOTP *</label>
          <input
            id="ed-stepup"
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
            {{ busy() ? 'Ajout…' : 'Ajouter l’édition' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Catalogue ({{ editions.editions().length }})</h2>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr>
              <th>Édition</th>
              <th>Code</th>
              <th>Statut</th>
              <th>Description</th>
              <th>Ordre</th>
              <th>Créée le</th>
              <th>Naviguer</th>
            </tr>
          </thead>
          <tbody>
            @for (e of editions.editions(); track e.code) {
              <tr [class.selected]="editions.selected() === e.code">
                <td>
                  <strong>{{ e.label }}</strong>
                </td>
                <td class="mono">{{ e.code }}</td>
                <td>
                  <span [class]="badgeClass(editionTone(e.status))">{{ e.status }}</span>
                </td>
                <td class="small">{{ e.description || '—' }}</td>
                <td>{{ e.sortOrder }}</td>
                <td>{{ fmtDateTime(e.createdAt) }}</td>
                <td class="actions">
                  <button class="btn ghost small" type="button" (click)="navigate(e, '/instances')">
                    Instances
                  </button>
                  <button class="btn ghost small" type="button" (click)="navigate(e, '/licences')">
                    Licences
                  </button>
                  @if (e.status === 'ACTIVE') {
                    <button
                      class="btn danger small"
                      type="button"
                      (click)="pickRetire(e)"
                      [disabled]="retireTarget()?.code === e.code"
                    >
                      Retirer
                    </button>
                  }
                </td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    @if (retireTarget(); as target) {
      <section class="card">
        <h2>Retirer l’édition « {{ target.label }} » ({{ target.code }})</h2>
        <p class="hint">
          Refusé si des instances non révoquées utilisent encore cette édition. Opération L2 : motif
          et code TOTP requis.
        </p>
        <form class="ops-form" (ngSubmit)="retire()">
          <div class="field">
            <label for="edr-reason">Motif * (8 caractères min.)</label>
            <input
              id="edr-reason"
              name="retireReason"
              maxlength="500"
              required
              [ngModel]="retireForm().reason"
              (ngModelChange)="patchRetire('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="edr-stepup">Code TOTP *</label>
            <input
              id="edr-stepup"
              name="retireStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="retireForm().stepUp"
              (ngModelChange)="patchRetire('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer le retrait</button>
            <button class="btn ghost" type="button" (click)="retireTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }
  `,
})
export class EditionsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly createForm = signal<CreateForm>({ ...EMPTY_CREATE });
  readonly retireTarget = signal<Edition | null>(null);
  readonly retireForm = signal<SecureForm>({ ...EMPTY_SECURE });

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly editionTone = editionTone;

  constructor() {
    if (!this.editions.loaded()) {
      this.editions.load();
    }
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  patchCreate(field: keyof CreateForm, value: string): void {
    this.createForm.update((f) => ({ ...f, [field]: value }));
  }

  patchRetire(field: keyof SecureForm, value: string): void {
    this.retireForm.update((f) => ({ ...f, [field]: value }));
  }

  reload(): void {
    this.loading.set(true);
    this.api.listEditions().subscribe({
      next: (editions) => {
        this.editions.editions.set(editions);
        this.editions.loaded.set(true);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  navigate(edition: Edition, target: '/instances' | '/licences'): void {
    this.editions.select(edition.code);
    void this.router.navigateByUrl(target);
  }

  create(): void {
    if (this.busy()) {
      return;
    }
    const f = this.createForm();
    if (!f.code.trim() || !f.label.trim() || f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez le code, le libellé, un motif (8 caractères min.) et le code TOTP.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createEdition(
        {
          code: f.code.trim().toLowerCase(),
          label: f.label.trim(),
          description: f.description.trim() || undefined,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
      )
      .subscribe({
        next: (edition) => {
          this.busy.set(false);
          this.createForm.set({ ...EMPTY_CREATE });
          this.info.set('Édition « ' + edition.label + ' » ajoutée au catalogue.');
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickRetire(edition: Edition): void {
    this.retireTarget.set(edition);
    this.retireForm.set({ ...EMPTY_SECURE });
  }

  retire(): void {
    const target = this.retireTarget();
    const f = this.retireForm();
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
    this.api.retireEdition(target.code, f.reason.trim(), f.stepUp.trim()).subscribe({
      next: (edition) => {
        this.busy.set(false);
        this.retireTarget.set(null);
        this.info.set('Édition « ' + edition.label + ' » retirée du catalogue.');
        if (this.editions.selected() === edition.code) {
          this.editions.select('');
        }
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
