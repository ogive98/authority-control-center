import { Component, computed, effect, inject, signal, untracked, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  BillingCreditNoteView,
  BillingCurrencyBalance,
  BillingInvoiceView,
  BillingMonthlyActivity,
  BillingOverview,
  BillingPlanView,
  BillingReminderView,
  BillingSubscriptionView,
  ControlApi,
  Customer,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';
import {
  billingInvoiceTone,
  billingPlanTone,
  billingSubscriptionTone,
  fmtDateTime,
  fmtIsoDate,
  fmtMoneyMinor,
  isUnauthorized,
  paymentMethodLabel,
  shortId,
} from '../core/ui';

interface PlanForm {
  code: string;
  name: string;
  editionCode: string;
  currency: string;
  interval: string;
  amount: string;
  taxRate: string;
  reason: string;
  stepUp: string;
}

interface SubForm {
  customerId: string;
  planId: string;
  quantity: string;
  startsOn: string;
  reason: string;
  stepUp: string;
}

interface InvoiceForm {
  subscriptionId: string;
  periodStart: string;
  periodEnd: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
}

interface IssueForm {
  dueDate: string;
  cgvVersion: string;
  reason: string;
  stepUp: string;
}

interface CreditNoteForm {
  amount: string;
  reason: string;
  stepUp: string;
}

interface ExportForm {
  from: string;
  to: string;
  currency: string;
}

interface PaymentForm {
  amount: string;
  method: string;
  reference: string;
  receivedOn: string;
  note: string;
  reason: string;
  stepUp: string;
}

const EMPTY_PLAN: PlanForm = {
  code: '',
  name: '',
  editionCode: '',
  currency: 'EUR',
  interval: 'MONTHLY',
  amount: '',
  taxRate: '0',
  reason: '',
  stepUp: '',
};
const EMPTY_SUB: SubForm = {
  customerId: '',
  planId: '',
  quantity: '1',
  startsOn: '',
  reason: '',
  stepUp: '',
};
const EMPTY_INVOICE_FORM: InvoiceForm = {
  subscriptionId: '',
  periodStart: '',
  periodEnd: '',
  reason: '',
  stepUp: '',
};
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '' };
const EMPTY_ISSUE: IssueForm = { dueDate: '', cgvVersion: '', reason: '', stepUp: '' };
const EMPTY_CREDIT_NOTE: CreditNoteForm = { amount: '', reason: '', stepUp: '' };
const EMPTY_PAYMENT: PaymentForm = {
  amount: '',
  method: 'BANK_TRANSFER',
  reference: '',
  receivedOn: '',
  note: '',
  reason: '',
  stepUp: '',
};

function parseMajorToMinor(raw: string): number | null {
  const value = (raw ?? '').trim().replace(',', '.');
  if (!/^\d+(\.\d{1,2})?$/.test(value)) {
    return null;
  }
  const [whole, frac = ''] = value.split('.');
  const cents = Number(whole) * 100 + Number((frac + '00').slice(0, 2));
  return Number.isSafeInteger(cents) ? cents : null;
}

function parsePercentToBp(raw: string): number | null {
  const value = (raw ?? '').trim().replace(',', '.');
  if (!/^\d+(\.\d{1,2})?$/.test(value)) {
    return null;
  }
  return Math.round(Number(value) * 100);
}

function todayIso(): string {
  return new Date().toISOString().slice(0, 10);
}

function daysAgoIso(days: number): string {
  const d = new Date();
  d.setUTCDate(d.getUTCDate() - days);
  return d.toISOString().slice(0, 10);
}

const EMPTY_EXPORT: ExportForm = { from: daysAgoIso(30), to: todayIso(), currency: '' };

