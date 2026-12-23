import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ControlApi, Customer } from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { fmtDate, isUnauthorized } from '../core/ui';

interface ClientForm {
  name: string;
  contactEmail: string;
  tenantName: string;
  reason: string;
  stepUp: string;
}

const EMPTY: ClientForm = { name: '', contactEmail: '', tenantName: '', reason: '', stepUp: '' };

interface ActionTarget {
  customer: Customer;
  mode: 'tenant' | 'disable' | 'enable';
}

interface ActionForm {
  name: string;
  reason: string;
  stepUp: string;
}

const EMPTY_ACTION: ActionForm = { name: '', reason: '', stepUp: '' };

@Component({
  selector: 'cc-clients-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Clients</h1>
        <p>Clients plateforme et tenants de référence — socle partagé par toutes les éditions AUTHORITY.</p>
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
      <h2>Nouveau client</h2>
      <p class="hint">
        Crée un client et, en option, son tenant de référence. Opération L1 : motif et code de
        validation TOTP requis.
      </p>
      <form class="ops-form" (ngSubmit)="create()">
        <div class="field">
          <label for="cl-name">Nom du client *</label>
          <input
            id="cl-name"
            name="name"
            maxlength="120"
            required
            [ngModel]="form().name"
            (ngModelChange)="patch('name', $event)"
          />
        </div>
        <div class="field">
          <label for="cl-email">E-mail de contact</label>
          <input
            id="cl-email"
            name="contactEmail"
            type="email"
            maxlength="254"
            [ngModel]="form().contactEmail"
            (ngModelChange)="patch('contactEmail', $event)"
          />
        </div>
        <div class="field">
          <label for="cl-tenant">Tenant de référence</label>
          <input
            id="cl-tenant"
            name="tenantName"
            maxlength="120"
            placeholder="ex. Siège"
            [ngModel]="form().tenantName"
            (ngModelChange)="patch('tenantName', $event)"
          />
        </div>
        <div class="field">
          <label for="cl-reason">Motif * (8 caractères min.)</label>
          <input
            id="cl-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="form().reason"
            (ngModelChange)="patch('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="cl-stepup">Code TOTP *</label>
          <input
            id="cl-stepup"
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
            {{ busy() ? 'Création…' : 'Créer le client' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Clients ({{ items().length }})</h2>
      @if (items().length === 0) {
        <p class="empty">{{ loading() ? 'Chargement…' : 'Aucun client enregistré.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Nom</th>
                <th>Contact</th>
                <th>Statut</th>
                <th>Tenants</th>
                <th>Créé le</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              @for (c of items(); track c.id) {
                <tr>
                  <td>
                    <strong>{{ c.name }}</strong>
                    <div class="mono muted small">{{ c.id }}</div>
                  </td>
                  <td>{{ c.contactEmail || '—' }}</td>
                  <td>
                    <span class="badge" [class.ok]="c.status === 'ACTIVE'">{{ c.status }}</span>
                  </td>
                  <td>
                    @if (c.tenants.length === 0) {
                      <span class="muted">—</span>
                    } @else {
                      <div class="chips">
                        @for (t of c.tenants; track t.id) {
                          <span class="badge">{{ t.name }}</span>
                        }
                      </div>
                    }
                  </td>
                  <td>{{ fmtDate(c.createdAt) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="pick(c, 'tenant')">Tenant</button>
                    @if (c.status === 'ACTIVE') {
                      <button class="btn danger small" type="button" (click)="pick(c, 'disable')">
                        Désactiver
                      </button>
                    } @else {
                      <button class="btn small" type="button" (click)="pick(c, 'enable')">Réactiver</button>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
    </section>

    @if (action(); as a) {
      <section class="card">
        <h2>
          @if (a.mode === 'tenant') {
            Ajouter un tenant — {{ a.customer.name }}
          } @else if (a.mode === 'disable') {
            Désactiver le client {{ a.customer.name }}
          } @else {
            Réactiver le client {{ a.customer.name }}
          }
        </h2>
        <p class="hint">
          @if (a.mode === 'tenant') {
            Opération L1 : ajoute un tenant de référence au client. Motif et code TOTP requis.
          } @else if (a.mode === 'disable') {
            Opération L2 : un client désactivé ne peut plus recevoir d’instance, de licence ni
            d’entitlement. Motif et code TOTP requis.
          } @else {
            Opération L2 : le client redevient actif. Motif et code TOTP requis.
          }
        </p>
        <form class="ops-form" (ngSubmit)="submitAction()">
          @if (a.mode === 'tenant') {
            <div class="field">
              <label for="act-name">Nom du tenant *</label>
              <input
                id="act-name"
                name="actionName"
                maxlength="120"
                required
                [ngModel]="actionForm().name"
                (ngModelChange)="patchAction('name', $event)"
              />
            </div>
          }
          <div class="field">
            <label for="act-reason">Motif * (8 caractères min.)</label>
            <input
              id="act-reason"
              name="actionReason"
              maxlength="500"
              required
              [ngModel]="actionForm().reason"
              (ngModelChange)="patchAction('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="act-stepup">Code TOTP *</label>
            <input
              id="act-stepup"
              name="actionStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="actionForm().stepUp"
              (ngModelChange)="patchAction('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="busy()">
              @if (a.mode === 'tenant') {
                {{ busy() ? 'Ajout…' : 'Ajouter le tenant' }}
              } @else if (a.mode === 'disable') {
                {{ busy() ? 'Mise à jour…' : 'Désactiver' }}
              } @else {
                {{ busy() ? 'Mise à jour…' : 'Réactiver' }}
              }
            </button>
            <button class="btn ghost" type="button" (click)="action.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }
  `,
})
export class ClientsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly items = signal<Customer[]>([]);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly form = signal<ClientForm>({ ...EMPTY });
  readonly action = signal<ActionTarget | null>(null);
  readonly actionForm = signal<ActionForm>({ ...EMPTY_ACTION });

  protected readonly fmtDate = fmtDate;

  constructor() {
    this.reload();
  }

  patch(field: keyof ClientForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  patchAction(field: keyof ActionForm, value: string): void {
    this.actionForm.update((f) => ({ ...f, [field]: value }));
  }

  pick(customer: Customer, mode: ActionTarget['mode']): void {
    this.action.set({ customer, mode });
    this.actionForm.set({ ...EMPTY_ACTION });
    this.error.set('');
    this.info.set('');
  }

  submitAction(): void {
    if (this.busy()) {
      return;
    }
    const target = this.action();
    const f = this.actionForm();
    if (!target) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    if (target.mode === 'tenant' && !f.name.trim()) {
      this.error.set('Renseignez le nom du tenant.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const stepUp = f.stepUp.trim();
    const request$ =
      target.mode === 'tenant'
        ? this.api.addTenant(target.customer.id, { name: f.name.trim(), reason: f.reason.trim() }, stepUp)
        : this.api.updateCustomerStatus(
            target.customer.id,
            { status: target.mode === 'disable' ? 'DISABLED' : 'ACTIVE', reason: f.reason.trim() },
            stepUp,
          );
    request$.subscribe({
      next: () => {
        this.busy.set(false);
        this.action.set(null);
        this.actionForm.set({ ...EMPTY_ACTION });
        this.info.set(
          target.mode === 'tenant'
            ? 'Tenant ajouté au client « ' + target.customer.name + ' ».'
            : target.mode === 'disable'
              ? 'Client « ' + target.customer.name + ' » désactivé.'
              : 'Client « ' + target.customer.name + ' » réactivé.',
        );
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  reload(): void {
    this.loading.set(true);
    this.api.listCustomers(100).subscribe({
      next: (page) => {
        this.items.set(page.items);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  create(): void {
    if (this.busy()) {
      return;
    }
    const f = this.form();
    if (!f.name.trim() || f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez le nom, un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .createCustomer(
        {
          name: f.name.trim(),
          contactEmail: f.contactEmail.trim() || undefined,
          tenantName: f.tenantName.trim() || undefined,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
      )
      .subscribe({
        next: (customer) => {
          this.busy.set(false);
          this.form.set({ ...EMPTY });
          this.info.set('Client « ' + customer.name + ' » créé.');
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
