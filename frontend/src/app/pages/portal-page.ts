import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import {
  PortalCheckout,
  PortalInstance,
  PortalInvoice,
  PortalIssuedToken,
  PortalMfaSetup,
  PortalService,
  PortalSession,
  PortalSubscription,
  PortalCatalog,
  portalErrorMessage,
} from '../core/portal.service';
import {
  billingInvoiceTone,
  billingSubscriptionTone,
  fmtDateTime,
  fmtIsoDate,
  fmtMoneyMinor,
  instanceTone,
  licenseTone,
  paymentMethodLabel,
  shortId,
} from '../core/ui';

@Component({
  selector: 'cc-portal-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink],
  template: `
    <div class="cc-shell">
      <header class="pub-header">
        <a class="pub-brand" routerLink="/portail">
          <span class="mark">AUTHORITY</span>
          <span class="sub">Espace client</span>
        </a>
        <nav class="pub-nav" aria-label="Navigation espace client">
          <a routerLink="/tarifs">Tarifs</a>
          @if (profile(); as me) {
            <div class="portal-who">
              <strong>{{ me.companyName }}</strong>
              <span>{{ me.displayName }} · {{ me.email }}</span>
            </div>
            <button type="button" class="btn ghost small" (click)="logout()">Déconnexion</button>
          }
        </nav>
      </header>

      <main class="pub-main">
        @if (message()) {
          <div class="alert success" role="status">
            <span>{{ message() }}</span>
            <button type="button" class="btn ghost small" (click)="message.set('')">Fermer</button>
          </div>
        }
        @if (error()) {
          <div class="alert error" role="alert">
            <span>{{ error() }}</span>
            <button type="button" class="btn ghost small" (click)="error.set('')">Fermer</button>
          </div>
        }

        <section class="ops-head">
          <div>
            <h1>Mon espace client</h1>
            <p>Abonnements, commandes, factures et instances autorisées par votre licence AUTHORITY.</p>
          </div>
          <div class="ops-actions">
            <button type="button" class="btn ghost small" (click)="reloadAccount()" [disabled]="loading()">
              {{ loading() ? 'Actualisation…' : 'Actualiser' }}
            </button>
          </div>
        </section>

        <section class="portal-section">
          <h2>Nouvelle commande</h2>
          <div class="card">
            <p class="hint">
              Souscrivez un abonnement ou ajoutez une instance : votre licence, votre facture et votre instance sont créées
              automatiquement dès que le paiement est confirmé (carte via Stripe ou virement validé par AUTHORITY).
            </p>
            @if (catalog().plans.length === 0) {
              <p class="hint">Aucune offre active n’est disponible pour le moment.</p>
            } @else {
              <form class="ops-form" (ngSubmit)="createCheckout()">
                <div class="field">
                  <label for="order-plan">Offre</label>
                  <select
                    id="order-plan"
                    name="orderPlan"
                    [ngModel]="planId()"
                    (ngModelChange)="onPlanChange($event)"
                  >
                    <option value="">Sélectionner une offre…</option>
                    @for (plan of catalog().plans; track plan.id) {
                      <option [value]="plan.id">
                        {{ plan.name }} — {{ fmtMoneyMinor(plan.unitAmountMinor, plan.currency) }} HT
                        {{ intervalSuffix(plan.interval) }}
                      </option>
                    }
                  </select>
                </div>
                <div class="field">
                  <label for="order-edition">Édition</label>
                  <select
                    id="order-edition"
                    name="orderEdition"
                    [ngModel]="editionCode()"
                    (ngModelChange)="editionCode.set($event)"
                  >
                    <option value="">Toutes éditions / selon l’offre</option>
                    @for (edition of catalog().editions; track edition.code) {
                      <option [value]="edition.code">{{ edition.label }}</option>
                    }
                  </select>
                </div>
                <div class="field">
                  <label for="order-instance">Nom de l’instance (optionnel)</label>
                  <input
                    id="order-instance"
                    name="orderInstance"
                    type="text"
                    maxlength="120"
                    placeholder="Ex. Production Lyon"
                    [ngModel]="instanceName()"
                    (ngModelChange)="instanceName.set($event)"
                  />
                </div>
                <div class="form-actions">
                  <button type="submit" class="btn" [disabled]="busy() || !planId()">
                    {{ busy() ? 'Traitement…' : 'Commander' }}
                  </button>
                  @if (selectedPlan(); as plan) {
                    <span class="muted small">
                      Total TTC :
                      <strong>{{ fmtMoneyMinor(ttcMinor(plan.unitAmountMinor, plan.taxRateBp), plan.currency) }}</strong>
                      (TVA {{ taxLabel(plan.taxRateBp) }})
                    </span>
                  }
                </div>
              </form>
            }
          </div>
        </section>

        <section class="portal-section">
          <h2>Mes abonnements</h2>
          @if (subscriptions().length === 0) {
            <div class="card"><p class="hint">Aucun abonnement actif pour le moment.</p></div>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Offre</th>
                    <th>Édition</th>
                    <th>Statut</th>
                    <th>Période</th>
                    <th>Récurrent mensuel</th>
                    <th>Créé le</th>
                  </tr>
                </thead>
                <tbody>
                  @for (sub of subscriptions(); track sub.id) {
                    <tr>
                      <td>
                        <strong>{{ sub.planName || sub.planCode }}</strong>
                        <div class="muted small">{{ intervalLabel(sub.interval) }}</div>
                      </td>
                      <td><span class="badge edition">{{ sub.editionCode || 'Toutes' }}</span></td>
                      <td><span class="badge" [class]="'badge ' + subTone(sub.status)">{{ subStatusLabel(sub.status) }}</span></td>
                      <td>{{ fmtIsoDate(sub.startsOn) }} → {{ sub.endsOn ? fmtIsoDate(sub.endsOn) : '—' }}</td>
                      <td>{{ fmtMoneyMinor(sub.monthlyRecurringMinor, sub.currency) }}</td>
                      <td>{{ fmtDateTime(sub.createdAt) }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        </section>

        <section class="portal-section">
          <h2>Mes commandes</h2>
          @if (checkouts().length === 0) {
            <div class="card"><p class="hint">Aucune commande enregistrée.</p></div>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Référence</th>
                    <th>Offre</th>
                    <th>Instance</th>
                    <th>Total TTC</th>
                    <th>Paiement</th>
                    <th>Statut</th>
                    <th>Créée le</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  @for (order of checkouts(); track order.id) {
                    <tr>
                      <td class="mono" [title]="order.id">{{ shortId(order.id) }}</td>
                      <td>
                        <strong>{{ order.planName || order.planCode }}</strong>
                        <div class="muted small">{{ order.editionCode || 'Toutes éditions' }}</div>
                      </td>
                      <td>{{ order.instanceName || '—' }}</td>
                      <td>{{ fmtMoneyMinor(order.totalMinor, order.currency) }}</td>
                      <td>
                        <span class="badge">{{ providerLabel(order.provider) }}</span>
                        @if (order.paymentReference) {
                          <div class="mono small">{{ order.paymentReference }}</div>
                        }
                      </td>
                      <td><span [class]="'badge ' + checkoutTone(order.status)">{{ checkoutStatusLabel(order.status) }}</span></td>
                      <td>{{ fmtDateTime(order.createdAt) }}</td>
                      <td>
                        <div class="actions">
                          @if (order.status === 'PENDING' && order.paymentUrl) {
                            <a class="btn small" [href]="order.paymentUrl" target="_blank" rel="noopener">
                              Payer sur Stripe
                            </a>
                          }
                          @if (order.status === 'PENDING' && order.provider === 'MANUAL') {
                            <button
                              type="button"
                              class="btn danger small"
                              [disabled]="busy()"
                              (click)="cancelCheckout(order)"
                            >
                              Annuler
                            </button>
                          }
                        </div>
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        </section>

        <section class="portal-section">
          <h2>Mes factures</h2>
          @if (invoices().length === 0) {
            <div class="card"><p class="hint">Aucune facture pour le moment.</p></div>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Numéro</th>
                    <th>Offre</th>
                    <th>Période</th>
                    <th>Total TTC</th>
                    <th>Payé</th>
                    <th>Statut</th>
                    <th>Échéance</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  @for (invoice of invoices(); track invoice.id) {
                    <tr [class.selected]="selectedInvoice()?.id === invoice.id">
                      <td class="mono">{{ invoice.number || shortId(invoice.id) }}</td>
                      <td>
                        <strong>{{ invoice.planName || invoice.planCode }}</strong>
                        <div class="muted small">{{ invoice.editionCode || 'Toutes éditions' }}</div>
                      </td>
                      <td>{{ fmtIsoDate(invoice.periodStart) }} → {{ fmtIsoDate(invoice.periodEnd) }}</td>
                      <td>{{ fmtMoneyMinor(invoice.totalMinor, invoice.currency) }}</td>
                      <td>{{ fmtMoneyMinor(invoice.paidMinor, invoice.currency) }}</td>
                      <td>
                        <span [class]="'badge ' + invoiceTone(invoice.status)">{{ invoiceStatusLabel(invoice.status) }}</span>
                      </td>
                      <td>{{ fmtIsoDate(invoice.dueDate) }}</td>
                      <td>
                        <button type="button" class="btn ghost small" (click)="openInvoice(invoice)">Détail</button>
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
          @if (selectedInvoice(); as invoice) {
            <div class="card">
              <div class="card-head">
                <h2>Facture {{ invoice.number || shortId(invoice.id) }}</h2>
                <button type="button" class="btn ghost small" (click)="selectedInvoice.set(null)">Fermer</button>
              </div>
              <dl class="detail-grid">
                <div><dt>Total HT</dt><dd>{{ fmtMoneyMinor(invoice.subtotalMinor, invoice.currency) }}</dd></div>
                <div><dt>TVA</dt><dd>{{ fmtMoneyMinor(invoice.taxMinor, invoice.currency) }}</dd></div>
                <div><dt>Total TTC</dt><dd>{{ fmtMoneyMinor(invoice.totalMinor, invoice.currency) }}</dd></div>
                <div><dt>Solde dû</dt><dd>{{ fmtMoneyMinor(invoice.balanceMinor, invoice.currency) }}</dd></div>
                <div><dt>Émise le</dt><dd>{{ fmtDateTime(invoice.issuedAt) }}</dd></div>
                <div><dt>Payée le</dt><dd>{{ fmtDateTime(invoice.paidAt) }}</dd></div>
              </dl>
              <div>
                <h3>Paiements</h3>
                @if (!invoice.payments || invoice.payments.length === 0) {
                  <p class="hint">Aucun paiement enregistré pour cette facture.</p>
                } @else {
                  <ul class="payment-list">
                    @for (payment of invoice.payments; track payment.id) {
                      <li>
                        <strong>{{ fmtMoneyMinor(payment.amountMinor, payment.currency || invoice.currency) }}</strong>
                        <span class="badge">{{ paymentMethodLabel(payment.method || '') }}</span>
                        <span class="muted small">reçu le {{ fmtIsoDate(payment.receivedOn) }}</span>
                        @if (payment.reference) {
                          <span class="mono small">{{ payment.reference }}</span>
                        }
                      </li>
                    }
                  </ul>
                }
              </div>
            </div>
          }
        </section>

        <section class="portal-section">
          <h2>Mes instances</h2>
          @if (instances().length === 0) {
            <div class="card">
              <p class="hint">
                Aucune instance pour le moment. Une instance est créée automatiquement dès qu’une commande est payée.
              </p>
            </div>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Instance</th>
                    <th>Édition</th>
                    <th>Environnement</th>
                    <th>Statut</th>
                    <th>Licence</th>
                    <th>Créée le</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  @for (instance of instances(); track instance.id) {
                    <tr>
                      <td>
                        <strong>{{ instance.name }}</strong>
                        <div class="mono small muted">{{ shortId(instance.id) }}</div>
                      </td>
                      <td><span class="badge edition">{{ instance.editionCode || '—' }}</span></td>
                      <td>{{ instance.environment || '—' }}</td>
                      <td><span [class]="'badge ' + instanceTone(instance.status)">{{ instanceStatusLabel(instance.status) }}</span></td>
                      <td>
                        @if (instance.licenseState) {
                          <span [class]="'badge ' + licenseTone(instance.licenseState)">{{ instance.licenseState }}</span>
                        } @else {
                          <span class="muted">Aucune licence</span>
                        }
                      </td>
                      <td>{{ fmtDateTime(instance.createdAt) }}</td>
                      <td>
                        <button
                          type="button"
                          class="btn ghost small"
                          [disabled]="busy() || instance.status === 'REVOKED'"
                          (click)="issueToken(instance)"
                        >
                          Jeton d’installation
                        </button>
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }

          @if (issuedToken(); as issued) {
            <div class="action-box">
              <div class="card-head">
                <h3 class="card-title">Jeton d’installation pour {{ tokenInstance() }}</h3>
                <button type="button" class="btn ghost small" (click)="issuedToken.set(null)">Masquer</button>
              </div>
              <p class="hint">
                Ce jeton s’affiche une seule fois. Copiez-le immédiatement et utilisez-le dans l’assistant d’installation
                AUTHORITY. Expire le {{ fmtDateTime(issued.expiresAt) }}.
              </p>
              <div class="token-box">
                <span class="token-value">{{ issued.token }}</span>
              </div>
            </div>
          }
        </section>

        <section class="portal-section">
          <h2>Sécurité du compte</h2>
          <div class="card">
            <div class="card-head">
              <h3 class="card-title">Authentification à deux facteurs (TOTP)</h3>
              @if (profile()?.mfaEnabled) {
                <span class="badge ok">Activée</span>
              } @else {
                <span class="badge warn">Désactivée</span>
              }
            </div>
            @if (profile()?.mfaEnabled) {
              <p class="hint">
                La connexion à votre espace client exige un code à 6 chiffres de votre application d’authentification.
                Pour désactiver la MFA, confirmez votre mot de passe et un code courant.
              </p>
              <form class="ops-form" (ngSubmit)="disableMfa()">
                <div class="field">
                  <label for="mfa-disable-password">Mot de passe</label>
                  <input
                    id="mfa-disable-password"
                    name="disablePassword"
                    type="password"
                    autocomplete="current-password"
                    [ngModel]="mfaPassword()"
                    (ngModelChange)="mfaPassword.set($event)"
                  />
                </div>
                <div class="field">
                  <label for="mfa-disable-code">Code à 6 chiffres</label>
                  <input
                    id="mfa-disable-code"
                    name="disableCode"
                    type="text"
                    inputmode="numeric"
                    autocomplete="one-time-code"
                    maxlength="6"
                    [ngModel]="mfaCode()"
                    (ngModelChange)="mfaCode.set($event)"
                  />
                </div>
                <div class="form-actions">
                  <button type="submit" class="btn danger small" [disabled]="securityBusy()">
                    {{ securityBusy() ? 'Traitement…' : 'Désactiver la MFA' }}
                  </button>
                </div>
              </form>
            } @else if (mfaSetupData(); as setup) {
              <p class="hint">
                Ajoutez ce secret dans votre application d’authentification (Google Authenticator, Microsoft
                Authenticator, 1Password…), puis saisissez un code à 6 chiffres pour activer la MFA.
              </p>
              <div class="token-box">
                <span class="token-value">Secret : {{ setup.secret }}</span>
              </div>
              <p class="hint mono small">URI : {{ setup.otpauthUri }}</p>
              <form class="ops-form" (ngSubmit)="enableMfa()">
                <div class="field">
                  <label for="mfa-enable-code">Code à 6 chiffres</label>
                  <input
                    id="mfa-enable-code"
                    name="enableCode"
                    type="text"
                    inputmode="numeric"
                    autocomplete="one-time-code"
                    maxlength="6"
                    [ngModel]="mfaCode()"
                    (ngModelChange)="mfaCode.set($event)"
                  />
                </div>
                <div class="form-actions">
                  <button type="submit" class="btn small" [disabled]="securityBusy()">
                    {{ securityBusy() ? 'Vérification…' : 'Activer la MFA' }}
                  </button>
                  <button type="button" class="btn ghost small" [disabled]="securityBusy()" (click)="cancelMfaSetup()">
                    Annuler
                  </button>
                </div>
              </form>
            } @else {
              <p class="hint">
                Renforcez la sécurité de votre compte en exigeant un code à usage unique lors de chaque connexion.
              </p>
              <button type="button" class="btn small" [disabled]="securityBusy()" (click)="startMfaSetup()">
                {{ securityBusy() ? 'Préparation…' : 'Configurer la MFA' }}
              </button>
            }
          </div>

          <div class="card">
            <div class="card-head">
              <h3 class="card-title">Sessions actives</h3>
              <button
                type="button"
                class="btn ghost small"
                [disabled]="securityBusy() || sessions().length <= 1"
                (click)="revokeOtherSessions()"
              >
                Révoquer les autres sessions
              </button>
            </div>
            @if (sessions().length === 0) {
              <p class="hint">Aucune session active enregistrée.</p>
            } @else {
              <div class="table-wrap">
                <table class="ops-table">
                  <thead>
                    <tr>
                      <th>Session</th>
                      <th>Créée le</th>
                      <th>Expire le</th>
                      <th>Adresse IP</th>
                      <th>Navigateur</th>
                      <th></th>
                    </tr>
                  </thead>
                  <tbody>
                    @for (session of sessions(); track session.id) {
                      <tr>
                        <td>
                          <span class="mono small">{{ shortId(session.id) }}</span>
                          @if (session.current) {
                            <span class="badge ok">Session actuelle</span>
                          }
                        </td>
                        <td>{{ fmtDateTime(session.createdAt) }}</td>
                        <td>{{ fmtDateTime(session.expiresAt) }}</td>
                        <td>{{ session.ipAddress || '—' }}</td>
                        <td class="small">{{ session.userAgent || '—' }}</td>
                        <td>
                          <button
                            type="button"
                            class="btn ghost small"
                            [disabled]="securityBusy()"
                            (click)="revokeSession(session)"
                          >
                            Révoquer
                          </button>
                        </td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            }
          </div>
        </section>
      </main>
    </div>
  `,
})
export class PortalPage implements OnInit {
  readonly portal = inject(PortalService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);