@Component({
  selector: 'cc-billing-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Facturation</h1>
        <p>
          Périmètre :
          <span class="badge edition">{{ scopeLabel() }}</span>
          — domaine commercial autonome, séparé du métier ERP (DEC-014). Offres, abonnements et
          factures du Control Center ; TVA et version CGV à l’émission, avoirs, relances manuelles et
          planifiées, multi-devise cohérent et export comptable CSV ; encaissements saisis
          manuellement, sans connecteur de paiement.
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
    @if (info()) {
      <p class="alert success">{{ info() }}</p>
    }

    @if (overview(); as ov) {
      <div class="kpi-grid">
        <article class="metric-card">
          <div class="metric-head">
            <h2>Revenu récurrent</h2>
            @if (primaryRevenue(); as rev) {
              <span class="badge edition">{{ rev.currency }}</span>
            } @else {
              <span class="badge">Aucun abonnement actif</span>
            }
          </div>
          @if (primaryRevenue(); as rev) {
            <div class="metric-value">
              {{ fmtMoneyMinor(rev.mrrMinor, rev.currency) }}<small>/ mois · {{ fmtMoneyMinor(rev.arrMinor, rev.currency) }} / an</small>
            </div>
            <div class="meter" aria-label="Répartition mensuel / annuel des abonnements actifs">
              <span class="seg ok" [style.width.%]="monthlyShare(rev)"></span>
              <span class="seg edition" [style.width.%]="yearlyShare(rev)"></span>
            </div>
          } @else {
            <div class="metric-value">—<small>aucun abonnement actif</small></div>
            <div class="meter"><span class="seg revoked" style="width: 100%"></span></div>
          }
          <div class="chips">
            @for (r of ov.revenue; track r.currency) {
              <span class="badge edition">
                {{ r.currency }} · MRR {{ fmtMoneyMinor(r.mrrMinor, r.currency) }} · ARR {{ fmtMoneyMinor(r.arrMinor, r.currency) }}
              </span>
            }
          </div>
          <div class="metric-rows">
            <div class="metric-row">
              <span>Abonnements actifs / résiliés</span>
              <span><strong>{{ ov.subscriptions.active }}</strong> / {{ ov.subscriptions.ended }}</span>
            </div>
            @if (primaryRevenue(); as rev) {
              <div class="metric-row">
                <span>Mensuels / annuels ({{ rev.currency }})</span>
                <span>{{ rev.monthlySubscriptions }} / {{ rev.yearlySubscriptions }}</span>
              </div>
            }
            <div class="metric-row">
              <span>Offres actives</span>
              <span>{{ ov.plans.active }} / {{ ov.plans.total }} ({{ ov.plans.retired }} retirées)</span>
            </div>
          </div>
        </article>

        <article class="metric-card">
          <div class="metric-head">
            <h2>Factures</h2>
            <span [class]="badgeClass(ov.invoices.overdue > 0 ? 'danger' : 'ok')">
              {{ ov.invoices.overdue > 0 ? ov.invoices.overdue + ' en retard' : 'Aucun retard' }}
            </span>
          </div>
          <div class="metric-value">
            {{ ov.invoices.total }}<small>factures · {{ ov.invoices.byStatus['PAID'] }} payées · {{ ov.invoices.byStatus['ISSUED'] }} émises</small>
          </div>
          <div class="meter" [title]="'Taux d’encaissement ' + rateLabel(primaryBalance())">
            <span
              [class]="'seg ' + (collectionTone(primaryBalance()) || 'edition')"
              [style.width.%]="collectionWidth(primaryBalance())"
            ></span>
          </div>
          <div class="chips">
            <span [class]="badgeClass(billingInvoiceTone('DRAFT'))">DRAFT · {{ ov.invoices.byStatus['DRAFT'] }}</span>
            <span [class]="badgeClass(billingInvoiceTone('ISSUED'))">ISSUED · {{ ov.invoices.byStatus['ISSUED'] }}</span>
            <span [class]="badgeClass(billingInvoiceTone('PAID'))">PAID · {{ ov.invoices.byStatus['PAID'] }}</span>
            <span [class]="badgeClass(billingInvoiceTone('VOID'))">VOID · {{ ov.invoices.byStatus['VOID'] }}</span>
          </div>
          <div class="metric-rows">
            @if (primaryBalance(); as bal) {
              <div class="metric-row">
                <span>Taux d’encaissement ({{ bal.currency }})</span>
                <span><strong>{{ rateLabel(bal) }}</strong></span>
              </div>
              <div class="metric-row">
                <span>Facturé / encaissé</span>
                <span>{{ fmtMoneyMinor(bal.invoicedMinor, bal.currency) }} / {{ fmtMoneyMinor(bal.paidMinor, bal.currency) }}</span>
              </div>
              <div class="metric-row">
                <span>Encours</span>
                <span>
                  {{ fmtMoneyMinor(bal.outstandingMinor, bal.currency) }}
                  @if (bal.overdueMinor > 0) {
                    <span class="badge danger">retard {{ fmtMoneyMinor(bal.overdueMinor, bal.currency) }}</span>
                  }
                </span>
              </div>
            } @else {
              <div class="metric-row">
                <span>Encours</span>
                <span>—</span>
              </div>
            }
            @for (bal of otherBalances(); track bal.currency) {
              <div class="metric-row">
                <span>{{ bal.currency }} · encours / retard</span>
                <span>{{ fmtMoneyMinor(bal.outstandingMinor, bal.currency) }} / {{ fmtMoneyMinor(bal.overdueMinor, bal.currency) }}</span>
              </div>
            }
          </div>
        </article>

        <article class="metric-card">
          <div class="metric-head">
            <h2>Encaissements</h2>
            <span class="badge edition">30 derniers jours</span>
          </div>
          @if (ov.payments.last30d.length > 0) {
            <div class="metric-value">
              {{ fmtMoneyMinor(ov.payments.last30d[0].totalMinor, ov.payments.last30d[0].currency) }}<small>{{ ov.payments.last30d[0].count }} paiement(s) · {{ ov.payments.last30d[0].currency }}</small>
            </div>
          } @else {
            <div class="metric-value">—<small>aucun paiement sur 30 jours</small></div>
          }
          <div class="chips">
            @for (p of ov.payments.last30d; track p.currency) {
              <span class="badge edition">{{ p.currency }} · {{ p.count }} · {{ fmtMoneyMinor(p.totalMinor, p.currency) }}</span>
            }
          </div>
          <div class="metric-rows">
            @for (p of ov.payments.recent.slice(0, 5); track p.id) {
              <div class="metric-row">
                <span class="mono">{{ p.invoiceNumber }} · {{ p.customerName }}</span>
                <span>{{ fmtMoneyMinor(p.amountMinor, p.currency) }} · {{ paymentMethodLabel(p.method) }}</span>
              </div>
            } @empty {
              <div class="metric-row">
                <span>Derniers encaissements</span>
                <span>—</span>
              </div>
            }
          </div>
        </article>
      </div>

      <section class="card">
        <div class="card-head">
          <h2>Facturation mensuelle (6 mois, UTC)</h2>
          @if (chartCurrencies().length > 0) {
            <div class="filter-row">
              <label for="bil-chart-currency">Devise</label>
              <select
                id="bil-chart-currency"
                name="chartCurrency"
                [ngModel]="chartCurrency()"
                (ngModelChange)="chartCurrency.set($event)"
              >
                @for (c of chartCurrencies(); track c) {
                  <option [value]="c">{{ c }}</option>
                }
              </select>
            </div>
          }
        </div>
        <div class="bar-legend">
          <span><i class="dot issued"></i>Facturé (factures émises/payées)</span>
          <span><i class="dot ok"></i>Encaissé (date de réception)</span>
          <span class="muted">lignes par mois · montants TTC en unités mineures converties</span>
        </div>
        @if (chartRows().length === 0) {
          <p class="empty">Aucune facture émise sur les 6 derniers mois.</p>
        } @else {
          <div class="bars">
            @for (row of chartRows(); track row.month) {
              <div class="bar-row">
                <span class="bar-day">{{ row.month.slice(2) }}</span>
                <div class="bar-tracks">
                  <div class="bar-track" [title]="'Facturé : ' + fmtMoneyMinor(row.invoicedMinor, row.currency)">
                    <span class="bar issued" [style.width.%]="monthBarWidth(row.invoicedMinor)"></span>
                  </div>
                  <div class="bar-track" [title]="'Encaissé : ' + fmtMoneyMinor(row.paidMinor, row.currency)">
                    <span class="bar ok" [style.width.%]="monthBarWidth(row.paidMinor)"></span>
                  </div>
                </div>
                <span class="bar-nums">
                  {{ row.invoiceCount }} fact. / {{ fmtMoneyMinor(row.invoicedMinor, row.currency) }} / {{ fmtMoneyMinor(row.paidMinor, row.currency) }}
                </span>
              </div>
            }
          </div>
        }
        <p class="hint">
          Facturé par mois d’émission (UTC) des factures ISSUED/PAID ; encaissé par date de réception
          des paiements. Les brouillons et factures annulées sont exclus.
        </p>
      </section>
    }

    <section class="card">
      <div class="card-head">
        <h2>Offres et tarifs ({{ plans().length }})</h2>
        <div class="filter-row">
          <label for="bil-plan-status">Statut</label>
          <select id="bil-plan-status" name="planStatus" [ngModel]="planStatus()" (ngModelChange)="onPlanStatusChange($event)">
            <option value="">Tous</option>
            <option value="ACTIVE">ACTIVE</option>
            <option value="RETIRED">RETIRED</option>
          </select>
        </div>
      </div>
      <p class="hint">
        Montants en unités mineures côté API (centimes) ; la saisie accepte les unités à 2 décimales
        maximum. Une offre retirée n’accepte plus de nouvel abonnement mais les abonnements existants
        restent facturables. Sans édition, l’offre est globale (toutes éditions).
      </p>
      <form class="ops-form" (ngSubmit)="createPlan()">
        <div class="field">
          <label for="bp-code">Code *</label>
          <input
            id="bp-code"
            name="code"
            maxlength="40"
            placeholder="ex. pro-mensuel"
            required
            [ngModel]="planForm().code"
            (ngModelChange)="patchPlan({ code: $event })"
          />
        </div>
        <div class="field">
          <label for="bp-name">Nom commercial *</label>
          <input
            id="bp-name"
            name="name"
            maxlength="120"
            required
            [ngModel]="planForm().name"
            (ngModelChange)="patchPlan({ name: $event })"
          />
        </div>
        <div class="field">
          <label for="bp-edition">Édition</label>
          <select
            id="bp-edition"
            name="editionCode"
            [ngModel]="planForm().editionCode"
            (ngModelChange)="patchPlan({ editionCode: $event })"
          >
            <option value="">Toutes éditions (offre globale)</option>
            @for (e of editions.editions(); track e.code) {
              <option [value]="e.code">{{ e.label }} ({{ e.code }})</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="bp-currency">Devise *</label>
          <select
            id="bp-currency"
            name="currency"
            [ngModel]="planForm().currency"
            (ngModelChange)="patchPlan({ currency: $event })"
          >
            <option value="EUR">EUR</option>
            <option value="USD">USD</option>
            <option value="GBP">GBP</option>
            <option value="CHF">CHF</option>
          </select>
        </div>
        <div class="field">
          <label for="bp-interval">Périodicité *</label>
          <select
            id="bp-interval"
            name="interval"
            [ngModel]="planForm().interval"
            (ngModelChange)="patchPlan({ interval: $event })"
          >
            <option value="MONTHLY">Mensuelle</option>
            <option value="YEARLY">Annuelle</option>
          </select>
        </div>
        <div class="field">
          <label for="bp-amount">Montant unitaire HT *</label>
          <input
            id="bp-amount"
            name="amount"
            inputmode="decimal"
            placeholder="ex. 49.90"
            required
            [ngModel]="planForm().amount"
            (ngModelChange)="patchPlan({ amount: $event })"
          />
        </div>
        <div class="field">
          <label for="bp-tax">Taux de TVA (%)</label>
          <input
            id="bp-tax"
            name="taxRate"
            inputmode="decimal"
            placeholder="0"
            [ngModel]="planForm().taxRate"
            (ngModelChange)="patchPlan({ taxRate: $event })"
          />
        </div>
        <div class="field">
          <label for="bp-reason">Motif * (8 caractères min.)</label>
          <input
            id="bp-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="planForm().reason"
            (ngModelChange)="patchPlan({ reason: $event })"
          />
        </div>
        <div class="field">
          <label for="bp-stepup">Code TOTP *</label>
          <input
            id="bp-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="planForm().stepUp"
            (ngModelChange)="patchPlan({ stepUp: $event })"
          />
        </div>
        <div class="form-actions">
          <button class="btn" id="bp-submit" type="submit" [disabled]="busy()">
            {{ busy() ? 'Ajout…' : 'Ajouter l’offre' }}
          </button>
        </div>
      </form>

      @if (retirePlanTarget(); as target) {
        <div class="action-box">
          <h3>Retirer l’offre « {{ target.name }} » ({{ target.code }})</h3>
          <p class="hint">Opération L2 : motif et code TOTP requis. Les abonnements existants restent facturables.</p>
          <form class="ops-form" (ngSubmit)="retirePlan()">
            <div class="field">
              <label for="bp-retire-reason">Motif * (8 caractères min.)</label>
              <input
                id="bp-retire-reason"
                name="retireReason"
                maxlength="500"
                required
                [ngModel]="retireForm().reason"
                (ngModelChange)="patchRetire({ reason: $event })"
              />
            </div>
            <div class="field">
              <label for="bp-retire-stepup">Code TOTP *</label>
              <input
                id="bp-retire-stepup"
                name="retireStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="retireForm().stepUp"
                (ngModelChange)="patchRetire({ stepUp: $event })"
              />
            </div>
            <div class="form-actions">
              <button class="btn danger" id="bp-retire-submit" type="submit" [disabled]="busy()">Confirmer le retrait</button>
              <button class="btn ghost" type="button" (click)="retirePlanTarget.set(null)">Annuler</button>
            </div>
          </form>
        </div>
      }

      @if (plans().length === 0) {
        <p class="empty">{{ loadingPlans() ? 'Chargement…' : 'Aucune offre pour ce filtre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Offre</th>
                <th>Édition</th>
                <th>Devise / périodicité</th>
                <th>Montant unitaire HT</th>
                <th>TVA</th>
                <th>Statut</th>
                <th>Créée le</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              @for (p of plans(); track p.id) {
                <tr [attr.data-plan-code]="p.code">
                  <td>
                    <strong>{{ p.name }}</strong>
                    <div class="small muted mono">{{ p.code }}</div>
                  </td>
                  <td>
                    @if (p.editionCode) {
                      <span class="badge edition">{{ p.editionCode }}</span>
                    } @else {
                      <span class="small muted">Toutes éditions</span>
                    }
                  </td>
                  <td>{{ p.currency }} · {{ p.interval === 'MONTHLY' ? 'Mensuelle' : 'Annuelle' }}</td>
                  <td>{{ fmtMoneyMinor(p.unitAmountMinor, p.currency) }}</td>
                  <td>{{ p.taxRateBp / 100 }} %</td>
                  <td>
                    <span [class]="badgeClass(billingPlanTone(p.status))">{{ p.status }}</span>
                  </td>
                  <td>{{ fmtDateTime(p.createdAt) }}</td>
                  <td class="actions">
                    @if (p.status === 'ACTIVE') {
                      <button class="btn danger small" type="button" (click)="pickRetirePlan(p)">Retirer</button>
                    } @else {
                      <span class="small muted">{{ p.retiredReason || '—' }}</span>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        @if (plansCursor()) {
          <div class="ops-actions">
            <button class="btn ghost small" id="bil-plans-more" type="button" (click)="loadMorePlans()" [disabled]="loadingPlans()">
              Charger plus
            </button>
          </div>
        }
      }
    </section>

    <section class="card">
      <div class="card-head">
        <h2>Abonnements ({{ subscriptions().length }})</h2>
        <div class="filter-row">
          <label for="bil-sub-status">Statut</label>
          <select id="bil-sub-status" name="subStatus" [ngModel]="subStatus()" (ngModelChange)="onSubStatusChange($event)">
            <option value="">Tous</option>
            <option value="ACTIVE">ACTIVE</option>
            <option value="ENDED">ENDED</option>
          </select>
        </div>
      </div>
      <p class="hint">
        Un abonnement lie un client actif à une offre active et fige l’édition de l’offre. Le MRR
        normalisé d’un abonnement annuel est son montant divisé par 12 (arrondi au centime).
      </p>
      <form class="ops-form" (ngSubmit)="createSubscription()">
        <div class="field">
          <label for="bs-customer">Client *</label>
          <select
            id="bs-customer"
            name="customerId"
            required
            [ngModel]="subForm().customerId"
            (ngModelChange)="patchSub({ customerId: $event })"
          >
            <option value="">Sélectionner un client</option>
            @for (c of customers(); track c.id) {
              <option [value]="c.id">{{ c.name }}{{ c.status === 'ACTIVE' ? '' : ' (inactif)' }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="bs-plan">Offre active *</label>
          <select
            id="bs-plan"
            name="planId"
            required
            [ngModel]="subForm().planId"
            (ngModelChange)="patchSub({ planId: $event })"
          >
            <option value="">Sélectionner une offre</option>
            @for (p of activePlans(); track p.id) {
              <option [value]="p.id">{{ p.name }} ({{ p.code }}) · {{ fmtMoneyMinor(p.unitAmountMinor, p.currency) }} / {{ p.interval === 'MONTHLY' ? 'mois' : 'an' }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="bs-qty">Quantité *</label>
          <input
            id="bs-qty"
            name="quantity"
            type="number"
            min="1"
            max="1000"
            required
            [ngModel]="subForm().quantity"
            (ngModelChange)="patchSub({ quantity: asText($event) })"
          />
        </div>
        <div class="field">
          <label for="bs-start">Début (UTC, défaut aujourd’hui)</label>
          <input
            id="bs-start"
            name="startsOn"
            type="date"
            [ngModel]="subForm().startsOn"
            (ngModelChange)="patchSub({ startsOn: $event })"
          />
        </div>
        <div class="field">
          <label for="bs-reason">Motif * (8 caractères min.)</label>
          <input
            id="bs-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="subForm().reason"
            (ngModelChange)="patchSub({ reason: $event })"
          />
        </div>
        <div class="field">
          <label for="bs-stepup">Code TOTP *</label>
          <input
            id="bs-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="subForm().stepUp"
            (ngModelChange)="patchSub({ stepUp: $event })"
          />
        </div>
        <div class="form-actions">
          <button class="btn" id="bs-submit" type="submit" [disabled]="busy()">
            {{ busy() ? 'Création…' : 'Créer l’abonnement' }}
          </button>
        </div>
      </form>

      @if (endSubTarget(); as target) {
        <div class="action-box">
          <h3>Résilier l’abonnement de {{ target.customerName }} ({{ target.planName }})</h3>
          <p class="hint">Opération L2 : motif et code TOTP requis. La date de fin effective est la date du jour (UTC).</p>
          <form class="ops-form" (ngSubmit)="endSubscription()">
            <div class="field">
              <label for="bs-end-reason">Motif * (8 caractères min.)</label>
              <input
                id="bs-end-reason"
                name="endReason"
                maxlength="500"
                required
                [ngModel]="endForm().reason"
                (ngModelChange)="patchEnd({ reason: $event })"
              />
            </div>
            <div class="field">
              <label for="bs-end-stepup">Code TOTP *</label>
              <input
                id="bs-end-stepup"
                name="endStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="endForm().stepUp"
                (ngModelChange)="patchEnd({ stepUp: $event })"
              />
            </div>
            <div class="form-actions">
              <button class="btn danger" id="bs-end-submit" type="submit" [disabled]="busy()">Confirmer la résiliation</button>
              <button class="btn ghost" type="button" (click)="endSubTarget.set(null)">Annuler</button>
            </div>
          </form>
        </div>
      }

      @if (subscriptions().length === 0) {
        <p class="empty">{{ loadingSubs() ? 'Chargement…' : 'Aucun abonnement pour ce filtre.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Client / offre</th>
                <th>Édition</th>
                <th>Qté</th>
                <th>MRR normalisé</th>
                <th>Statut</th>
                <th>Début / fin</th>
                <th>Créé le</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              @for (s of subscriptions(); track s.id) {
                <tr>
                  <td>
                    <strong>{{ s.customerName }}</strong>
                    <div class="small muted">{{ s.planName }} · <span class="mono">{{ s.planCode }}</span></div>
                  </td>
                  <td>
                    @if (s.editionCode) {
                      <span class="badge edition">{{ s.editionCode }}</span>
                    } @else {
                      <span class="small muted">Toutes éditions</span>
                    }
                  </td>
                  <td>{{ s.quantity }}</td>
                  <td>
                    <strong>{{ fmtMoneyMinor(s.monthlyRecurringMinor, s.currency) }}</strong>
                    <div class="small muted">
                      {{ s.interval === 'MONTHLY' ? 'mensuel' : 'annuel / 12' }} · unité {{ fmtMoneyMinor(s.unitAmountMinor, s.currency) }}
                    </div>
                  </td>
                  <td>
                    <span [class]="badgeClass(billingSubscriptionTone(s.status))">{{ s.status }}</span>
                  </td>
                  <td>
                    {{ fmtIsoDate(s.startsOn) }}
                    @if (s.endsOn) {
                      <div class="small muted">fin {{ fmtIsoDate(s.endsOn) }}</div>
                    }
                  </td>
                  <td>{{ fmtDateTime(s.createdAt) }}</td>
                  <td class="actions">
                    @if (s.status === 'ACTIVE') {
                      <button class="btn danger small" type="button" (click)="pickEndSubscription(s)">Résilier</button>
                    } @else {
                      <span class="small muted">{{ s.endedReason || '—' }}</span>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        @if (subscriptionsCursor()) {
          <div class="ops-actions">
            <button class="btn ghost small" id="bil-subs-more" type="button" (click)="loadMoreSubscriptions()" [disabled]="loadingSubs()">
              Charger plus
            </button>
          </div>
        }
      }
    </section>

    <section class="card">
      <div class="card-head">
        <h2>Factures ({{ invoices().length }})</h2>
        <div class="filter-row">
          <label for="bil-inv-status">Statut</label>
          <select id="bil-inv-status" name="invStatus" [ngModel]="invStatus()" (ngModelChange)="onInvStatusChange($event)">
            <option value="">Tous</option>
            <option value="DRAFT">DRAFT</option>
            <option value="ISSUED">ISSUED</option>
            <option value="PAID">PAID</option>
            <option value="VOID">VOID</option>
          </select>
          <label for="bil-inv-overdue">Échéance</label>
          <select id="bil-inv-overdue" name="invOverdue" [ngModel]="invOverdue()" (ngModelChange)="onInvOverdueChange($event)">
            <option value="">Toutes</option>
            <option value="true">En retard</option>
            <option value="false">Hors retard</option>
          </select>
        </div>
      </div>
      <p class="hint">
        Génération explicite d’un brouillon par période (aucune facturation automatique). Une seule
        facture non annulée par abonnement et par début de période. L’émission fige la facture, fixe
        l’échéance (30 jours par défaut) et enregistre la version CGV acceptée. Les relances
        planifiées (niveaux 1 à 3) sont déclenchées par le planificateur sur factures échues.
      </p>
      <form class="ops-form" (ngSubmit)="createInvoice()">
        <div class="field">
          <label for="bi-subscription">Abonnement *</label>
          <select
            id="bi-subscription"
            name="subscriptionId"
            required
            [ngModel]="invoiceForm().subscriptionId"
            (ngModelChange)="patchInvoice({ subscriptionId: $event })"
          >
            <option value="">Sélectionner un abonnement</option>
            @for (s of subscriptions(); track s.id) {
              <option [value]="s.id">
                {{ s.customerName }} · {{ s.planName }} · qté {{ s.quantity }} · {{ s.currency }}
              </option>
            }
          </select>
        </div>
        <div class="field">
          <label for="bi-period-start">Début de période *</label>
          <input
            id="bi-period-start"
            name="periodStart"
            type="date"
            required
            [ngModel]="invoiceForm().periodStart"
            (ngModelChange)="patchInvoice({ periodStart: $event })"
          />
        </div>
        <div class="field">
          <label for="bi-period-end">Fin de période *</label>
          <input
            id="bi-period-end"
            name="periodEnd"
            type="date"
            required
            [ngModel]="invoiceForm().periodEnd"
            (ngModelChange)="patchInvoice({ periodEnd: $event })"
          />
        </div>
        <div class="field">
          <label for="bi-reason">Motif * (8 caractères min.)</label>
          <input
            id="bi-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="invoiceForm().reason"
            (ngModelChange)="patchInvoice({ reason: $event })"
          />
        </div>
        <div class="field">
          <label for="bi-stepup">Code TOTP *</label>
          <input
            id="bi-stepup"
            name="stepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="invoiceForm().stepUp"
            (ngModelChange)="patchInvoice({ stepUp: $event })"
          />
        </div>
        <div class="form-actions">
          <button class="btn" id="bi-submit" type="submit" [disabled]="busy()">
            {{ busy() ? 'Génération…' : 'Générer le brouillon' }}
          </button>
        </div>
      </form>

      @if (invoices().length === 0) {
        <p class="empty">{{ loadingInvoices() ? 'Chargement…' : 'Aucune facture pour ces filtres.' }}</p>
      } @else {
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Numéro</th>
                <th>Client / offre</th>
                <th>Période</th>
                <th>Total TTC</th>
                <th>Encaissé / solde</th>
                <th>Statut</th>
                <th>Échéance</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              @for (i of invoices(); track i.id) {
                <tr [class.selected]="detail()?.id === i.id">
                  <td>
                    <strong class="mono">{{ i.number }}</strong>
                    <div class="small muted">{{ i.currency }} · {{ i.quantity }} × {{ fmtMoneyMinor(i.unitAmountMinor, i.currency) }}</div>
                  </td>
                  <td>
                    {{ i.customerName }}
                    <div class="small muted">{{ i.planName }}</div>
                  </td>
                  <td>
                    {{ fmtIsoDate(i.periodStart) }} → {{ fmtIsoDate(i.periodEnd) }}
                  </td>
                  <td>
                    <strong>{{ fmtMoneyMinor(i.totalMinor, i.currency) }}</strong>
                    <div class="small muted">HT {{ fmtMoneyMinor(i.subtotalMinor, i.currency) }} · TVA {{ fmtMoneyMinor(i.taxMinor, i.currency) }}</div>
                  </td>
                  <td>
                    {{ fmtMoneyMinor(i.paidMinor, i.currency) }}
                    @if (i.creditedMinor > 0) {
                      <div class="small muted">avoirs {{ fmtMoneyMinor(i.creditedMinor, i.currency) }}</div>
                    }
                    <div class="small muted">solde {{ fmtMoneyMinor(i.balanceMinor, i.currency) }}</div>
                  </td>
                  <td>
                    <span [class]="badgeClass(billingInvoiceTone(i.status))">{{ i.status }}</span>
                    @if (i.overdue) {
                      <div><span class="badge danger">EN RETARD</span></div>
                    }
                  </td>
                  <td>{{ fmtIsoDate(i.dueDate) }}</td>
                  <td class="actions">
                    <button class="btn ghost small" type="button" (click)="openInvoice(i.id)" [disabled]="loadingDetail()">
                      {{ detail()?.id === i.id ? 'Actualiser' : 'Gérer' }}
                    </button>
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        @if (invoicesCursor()) {
          <div class="ops-actions">
            <button class="btn ghost small" id="bil-inv-more" type="button" (click)="loadMoreInvoices()" [disabled]="loadingInvoices()">
              Charger plus
            </button>
          </div>
        }
      }
    </section>

    <section class="card" id="bil-export">
      <div class="card-head">
        <h2>Export comptable</h2>
      </div>
      <p class="hint">
        Export CSV déterministe des factures émises, avoirs et paiements sur une période (366 jours
        maximum), ventilé par devise et trié par devise, date, type et numéro. Plafond explicite avec
        troncature signalée, empreinte SHA-256 de l’export et audit ACCOUNTING_EXPORT_GENERATED.
        Aucun agrégat inter-devises.
      </p>
      <form class="ops-form" (ngSubmit)="exportAccounting()">
        <div class="field">
          <label for="bil-export-from">Du *</label>
          <input
            id="bil-export-from"
            name="exportFrom"
            type="date"
            required
            [ngModel]="exportForm().from"
            (ngModelChange)="patchExport({ from: $event })"
          />
        </div>
        <div class="field">
          <label for="bil-export-to">Au *</label>
          <input
            id="bil-export-to"
            name="exportTo"
            type="date"
            required
            [ngModel]="exportForm().to"
            (ngModelChange)="patchExport({ to: $event })"
          />
        </div>
        <div class="field">
          <label for="bil-export-currency">Devise (optionnelle)</label>
          <input
            id="bil-export-currency"
            name="exportCurrency"
            maxlength="3"
            placeholder="EUR"
            [ngModel]="exportForm().currency"
            (ngModelChange)="patchExport({ currency: $event })"
          />
        </div>
        <div class="form-actions">
          <button class="btn" id="bil-export-submit" type="submit" [disabled]="exporting()">
            {{ exporting() ? 'Export…' : 'Télécharger l’export CSV' }}
          </button>
        </div>
      </form>
    </section>

    @if (detail(); as inv) {
      <section class="card" id="bil-detail">
        <div class="card-head">
          <h2>Facture <span class="mono">{{ inv.number }}</span></h2>
          <div class="chips">
            <span [class]="badgeClass(billingInvoiceTone(inv.status))">{{ inv.status }}</span>
            @if (inv.overdue) {
              <span class="badge danger">EN RETARD</span>
            }
            <button class="btn ghost small" type="button" (click)="closeDetail()">Fermer</button>
          </div>
        </div>
        <div class="metric-rows">
          <div class="metric-row">
            <span>Client / offre</span>
            <span>{{ inv.customerName }} · {{ inv.planName }} (<span class="mono">{{ inv.planCode }}</span>)</span>
          </div>
          <div class="metric-row">
            <span>Édition</span>
            <span>{{ inv.editionCode || 'Toutes éditions' }}</span>
          </div>
          <div class="metric-row">
            <span>Période</span>
            <span>{{ fmtIsoDate(inv.periodStart) }} → {{ fmtIsoDate(inv.periodEnd) }}</span>
          </div>
          <div class="metric-row">
            <span>Calcul</span>
            <span>{{ inv.quantity }} × {{ fmtMoneyMinor(inv.unitAmountMinor, inv.currency) }} HT · TVA {{ inv.taxRateBp / 100 }} %</span>
          </div>
          <div class="metric-row">
            <span>Sous-total HT / TVA / total TTC</span>
            <span>
              <strong>{{ fmtMoneyMinor(inv.subtotalMinor, inv.currency) }}</strong> /
              {{ fmtMoneyMinor(inv.taxMinor, inv.currency) }} /
              <strong>{{ fmtMoneyMinor(inv.totalMinor, inv.currency) }}</strong>
            </span>
          </div>
          <div class="metric-row">
            <span>TVA / mention légale</span>
            <span>{{ inv.vatMention || ('TVA ' + (inv.taxRateBp / 100) + ' %') }}</span>
          </div>
          <div class="metric-row">
            <span>Version CGV</span>
            <span>{{ inv.cgvVersion || 'Non émise — version fixée à l’émission' }}</span>
          </div>
          <div class="metric-row">
            <span>Encaissé / avoirs / solde</span>
            <span>
              {{ fmtMoneyMinor(inv.paidMinor, inv.currency) }} /
              {{ fmtMoneyMinor(inv.creditedMinor ?? 0, inv.currency) }} /
              <strong>{{ fmtMoneyMinor(inv.balanceMinor, inv.currency) }}</strong>
            </span>
          </div>
          <div class="metric-row">
            <span>Émission / échéance / paiement</span>
            <span>{{ fmtDateTime(inv.issuedAt) }} · {{ fmtIsoDate(inv.dueDate) }} · {{ fmtDateTime(inv.paidAt) }}</span>
          </div>
          @if (inv.voidedAt) {
            <div class="metric-row">
              <span>Annulée le</span>
              <span>{{ fmtDateTime(inv.voidedAt) }} — {{ inv.voidedReason || '—' }}</span>
            </div>
          }
          <div class="metric-row">
            <span>Identifiants</span>
            <span class="mono small">facture {{ shortId(inv.id) }} · abonnement {{ shortId(inv.subscriptionId) }} · client {{ shortId(inv.customerId) }}</span>
          </div>
        </div>

        <h3>Paiements enregistrés ({{ (inv.payments ?? []).length }})</h3>
        @if ((inv.payments ?? []).length === 0) {
          <p class="empty">Aucun paiement enregistré pour cette facture.</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Reçu le</th>
                  <th>Méthode</th>
                  <th>Référence</th>
                  <th>Montant</th>
                  <th>Note</th>
                  <th>Enregistré le</th>
                </tr>
              </thead>
              <tbody>
                @for (p of inv.payments ?? []; track p.id) {
                  <tr>
                    <td>{{ fmtIsoDate(p.receivedOn) }}</td>
                    <td>{{ paymentMethodLabel(p.method) }}</td>
                    <td class="mono small">{{ p.reference || '—' }}</td>
                    <td><strong>{{ fmtMoneyMinor(p.amountMinor, p.currency) }}</strong></td>
                    <td class="small">{{ p.note || '—' }}</td>
                    <td>{{ fmtDateTime(p.recordedAt) }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }

        <h3>Avoirs ({{ creditNotes().length }})</h3>
        <p class="hint">
          Avoirs émis sur facture émise (numérotation AV-AAAA-XXXXXX). Un avoir réduit le solde sans
          modifier la facture ; il est refusé sur brouillon, facture annulée ou au-delà du solde
          restant. La TVA est ventilée au centime selon le taux de la facture.
        </p>
        @if (creditNotes().length === 0) {
          <p class="empty">{{ loadingCreditNotes() ? 'Chargement…' : 'Aucun avoir émis pour cette facture.' }}</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Numéro</th>
                  <th>Émis le</th>
                  <th>Sous-total HT</th>
                  <th>TVA</th>
                  <th>Total avoir</th>
                  <th>Motif</th>
                </tr>
              </thead>
              <tbody>
                @for (cn of creditNotes(); track cn.id) {
                  <tr>
                    <td><strong class="mono">{{ cn.number }}</strong></td>
                    <td>{{ fmtDateTime(cn.issuedAt) }}</td>
                    <td>{{ fmtMoneyMinor(cn.subtotalMinor, cn.currency) }}</td>
                    <td>
                      {{ fmtMoneyMinor(cn.taxMinor, cn.currency) }}
                      <span class="small muted">({{ cn.taxRateBp / 100 }} %)</span>
                    </td>
                    <td><strong>{{ fmtMoneyMinor(cn.totalMinor, cn.currency) }}</strong></td>
                    <td class="small">{{ cn.reason }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
        @if (inv.status === 'ISSUED' && inv.balanceMinor > 0) {
          <div class="action-box">
            <h3>Émettre un avoir</h3>
            <p class="hint">
              Montant HT en {{ inv.currency }} ; la TVA ({{ inv.taxRateBp / 100 }} %) est calculée au
              centime et le total doit rester dans le solde de
              {{ fmtMoneyMinor(inv.balanceMinor, inv.currency) }}. Opération L2 idempotente avec
              step-up et audit CREDIT_NOTE_ISSUED.
            </p>
            <form class="ops-form" (ngSubmit)="issueCreditNote()">
              <div class="field">
                <label for="inv-cn-amount">Montant HT * ({{ inv.currency }})</label>
                <input
                  id="inv-cn-amount"
                  name="cnAmount"
                  inputmode="decimal"
                  required
                  [ngModel]="creditNoteForm().amount"
                  (ngModelChange)="patchCreditNote({ amount: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-cn-reason">Motif * (8 caractères min.)</label>
                <input
                  id="inv-cn-reason"
                  name="cnReason"
                  maxlength="500"
                  required
                  [ngModel]="creditNoteForm().reason"
                  (ngModelChange)="patchCreditNote({ reason: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-cn-stepup">Code TOTP *</label>
                <input
                  id="inv-cn-stepup"
                  name="cnStepUp"
                  inputmode="numeric"
                  maxlength="6"
                  autocomplete="one-time-code"
                  required
                  [ngModel]="creditNoteForm().stepUp"
                  (ngModelChange)="patchCreditNote({ stepUp: $event })"
                />
              </div>
              <div class="form-actions">
                <button class="btn" id="inv-cn-submit" type="submit" [disabled]="busy()">Émettre l’avoir</button>
              </div>
            </form>
          </div>
        }

        <h3>Relances ({{ reminders().length }})</h3>
        <p class="hint">
          Relances planifiées automatiques par niveau (1 à 3, cadence configurée) et relances
          manuelles idempotentes. Aucune relance sur facture soldée, annulée ou ayant un avoir total.
          Chaque envoi est audité INVOICE_REMINDER_SENT.
        </p>
        @if (reminders().length === 0) {
          <p class="empty">{{ loadingReminders() ? 'Chargement…' : 'Aucune relance envoyée pour cette facture.' }}</p>
        } @else {
          <div class="table-wrap">
            <table class="ops-table">
              <thead>
                <tr>
                  <th>Niveau</th>
                  <th>Déclencheur</th>
                  <th>Envoyée le</th>
                  <th>Motif</th>
                </tr>
              </thead>
              <tbody>
                @for (r of reminders(); track r.id) {
                  <tr>
                    <td><strong>N{{ r.level }}</strong></td>
                    <td><span class="badge">{{ r.trigger === 'AUTOMATIC' ? 'Automatique' : 'Manuelle' }}</span></td>
                    <td>{{ fmtDateTime(r.createdAt) }}</td>
                    <td class="small">{{ r.reason }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
        @if (inv.status === 'ISSUED' && inv.overdue && inv.balanceMinor > 0) {
          <div class="action-box">
            <h3>Envoyer une relance manuelle</h3>
            <p class="hint">
              Relance manuelle idempotente (step-up TOTP), limitée à 3 niveaux par facture ; le
              niveau suivant est attribué automatiquement. Refusée si la facture n’est pas en retard
              ou déjà relancée au niveau maximal.
            </p>
            <form class="ops-form" (ngSubmit)="sendReminder()">
              <div class="field">
                <label for="inv-rem-reason">Motif * (8 caractères min.)</label>
                <input
                  id="inv-rem-reason"
                  name="remReason"
                  maxlength="500"
                  required
                  [ngModel]="reminderForm().reason"
                  (ngModelChange)="patchReminder({ reason: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-rem-stepup">Code TOTP *</label>
                <input
                  id="inv-rem-stepup"
                  name="remStepUp"
                  inputmode="numeric"
                  maxlength="6"
                  autocomplete="one-time-code"
                  required
                  [ngModel]="reminderForm().stepUp"
                  (ngModelChange)="patchReminder({ stepUp: $event })"
                />
              </div>
              <div class="form-actions">
                <button class="btn" id="inv-rem-submit" type="submit" [disabled]="busy()">Envoyer la relance</button>
              </div>
            </form>
          </div>
        }

        @if (inv.status === 'DRAFT') {
          <div class="action-box">
            <h3>Émettre la facture</h3>
            <p class="hint">
              Opération L2 idempotente : motif, code TOTP et clé d’idempotence requis. Sans échéance
              explicite, l’échéance est fixée à 30 jours. La version CGV est enregistrée à l’émission
              (version par défaut configurée si omise ; version invalide refusée). Une facture émise
              ne peut plus être modifiée.
            </p>
            <form class="ops-form" (ngSubmit)="issueInvoice()">
              <div class="field">
                <label for="inv-issue-cgv">Version CGV (optionnelle, défaut configuré)</label>
                <input
                  id="inv-issue-cgv"
                  name="cgvVersion"
                  maxlength="20"
                  placeholder="2026.1"
                  [ngModel]="issueForm().cgvVersion"
                  (ngModelChange)="patchIssue({ cgvVersion: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-issue-due">Échéance (optionnelle, défaut +30 j)</label>
                <input
                  id="inv-issue-due"
                  name="dueDate"
                  type="date"
                  [ngModel]="issueForm().dueDate"
                  (ngModelChange)="patchIssue({ dueDate: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-issue-reason">Motif * (8 caractères min.)</label>
                <input
                  id="inv-issue-reason"
                  name="issueReason"
                  maxlength="500"
                  required
                  [ngModel]="issueForm().reason"
                  (ngModelChange)="patchIssue({ reason: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-issue-stepup">Code TOTP *</label>
                <input
                  id="inv-issue-stepup"
                  name="issueStepUp"
                  inputmode="numeric"
                  maxlength="6"
                  autocomplete="one-time-code"
                  required
                  [ngModel]="issueForm().stepUp"
                  (ngModelChange)="patchIssue({ stepUp: $event })"
                />
              </div>
              <div class="form-actions">
                <button class="btn" id="inv-issue-submit" type="submit" [disabled]="busy()">Émettre</button>
              </div>
            </form>
          </div>
        }

        @if (inv.status === 'ISSUED' && inv.balanceMinor > 0) {
          <div class="action-box">
            <h3>Encaisser un paiement</h3>
            <p class="hint">
              Encaissement manuel (virement, chèque, espèces ou autre) en devise de la facture
              ({{ inv.currency }}) : aucun connecteur de paiement et aucune donnée de carte. Opération
              L2 idempotente ; le montant ne peut pas dépasser le solde de
              {{ fmtMoneyMinor(inv.balanceMinor, inv.currency) }} (avoirs déduits). Un paiement total
              passe la facture en PAYÉ.
            </p>
            <form class="ops-form" (ngSubmit)="recordPayment()">
              <div class="field">
                <label for="inv-pay-amount">Montant encaissé * ({{ inv.currency }})</label>
                <input
                  id="inv-pay-amount"
                  name="payAmount"
                  inputmode="decimal"
                  required
                  [ngModel]="paymentForm().amount"
                  (ngModelChange)="patchPayment({ amount: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-pay-method">Méthode *</label>
                <select
                  id="inv-pay-method"
                  name="payMethod"
                  [ngModel]="paymentForm().method"
                  (ngModelChange)="patchPayment({ method: $event })"
                >
                  <option value="BANK_TRANSFER">Virement</option>
                  <option value="CHECK">Chèque</option>
                  <option value="CASH">Espèces</option>
                  <option value="OTHER">Autre</option>
                </select>
              </div>
              <div class="field">
                <label for="inv-pay-reference">Référence (optionnelle)</label>
                <input
                  id="inv-pay-reference"
                  name="payReference"
                  maxlength="120"
                  [ngModel]="paymentForm().reference"
                  (ngModelChange)="patchPayment({ reference: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-pay-date">Reçu le (défaut aujourd’hui)</label>
                <input
                  id="inv-pay-date"
                  name="payDate"
                  type="date"
                  [ngModel]="paymentForm().receivedOn"
                  (ngModelChange)="patchPayment({ receivedOn: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-pay-note">Note (optionnelle)</label>
                <input
                  id="inv-pay-note"
                  name="payNote"
                  maxlength="300"
                  [ngModel]="paymentForm().note"
                  (ngModelChange)="patchPayment({ note: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-pay-reason">Motif * (8 caractères min.)</label>
                <input
                  id="inv-pay-reason"
                  name="payReason"
                  maxlength="500"
                  required
                  [ngModel]="paymentForm().reason"
                  (ngModelChange)="patchPayment({ reason: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-pay-stepup">Code TOTP *</label>
                <input
                  id="inv-pay-stepup"
                  name="payStepUp"
                  inputmode="numeric"
                  maxlength="6"
                  autocomplete="one-time-code"
                  required
                  [ngModel]="paymentForm().stepUp"
                  (ngModelChange)="patchPayment({ stepUp: $event })"
                />
              </div>
              <div class="form-actions">
                <button class="btn" id="inv-pay-submit" type="submit" [disabled]="busy()">Enregistrer le paiement</button>
              </div>
            </form>
          </div>
        }

        @if (inv.status === 'DRAFT' || (inv.status === 'ISSUED' && inv.paidMinor === 0 && (inv.creditedMinor ?? 0) === 0)) {
          <div class="action-box">
            <h3>Annuler la facture</h3>
            <p class="hint">
              Opération L2 idempotente. Autorisée sur brouillon ou facture émise sans aucun paiement ni
              avoir ; refusée sur facture payée, partiellement encaissée ou ayant un avoir. Une
              facture annulée libère la période.
            </p>
            <form class="ops-form" (ngSubmit)="voidInvoice()">
              <div class="field">
                <label for="inv-void-reason">Motif * (8 caractères min.)</label>
                <input
                  id="inv-void-reason"
                  name="voidReason"
                  maxlength="500"
                  required
                  [ngModel]="voidForm().reason"
                  (ngModelChange)="patchVoid({ reason: $event })"
                />
              </div>
              <div class="field">
                <label for="inv-void-stepup">Code TOTP *</label>
                <input
                  id="inv-void-stepup"
                  name="voidStepUp"
                  inputmode="numeric"
                  maxlength="6"
                  autocomplete="one-time-code"
                  required
                  [ngModel]="voidForm().stepUp"
                  (ngModelChange)="patchVoid({ stepUp: $event })"
                />
              </div>
              <div class="form-actions">
                <button class="btn danger" id="inv-void-submit" type="submit" [disabled]="busy()">Annuler la facture</button>
              </div>
            </form>
          </div>
        }
      </section>
    }
  `,
})
export class BillingPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly editions = inject(EditionContext);

  readonly overview = signal<BillingOverview | null>(null);
  readonly plans = signal<BillingPlanView[]>([]);
  readonly plansCursor = signal<string | null>(null);
  readonly subscriptions = signal<BillingSubscriptionView[]>([]);
  readonly subscriptionsCursor = signal<string | null>(null);
  readonly invoices = signal<BillingInvoiceView[]>([]);
  readonly invoicesCursor = signal<string | null>(null);
  readonly customers = signal<Customer[]>([]);
  readonly detail = signal<BillingInvoiceView | null>(null);
  readonly creditNotes = signal<BillingCreditNoteView[]>([]);
  readonly reminders = signal<BillingReminderView[]>([]);

  readonly planStatus = signal('');
  readonly subStatus = signal('');
  readonly invStatus = signal('');
  readonly invOverdue = signal('');
  readonly chartCurrency = signal('');

  readonly loadingOverview = signal(false);
  readonly loadingPlans = signal(false);
  readonly loadingSubs = signal(false);
  readonly loadingInvoices = signal(false);
  readonly loadingDetail = signal(false);
  readonly loadingCreditNotes = signal(false);
  readonly loadingReminders = signal(false);
  readonly exporting = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');

  readonly retirePlanTarget = signal<BillingPlanView | null>(null);
  readonly endSubTarget = signal<BillingSubscriptionView | null>(null);

  readonly planForm = signal<PlanForm>({ ...EMPTY_PLAN });
  readonly retireForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly subForm = signal<SubForm>({ ...EMPTY_SUB });
  readonly endForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly invoiceForm = signal<InvoiceForm>({ ...EMPTY_INVOICE_FORM });
  readonly issueForm = signal<IssueForm>({ ...EMPTY_ISSUE });
  readonly paymentForm = signal<PaymentForm>({ ...EMPTY_PAYMENT });
  readonly voidForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly creditNoteForm = signal<CreditNoteForm>({ ...EMPTY_CREDIT_NOTE });
  readonly reminderForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly exportForm = signal<ExportForm>({ ...EMPTY_EXPORT });

  private planCreateKey = '';
  private planRetireKey = '';
  private subCreateKey = '';
  private subEndKey = '';
  private invoiceCreateKey = '';
  private invoiceIssueKey = '';
  private invoiceVoidKey = '';
  private paymentKey = '';
  private creditNoteKey = '';
  private reminderKey = '';

  protected readonly fmtDateTime = fmtDateTime;
  protected readonly fmtIsoDate = fmtIsoDate;
  protected readonly fmtMoneyMinor = fmtMoneyMinor;
  protected readonly paymentMethodLabel = paymentMethodLabel;
  protected readonly shortId = shortId;
  protected readonly billingInvoiceTone = billingInvoiceTone;
  protected readonly billingPlanTone = billingPlanTone;
  protected readonly billingSubscriptionTone = billingSubscriptionTone;

  readonly scopeLabel = computed(() => this.editions.label(this.editions.selected() || null));
  readonly activePlans = computed(() => this.plans().filter((p) => p.status === 'ACTIVE'));
  readonly primaryRevenue = computed(() => this.overview()?.revenue[0] ?? null);
  readonly primaryBalance = computed(() => this.overview()?.invoices.balances[0] ?? null);
  readonly otherBalances = computed(() => (this.overview()?.invoices.balances ?? []).slice(1));
  readonly chartCurrencies = computed(() => {
    const set = new Set<string>();
    for (const row of this.overview()?.monthly ?? []) {
      set.add(row.currency);
    }
    return Array.from(set).sort();
  });
  readonly chartRows = computed(() => {
    const rows = this.overview()?.monthly ?? [];
    const currencies = this.chartCurrencies();
    if (currencies.length === 0) {
      return [];
    }
    const selected = currencies.includes(this.chartCurrency()) ? this.chartCurrency() : currencies[0];
    return rows.filter((r) => r.currency === selected);
  });

  constructor() {
    this.loadCustomers();
    effect(() => {
      const selected = this.editions.selected();
      untracked(() => {
        this.planStatus.set('');
        this.subStatus.set('');
        this.invStatus.set('');
        this.invOverdue.set('');
        this.retirePlanTarget.set(null);
        this.endSubTarget.set(null);
        this.detail.set(null);
        this.creditNotes.set([]);
        this.reminders.set([]);
        this.error.set('');
        this.info.set('');
        this.reloadAll(selected);
      });
    });
  }

  private loadCustomers(): void {
    this.api.listCustomers(100).subscribe({
      next: (page) => this.customers.set(page.items),
      error: (err) => this.fail(err),
    });
  }

  badgeClass(toneClass: string): string {
    return toneClass ? 'badge ' + toneClass : 'badge';
  }

  asText(value: unknown): string {
    return String(value ?? '');
  }

  monthlyShare(rev: { monthlySubscriptions: number; yearlySubscriptions: number }): number {
    const total = rev.monthlySubscriptions + rev.yearlySubscriptions;
    return total > 0 ? Math.round((rev.monthlySubscriptions * 1000) / total) / 10 : 0;
  }

  yearlyShare(rev: { monthlySubscriptions: number; yearlySubscriptions: number }): number {
    const total = rev.monthlySubscriptions + rev.yearlySubscriptions;
    return total > 0 ? Math.round((rev.yearlySubscriptions * 1000) / total) / 10 : 0;
  }

  collectionTone(bal: BillingCurrencyBalance | null): string {
    const rate = bal?.collectionRatePercent;
    if (rate === null || rate === undefined) {
      return '';
    }
    if (rate >= 90) {
      return 'ok';
    }
    if (rate >= 70) {
      return 'warn';
    }
    return 'danger';
  }

  collectionWidth(bal: BillingCurrencyBalance | null): number {
    const rate = bal?.collectionRatePercent;
    if (rate === null || rate === undefined) {
      return 0;
    }
    const clamped = Math.max(0, Math.min(100, rate));
    return clamped > 0 ? Math.max(3, clamped) : 0;
  }

  rateLabel(bal: BillingCurrencyBalance | null): string {
    const rate = bal?.collectionRatePercent;
    return rate === null || rate === undefined
      ? '—'
      : rate.toLocaleString('fr-FR', { minimumFractionDigits: 1, maximumFractionDigits: 1 }) + ' %';
  }

  monthBarWidth(value: number): number {
    const max = Math.max(1, ...this.chartRows().flatMap((r: BillingMonthlyActivity) => [r.invoicedMinor, r.paidMinor]));
    return value <= 0 ? 0 : Math.max(3, Math.round((value * 100) / max));
  }

  // ---- Patches de formulaires ----

  patchPlan(patch: Partial<PlanForm>): void {
    this.planForm.update((f) => ({ ...f, ...patch }));
  }

  patchRetire(patch: Partial<SecureForm>): void {
    this.retireForm.update((f) => ({ ...f, ...patch }));
  }

  patchSub(patch: Partial<SubForm>): void {
    this.subForm.update((f) => ({ ...f, ...patch }));
  }

  patchEnd(patch: Partial<SecureForm>): void {
    this.endForm.update((f) => ({ ...f, ...patch }));
  }

  patchInvoice(patch: Partial<InvoiceForm>): void {
    this.invoiceForm.update((f) => ({ ...f, ...patch }));
  }

  patchIssue(patch: Partial<IssueForm>): void {
    this.issueForm.update((f) => ({ ...f, ...patch }));
  }

  patchPayment(patch: Partial<PaymentForm>): void {
    this.paymentForm.update((f) => ({ ...f, ...patch }));
  }

  patchVoid(patch: Partial<SecureForm>): void {
    this.voidForm.update((f) => ({ ...f, ...patch }));
  }

  patchCreditNote(patch: Partial<CreditNoteForm>): void {
    this.creditNoteForm.update((f) => ({ ...f, ...patch }));
  }

  patchReminder(patch: Partial<SecureForm>): void {
    this.reminderForm.update((f) => ({ ...f, ...patch }));
  }

  patchExport(patch: Partial<ExportForm>): void {
    this.exportForm.update((f) => ({ ...f, ...patch }));
  }

  // ---- Chargements ----

  reloadAll(edition: string | null = this.editions.selected() || null): void {
    this.error.set('');
    this.loadOverview(edition);
    this.reloadPlans(edition);
    this.reloadSubscriptions(edition);
    this.reloadInvoices(edition);
    const current = this.detail();
    if (current) {
      this.api.getBillingInvoice(current.id).subscribe({
        next: (inv) => this.detail.set(inv),
        error: () => this.detail.set(null),
      });
      this.loadInvoiceExtras(current.id);
    }
  }

  private loadInvoiceExtras(invoiceId: string): void {
    this.loadingCreditNotes.set(true);
    this.api.listBillingCreditNotes({ invoiceId }, null, 100).subscribe({
      next: (page) => {
        if (this.detail()?.id === invoiceId) {
          this.creditNotes.set(page.items);
        }
        this.loadingCreditNotes.set(false);
      },
      error: (err) => {
        this.loadingCreditNotes.set(false);
        this.fail(err);
      },
    });
    this.loadingReminders.set(true);
    this.api.listBillingReminders(invoiceId).subscribe({
      next: (rows) => {
        if (this.detail()?.id === invoiceId) {
          this.reminders.set(rows);
        }
        this.loadingReminders.set(false);
      },
      error: (err) => {
        this.loadingReminders.set(false);
        this.fail(err);
      },
    });
  }

  closeDetail(): void {
    this.detail.set(null);
    this.creditNotes.set([]);
    this.reminders.set([]);
    this.creditNoteKey = '';
    this.reminderKey = '';
    this.creditNoteForm.set({ ...EMPTY_CREDIT_NOTE });
    this.reminderForm.set({ ...EMPTY_SECURE });
  }

  private overviewSeq = 0;

  private loadOverview(edition: string | null): void {
    const seq = ++this.overviewSeq;
    this.loadingOverview.set(true);
    this.api.getBillingOverview(edition).subscribe({
      next: (ov) => {
        if (seq !== this.overviewSeq) {
          return;
        }
        this.overview.set(ov);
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

  private plansSeq = 0;

  private reloadPlans(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.plansSeq;
    this.loadingPlans.set(true);
    this.api.listBillingPlans(edition, { status: this.planStatus() || null }, null, 50).subscribe({
      next: (page) => {
        if (seq !== this.plansSeq) {
          return;
        }
        this.plans.set(page.items);
        this.plansCursor.set(page.nextCursor ?? null);
        this.loadingPlans.set(false);
      },
      error: (err) => {
        if (seq !== this.plansSeq) {
          return;
        }
        this.loadingPlans.set(false);
        this.fail(err);
      },
    });
  }

  loadMorePlans(): void {
    const cursor = this.plansCursor();
    if (!cursor || this.loadingPlans()) {
      return;
    }
    const seq = this.plansSeq;
    this.loadingPlans.set(true);
    this.api
      .listBillingPlans(this.editions.selected() || null, { status: this.planStatus() || null }, cursor, 50)
      .subscribe({
        next: (page) => {
          if (seq !== this.plansSeq) {
            return;
          }
          this.plans.update((rows) => [...rows, ...page.items]);
          this.plansCursor.set(page.nextCursor ?? null);
          this.loadingPlans.set(false);
        },
        error: (err) => {
          if (seq !== this.plansSeq) {
            return;
          }
          this.loadingPlans.set(false);
          this.fail(err);
        },
      });
  }

  onPlanStatusChange(value: string): void {
    this.planStatus.set(value);
    this.reloadPlans();
  }

  private subsSeq = 0;

  private reloadSubscriptions(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.subsSeq;
    this.loadingSubs.set(true);
    this.api.listBillingSubscriptions(edition, { status: this.subStatus() || null }, null, 50).subscribe({
      next: (page) => {
        if (seq !== this.subsSeq) {
          return;
        }
        this.subscriptions.set(page.items);
        this.subscriptionsCursor.set(page.nextCursor ?? null);
        this.loadingSubs.set(false);
      },
      error: (err) => {
        if (seq !== this.subsSeq) {
          return;
        }
        this.loadingSubs.set(false);
        this.fail(err);
      },
    });
  }

  loadMoreSubscriptions(): void {
    const cursor = this.subscriptionsCursor();
    if (!cursor || this.loadingSubs()) {
      return;
    }
    const seq = this.subsSeq;
    this.loadingSubs.set(true);
    this.api
      .listBillingSubscriptions(this.editions.selected() || null, { status: this.subStatus() || null }, cursor, 50)
      .subscribe({
        next: (page) => {
          if (seq !== this.subsSeq) {
            return;
          }
          this.subscriptions.update((rows) => [...rows, ...page.items]);
          this.subscriptionsCursor.set(page.nextCursor ?? null);
          this.loadingSubs.set(false);
        },
        error: (err) => {
          if (seq !== this.subsSeq) {
            return;
          }
          this.loadingSubs.set(false);
          this.fail(err);
        },
      });
  }

  onSubStatusChange(value: string): void {
    this.subStatus.set(value);
    this.reloadSubscriptions();
  }

  private invoicesSeq = 0;

  private reloadInvoices(edition: string | null = this.editions.selected() || null): void {
    const seq = ++this.invoicesSeq;
    this.loadingInvoices.set(true);
    this.api
      .listBillingInvoices(
        edition,
        {
          status: this.invStatus() || null,
          overdue: this.invOverdue() === '' ? null : this.invOverdue() === 'true',
        },
        null,
        50,
      )
      .subscribe({
        next: (page) => {
          if (seq !== this.invoicesSeq) {
            return;
          }
          this.invoices.set(page.items);
          this.invoicesCursor.set(page.nextCursor ?? null);
          this.loadingInvoices.set(false);
        },
        error: (err) => {
          if (seq !== this.invoicesSeq) {
            return;
          }
          this.loadingInvoices.set(false);
          this.fail(err);
        },
      });
  }

  loadMoreInvoices(): void {
    const cursor = this.invoicesCursor();
    if (!cursor || this.loadingInvoices()) {
      return;
    }
    const seq = this.invoicesSeq;
    this.loadingInvoices.set(true);
    this.api
      .listBillingInvoices(
        this.editions.selected() || null,
        {
          status: this.invStatus() || null,
          overdue: this.invOverdue() === '' ? null : this.invOverdue() === 'true',
        },
        cursor,
        50,
      )
      .subscribe({
        next: (page) => {
          if (seq !== this.invoicesSeq) {
            return;
          }
          this.invoices.update((rows) => [...rows, ...page.items]);
          this.invoicesCursor.set(page.nextCursor ?? null);
          this.loadingInvoices.set(false);
        },
        error: (err) => {
          if (seq !== this.invoicesSeq) {
            return;
          }
          this.loadingInvoices.set(false);
          this.fail(err);
        },
      });
  }

  onInvStatusChange(value: string): void {
    this.invStatus.set(value);
    this.reloadInvoices();
  }

  onInvOverdueChange(value: string): void {
    this.invOverdue.set(value);
    this.reloadInvoices();
  }

  openInvoice(id: string): void {
    this.error.set('');
    this.loadingDetail.set(true);
    this.api.getBillingInvoice(id).subscribe({
      next: (inv) => {
        if (this.detail()?.id !== inv.id) {
          this.invoiceIssueKey = '';
          this.invoiceVoidKey = '';
          this.paymentKey = '';
          this.creditNoteKey = '';
          this.reminderKey = '';
          this.creditNotes.set([]);
          this.reminders.set([]);
        }
        this.detail.set(inv);
        this.issueForm.set({ ...EMPTY_ISSUE });
        this.voidForm.set({ ...EMPTY_SECURE });
        this.creditNoteForm.set({ ...EMPTY_CREDIT_NOTE });
        this.reminderForm.set({ ...EMPTY_SECURE });
        this.paymentForm.set({
          ...EMPTY_PAYMENT,
          amount: inv.balanceMinor > 0 ? (inv.balanceMinor / 100).toFixed(2) : '',
          receivedOn: todayIso(),
        });
        this.loadInvoiceExtras(inv.id);
        this.loadingDetail.set(false);
      },
      error: (err) => {
        this.loadingDetail.set(false);
        this.fail(err);
      },
    });
  }

  pickRetirePlan(plan: BillingPlanView): void {
    this.retirePlanTarget.set(plan);
    this.retireForm.set({ ...EMPTY_SECURE });
    this.planRetireKey = '';
  }

  pickEndSubscription(sub: BillingSubscriptionView): void {
    this.endSubTarget.set(sub);
    this.endForm.set({ ...EMPTY_SECURE });
    this.subEndKey = '';
  }

  // ---- Mutations ----

  private secureOk(reason: string, stepUp: string): boolean {
    if (reason.trim().length < 8 || !/^\d{6}$/.test(stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return false;
    }
    return true;
  }

  private start(): void {
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
  }

  createPlan(): void {
    const f = this.planForm();
    const amountMinor = parseMajorToMinor(f.amount);
    const taxBp = parsePercentToBp(f.taxRate === '' ? '0' : f.taxRate);
    if (!f.code.trim() || !f.name.trim()) {
      this.error.set('Renseignez le code et le nom commercial de l’offre.');
      return;
    }
    if (amountMinor === null) {
      this.error.set('Montant unitaire invalide (unités avec 2 décimales maximum, ex. 49.90).');
      return;
    }
    if (taxBp === null || taxBp > 3000) {
      this.error.set('Taux de TVA invalide (0 à 30 %).');
      return;
    }
    if (!this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.planCreateKey) {
      this.planCreateKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .createBillingPlan(
        {
          code: f.code.trim(),
          name: f.name.trim(),
          editionCode: f.editionCode || null,
          currency: f.currency,
          interval: f.interval,
          unitAmountMinor: amountMinor,
          taxRateBp: taxBp,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.planCreateKey,
      )
      .subscribe({
        next: (plan) => {
          this.busy.set(false);
          this.planCreateKey = '';
          this.planForm.set({ ...EMPTY_PLAN });
          this.info.set(`Offre « ${plan.name} » ajoutée.`);
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  retirePlan(): void {
    const target = this.retirePlanTarget();
    const f = this.retireForm();
    if (!target || !this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.planRetireKey) {
      this.planRetireKey = newIdempotencyKey();
    }
    this.start();
    this.api.retireBillingPlan(target.id, f.reason.trim(), f.stepUp.trim(), this.planRetireKey).subscribe({
      next: (plan) => {
        this.busy.set(false);
        this.planRetireKey = '';
        this.retirePlanTarget.set(null);
        this.info.set(`Offre « ${plan.name} » retirée.`);
        this.reloadAll();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  createSubscription(): void {
    const f = this.subForm();
    const qty = Number.parseInt(f.quantity, 10);
    if (!f.customerId || !f.planId) {
      this.error.set('Sélectionnez un client et une offre active.');
      return;
    }
    if (!Number.isInteger(qty) || qty < 1 || qty > 1000) {
      this.error.set('La quantité doit être un entier entre 1 et 1000.');
      return;
    }
    if (!this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.subCreateKey) {
      this.subCreateKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .createBillingSubscription(
        {
          customerId: f.customerId,
          planId: f.planId,
          quantity: qty,
          startsOn: f.startsOn || null,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.subCreateKey,
      )
      .subscribe({
        next: (sub) => {
          this.busy.set(false);
          this.subCreateKey = '';
          this.subForm.set({ ...EMPTY_SUB });
          this.info.set(`Abonnement créé pour ${sub.customerName} (${sub.planName}).`);
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  endSubscription(): void {
    const target = this.endSubTarget();
    const f = this.endForm();
    if (!target || !this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.subEndKey) {
      this.subEndKey = newIdempotencyKey();
    }
    this.start();
    this.api.endBillingSubscription(target.id, f.reason.trim(), f.stepUp.trim(), this.subEndKey).subscribe({
      next: (sub) => {
        this.busy.set(false);
        this.subEndKey = '';
        this.endSubTarget.set(null);
        this.info.set(`Abonnement de ${sub.customerName} résilié.`);
        this.reloadAll();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  createInvoice(): void {
    const f = this.invoiceForm();
    if (!f.subscriptionId || !f.periodStart || !f.periodEnd) {
      this.error.set('Sélectionnez un abonnement et une période complète.');
      return;
    }
    if (f.periodEnd <= f.periodStart) {
      this.error.set('La fin de période doit être postérieure au début.');
      return;
    }
    if (!this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.invoiceCreateKey) {
      this.invoiceCreateKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .createBillingInvoice(
        {
          subscriptionId: f.subscriptionId,
          periodStart: f.periodStart,
          periodEnd: f.periodEnd,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.invoiceCreateKey,
      )
      .subscribe({
        next: (inv) => {
          this.busy.set(false);
          this.invoiceCreateKey = '';
          this.invoiceForm.set({ ...EMPTY_INVOICE_FORM });
          this.info.set(`Brouillon ${inv.number} généré (${fmtMoneyMinor(inv.totalMinor, inv.currency)}).`);
          this.invoiceIssueKey = '';
          this.invoiceVoidKey = '';
          this.paymentKey = '';
          this.creditNoteKey = '';
          this.reminderKey = '';
          this.creditNotes.set([]);
          this.reminders.set([]);
          this.detail.set(inv);
          this.issueForm.set({ ...EMPTY_ISSUE });
          this.voidForm.set({ ...EMPTY_SECURE });
          this.creditNoteForm.set({ ...EMPTY_CREDIT_NOTE });
          this.reminderForm.set({ ...EMPTY_SECURE });
          this.paymentForm.set({
            ...EMPTY_PAYMENT,
            amount: inv.balanceMinor > 0 ? (inv.balanceMinor / 100).toFixed(2) : '',
            receivedOn: todayIso(),
          });
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  issueInvoice(): void {
    const inv = this.detail();
    const f = this.issueForm();
    if (!inv || !this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.invoiceIssueKey) {
      this.invoiceIssueKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .issueBillingInvoice(
        inv.id,
        { dueDate: f.dueDate || null, cgvVersion: f.cgvVersion.trim() || null, reason: f.reason.trim() },
        f.stepUp.trim(),
        this.invoiceIssueKey,
      )
      .subscribe({
        next: (updated) => {
          this.busy.set(false);
          this.invoiceIssueKey = '';
          this.issueForm.set({ ...EMPTY_ISSUE });
          this.info.set(
            `Facture ${updated.number} émise (échéance ${fmtIsoDate(updated.dueDate)}, CGV ${updated.cgvVersion || '—'}).`,
          );
          this.detail.set(updated);
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  recordPayment(): void {
    const inv = this.detail();
    const f = this.paymentForm();
    const amountMinor = parseMajorToMinor(f.amount);
    if (!inv) {
      return;
    }
    if (amountMinor === null || amountMinor <= 0) {
      this.error.set('Montant encaissé invalide (unités avec 2 décimales maximum).');
      return;
    }
    if (!this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.paymentKey) {
      this.paymentKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .recordBillingPayment(
        inv.id,
        {
          amountMinor,
          method: f.method,
          reference: f.reference.trim() || null,
          receivedOn: f.receivedOn || null,
          note: f.note.trim() || null,
          currency: inv.currency,
          reason: f.reason.trim(),
        },
        f.stepUp.trim(),
        this.paymentKey,
      )
      .subscribe({
        next: (updated) => {
          this.busy.set(false);
          this.paymentKey = '';
          this.paymentForm.set({
            ...EMPTY_PAYMENT,
            amount: updated.balanceMinor > 0 ? (updated.balanceMinor / 100).toFixed(2) : '',
            receivedOn: todayIso(),
          });
          this.info.set(
            updated.status === 'PAID'
              ? `Facture ${updated.number} intégralement payée.`
              : `Paiement partiel enregistré sur ${updated.number} (solde restant).`,
          );
          this.detail.set(updated);
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  voidInvoice(): void {
    const inv = this.detail();
    const f = this.voidForm();
    if (!inv || !this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.invoiceVoidKey) {
      this.invoiceVoidKey = newIdempotencyKey();
    }
    this.start();
    this.api.voidBillingInvoice(inv.id, f.reason.trim(), f.stepUp.trim(), this.invoiceVoidKey).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.invoiceVoidKey = '';
        this.voidForm.set({ ...EMPTY_SECURE });
        this.info.set(`Facture ${updated.number} annulée.`);
        this.detail.set(updated);
        this.reloadAll();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  issueCreditNote(): void {
    const inv = this.detail();
    const f = this.creditNoteForm();
    const subtotalMinor = parseMajorToMinor(f.amount);
    if (!inv) {
      return;
    }
    if (subtotalMinor === null || subtotalMinor <= 0) {
      this.error.set('Montant HT de l’avoir invalide (unités avec 2 décimales maximum).');
      return;
    }
    if (!this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.creditNoteKey) {
      this.creditNoteKey = newIdempotencyKey();
    }
    this.start();
    this.api
      .issueBillingCreditNote(
        inv.id,
        { subtotalMinor, reason: f.reason.trim() },
        f.stepUp.trim(),
        this.creditNoteKey,
      )
      .subscribe({
        next: (cn) => {
          this.busy.set(false);
          this.creditNoteKey = '';
          this.creditNoteForm.set({ ...EMPTY_CREDIT_NOTE });
          this.info.set(
            `Avoir ${cn.number} émis (${fmtMoneyMinor(cn.totalMinor, cn.currency)} TTC sur ${inv.number}).`,
          );
          this.reloadAll();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  sendReminder(): void {
    const inv = this.detail();
    const f = this.reminderForm();
    if (!inv || !this.secureOk(f.reason, f.stepUp)) {
      return;
    }
    if (!this.reminderKey) {
      this.reminderKey = newIdempotencyKey();
    }
    this.start();
    this.api.sendBillingReminder(inv.id, f.reason.trim(), f.stepUp.trim(), this.reminderKey).subscribe({
      next: (reminder) => {
        this.busy.set(false);
        this.reminderKey = '';
        this.reminderForm.set({ ...EMPTY_SECURE });
        this.info.set(`Relance manuelle niveau ${reminder.level} envoyée pour ${reminder.invoiceNumber}.`);
        this.loadInvoiceExtras(inv.id);
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  exportAccounting(): void {
    const f = this.exportForm();
    if (!f.from || !f.to) {
      this.error.set('Renseignez la période d’export (du / au).');
      return;
    }
    if (f.to < f.from) {
      this.error.set('La fin de période doit être postérieure ou égale au début.');
      return;
    }
    const currency = f.currency.trim().toUpperCase() || null;
    if (currency && !/^[A-Z]{3}$/.test(currency)) {
      this.error.set('Devise invalide (code ISO à 3 lettres, ex. EUR).');
      return;
    }
    this.error.set('');
    this.info.set('');
    this.exporting.set(true);
    this.api.exportBillingAccounting(f.from, f.to, currency).subscribe({
      next: (csv) => {
        this.exporting.set(false);
        const lines = csv.split('\r\n').filter((l) => l.length > 0);
        const rowCount = Math.max(0, lines.length - 1);
        const filename = `billing-accounting-${f.from}-${f.to}.csv`;
        const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        a.click();
        URL.revokeObjectURL(url);
        this.info.set(
          `Export comptable ${f.from} → ${f.to}${currency ? ' (' + currency + ')' : ''} généré : ${rowCount} ligne(s), fichier ${filename} téléchargé.`,
        );
      },
      error: (err) => {
        this.exporting.set(false);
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