  readonly catalog = signal<PortalCatalog>({ plans: [], editions: [], marketplace: null });
  readonly checkouts = signal<PortalCheckout[]>([]);
  readonly subscriptions = signal<PortalSubscription[]>([]);
  readonly invoices = signal<PortalInvoice[]>([]);
  readonly instances = signal<PortalInstance[]>([]);
  readonly selectedInvoice = signal<PortalInvoice | null>(null);
  readonly issuedToken = signal<PortalIssuedToken | null>(null);
  readonly tokenInstance = signal('');
  readonly sessions = signal<PortalSession[]>([]);
  readonly mfaSetupData = signal<PortalMfaSetup | null>(null);
  readonly mfaCode = signal('');
  readonly mfaPassword = signal('');
  readonly securityBusy = signal(false);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');

  readonly planId = signal('');
  readonly editionCode = signal('');
  readonly instanceName = signal('');

  readonly profile = computed(() => this.portal.profile());
  readonly selectedPlan = computed(() => this.catalog().plans.find((p) => p.id === this.planId()) ?? null);

  ngOnInit(): void {
    const query = this.route.snapshot.queryParamMap;
    const prefill = query.get('plan');
    if (prefill) {
      this.planId.set(prefill);
    }
    const checkout = query.get('checkout');
    if (checkout === 'success') {
      this.message.set(
        'Paiement confirmé. La création de votre abonnement, de votre licence et de votre instance peut prendre quelques secondes.',
      );
      const timer = setTimeout(() => {
        if (this.portal.profile()) {
          this.reloadAccount();
        }
      }, 2500);
      this.destroyRef.onDestroy(() => clearTimeout(timer));
    } else if (checkout === 'cancel') {
      this.message.set('Paiement interrompu. Votre commande reste en attente : vous pouvez la reprendre depuis la liste.');
    }

    this.portal.catalog({ limit: 24 }).subscribe({
      next: (catalog) => {
        this.catalog.set({
          plans: catalog.plans ?? [],
          editions: catalog.editions ?? [],
          marketplace: catalog.marketplace ?? null,
        });
        if (this.planId()) {
          this.onPlanChange(this.planId());
        }
      },
      error: (err) => this.error.set(portalErrorMessage(err, 'Impossible de charger les offres.')),
    });
    this.reloadAccount();
  }

  onPlanChange(id: string): void {
    this.planId.set(id);
    const plan = this.catalog().plans.find((p) => p.id === id);
    if (plan?.editionCode) {
      this.editionCode.set(plan.editionCode);
    } else if (!id) {
      this.editionCode.set('');
    }
  }

  reloadAccount(): void {
    this.loading.set(true);
    this.portal.checkouts().subscribe({
      next: (rows) => {
        this.checkouts.set(rows);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.handleAccountError(err);
      },
    });
    this.portal.subscriptions().subscribe({
      next: (rows) => this.subscriptions.set(rows),
      error: (err) => this.handleAccountError(err),
    });
    this.portal.invoices().subscribe({
      next: (rows) => this.invoices.set(rows),
      error: (err) => this.handleAccountError(err),
    });
    this.portal.instances().subscribe({
      next: (rows) => this.instances.set(rows),
      error: (err) => this.handleAccountError(err),
    });
    this.portal.sessions().subscribe({
      next: (rows) => this.sessions.set(rows),
      error: (err) => this.handleAccountError(err),
    });
  }

  startMfaSetup(): void {
    if (this.securityBusy()) {
      return;
    }
    this.securityBusy.set(true);
    this.error.set('');
    this.portal.mfaSetup().subscribe({
      next: (setup) => {
        this.securityBusy.set(false);
        this.mfaCode.set('');
        this.mfaSetupData.set(setup);
      },
      error: (err) => {
        this.securityBusy.set(false);
        this.handleAccountError(err, 'Impossible de préparer la MFA.');
      },
    });
  }

  cancelMfaSetup(): void {
    this.mfaSetupData.set(null);
    this.mfaCode.set('');
  }

  enableMfa(): void {
    if (this.securityBusy()) {
      return;
    }
    const code = this.mfaCode().trim();
    if (!/^\d{6}$/.test(code)) {
      this.error.set('Saisissez le code à 6 chiffres.');
      return;
    }
    this.securityBusy.set(true);
    this.error.set('');
    this.portal.enableMfa(code).subscribe({
      next: () => {
        this.securityBusy.set(false);
        this.mfaSetupData.set(null);
        this.mfaCode.set('');
        this.message.set('Authentification à deux facteurs activée.');
        this.portal.refreshSession().subscribe({
          error: (err) => this.handleAccountError(err),
        });
      },
      error: (err) => {
        this.securityBusy.set(false);
        this.handleAccountError(err, 'Code invalide : MFA non activée.');
      },
    });
  }

  disableMfa(): void {
    if (this.securityBusy()) {
      return;
    }
    const password = this.mfaPassword();
    const code = this.mfaCode().trim();
    if (!password || !/^\d{6}$/.test(code)) {
      this.error.set('Renseignez votre mot de passe et un code à 6 chiffres.');
      return;
    }
    this.securityBusy.set(true);
    this.error.set('');
    this.portal.disableMfa(password, code).subscribe({
      next: () => {
        this.securityBusy.set(false);
        this.mfaPassword.set('');
        this.mfaCode.set('');
        this.message.set('Authentification à deux facteurs désactivée.');
        this.portal.refreshSession().subscribe({
          error: (err) => this.handleAccountError(err),
        });
      },
      error: (err) => {
        this.securityBusy.set(false);
        this.handleAccountError(err, 'Impossible de désactiver la MFA.');
      },
    });
  }

  revokeSession(session: PortalSession): void {
    if (this.securityBusy()) {
      return;
    }
    this.securityBusy.set(true);
    this.error.set('');
    this.portal.revokeSession(session.id).subscribe({
      next: () => {
        this.securityBusy.set(false);
        if (session.current) {
          this.portal.clear();
          void this.router.navigateByUrl('/connexion');
          return;
        }
        this.message.set('Session révoquée.');
        this.loadSessions();
      },
      error: (err) => {
        this.securityBusy.set(false);
        this.handleAccountError(err, 'Impossible de révoquer la session.');
      },
    });
  }

  revokeOtherSessions(): void {
    if (this.securityBusy()) {
      return;
    }
    this.securityBusy.set(true);
    this.error.set('');
    this.portal.revokeOtherSessions().subscribe({
      next: (result) => {
        this.securityBusy.set(false);
        this.message.set(result.revoked > 0 ? `${result.revoked} session(s) révoquée(s).` : 'Aucune autre session active.');
        this.loadSessions();
      },
      error: (err) => {
        this.securityBusy.set(false);
        this.handleAccountError(err, 'Impossible de révoquer les sessions.');
      },
    });
  }

  private loadSessions(): void {
    this.portal.sessions().subscribe({
      next: (rows) => this.sessions.set(rows),
      error: (err) => this.handleAccountError(err),
    });
  }

  createCheckout(): void {
    if (this.busy() || !this.planId()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.message.set('');
    const payload: { planId: string; editionCode?: string; instanceName?: string } = { planId: this.planId() };
    if (this.editionCode()) {
      payload.editionCode = this.editionCode();
    }
    if (this.instanceName().trim()) {
      payload.instanceName = this.instanceName().trim();
    }
    this.portal.createCheckout(payload).subscribe({
      next: (order) => {
        this.busy.set(false);
        if (order.paymentUrl) {
          window.location.assign(order.paymentUrl);
          return;
        }
        this.message.set(
          `Commande enregistrée (référence ${order.id}). Effectuez le virement en indiquant cette référence : l’équipe AUTHORITY confirmera la réception et votre instance sera activée.`,
        );
        this.instanceName.set('');
        this.reloadAccount();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleAccountError(err, 'Impossible de créer la commande.');
      },
    });
  }

  cancelCheckout(order: PortalCheckout): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.portal.cancelCheckout(order.id).subscribe({
      next: () => {
        this.busy.set(false);
        this.message.set(`Commande ${this.shortId(order.id)} annulée.`);
        this.reloadAccount();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleAccountError(err, 'Impossible d’annuler la commande.');
      },
    });
  }

  openInvoice(invoice: PortalInvoice): void {
    if (this.selectedInvoice()?.id === invoice.id) {
      this.selectedInvoice.set(null);
      return;
    }
    this.portal.invoice(invoice.id).subscribe({
      next: (detail) => this.selectedInvoice.set(detail),
      error: (err) => this.handleAccountError(err, 'Impossible de charger la facture.'),
    });
  }

  issueToken(instance: PortalInstance): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.portal.issueEnrollmentToken(instance.id, 'Demande depuis l’espace client').subscribe({
      next: (issued) => {
        this.busy.set(false);
        this.issuedToken.set(issued);
        this.tokenInstance.set(instance.name);
      },
      error: (err) => {
        this.busy.set(false);
        this.handleAccountError(err, 'Impossible de générer le jeton d’installation.');
      },
    });
  }

  logout(): void {
    this.portal.logout().subscribe(() => {
      void this.router.navigateByUrl('/connexion');
    });
  }

  private handleAccountError(err: unknown, fallback = 'Session expirée. Reconnectez-vous.'): void {
    this.error.set(portalErrorMessage(err, fallback));
    const status = (err as { status?: number } | null)?.status;
    if (status === 401 || status === 403) {
      this.portal.clear();
      void this.router.navigate(['/connexion'], { queryParams: { redirect: '/portail' } });
    }
  }

  ttcMinor(unitMinor: number, taxRateBp: number | undefined): number {
    return Math.round((unitMinor * (10000 + (taxRateBp ?? 0))) / 10000);
  }

  taxLabel(bp: number | undefined): string {
    return `${((bp ?? 0) / 100).toLocaleString('fr-FR', { maximumFractionDigits: 2 })} %`;
  }

  intervalLabel(interval: string | undefined): string {
    switch ((interval || '').toUpperCase()) {
      case 'MONTHLY':
        return 'Mensuel';
      case 'YEARLY':
        return 'Annuel';
      default:
        return interval || '—';
    }
  }

  intervalSuffix(interval: string | undefined): string {
    switch ((interval || '').toUpperCase()) {
      case 'MONTHLY':
        return '/ mois';
      case 'YEARLY':
        return '/ an';
      default:
        return '';
    }
  }

  checkoutStatusLabel(status: string): string {
    switch (status) {
      case 'PENDING':
        return 'En attente de paiement';
      case 'COMPLETED':
        return 'Confirmée';
      case 'CANCELLED':
        return 'Annulée';
      case 'FAILED':
        return 'Échouée';
      default:
        return status;
    }
  }

  checkoutTone(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'ok';
      case 'PENDING':
        return 'warn';
      case 'CANCELLED':
      case 'FAILED':
        return 'danger';
      default:
        return '';
    }
  }

  providerLabel(provider: string | undefined): string {
    switch (provider) {
      case 'STRIPE':
        return 'Carte (Stripe)';
      case 'MANUAL':
        return 'Virement';
      default:
        return provider || '—';
    }
  }

  subStatusLabel(status: string): string {
    switch (status) {
      case 'ACTIVE':
        return 'Active';
      case 'ENDED':
        return 'Terminée';
      case 'CANCELLED':
        return 'Annulée';
      default:
        return status;
    }
  }

  invoiceStatusLabel(status: string): string {
    switch (status) {
      case 'PAID':
        return 'Payée';
      case 'ISSUED':
        return 'Émise';
      case 'DRAFT':
        return 'Brouillon';
      case 'VOID':
        return 'Annulée';
      default:
        return status;
    }
  }

  instanceStatusLabel(status: string): string {
    switch (status) {
      case 'PENDING':
        return 'En attente';
      case 'ACTIVE':
        return 'Active';
      case 'REVOKED':
        return 'Révoquée';
      case 'DISABLED':
        return 'Désactivée';
      default:
        return status;
    }
  }

  protected readonly fmtMoneyMinor = fmtMoneyMinor;
  protected readonly fmtDateTime = fmtDateTime;
  protected readonly fmtIsoDate = fmtIsoDate;
  protected readonly paymentMethodLabel = paymentMethodLabel;
  protected readonly shortId = shortId;
  protected readonly subTone = billingSubscriptionTone;
  protected readonly invoiceTone = billingInvoiceTone;
  protected readonly licenseTone = licenseTone;
  protected readonly instanceTone = instanceTone;
}
