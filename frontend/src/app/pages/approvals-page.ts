import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ApprovalPending,
  ApprovalView,
  ControlApi,
  isApprovalPending,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { PendingAction, forgetPending, recallPending } from '../core/pending-approvals';
import { fmtDateTime, isUnauthorized, shortId } from '../core/ui';

type Decision = 'approve' | 'reject';

interface DecisionForm {
  reason: string;
  stepUp: string;
}

interface SecretsNotice {
  title: string;
  totpSecret?: string | null;
  totpUri?: string | null;
  recoveryCodes: string[];
}

@Component({
  selector: 'cc-approvals-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Approbations — double contrôle</h1>
        <p>
          Dès que deux administrateurs actifs existent, les actions sensibles attendent l’approbation
          d’un autre administrateur (ni le demandeur, ni la cible) avant tout effet. Une demande
          approuvée est exécutée une seule fois par son demandeur, avec la requête d’origine.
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
    @if (notice(); as n) {
      <section class="ops-notice" role="alert">
        <h2>{{ n.title }}</h2>
        <p>Secrets affichés une seule fois : transmettez-les par un canal sûr.</p>
        @if (n.totpSecret) {
          <p>Secret TOTP : <code class="mono">{{ n.totpSecret }}</code></p>
          <p class="small">URI d’enrôlement : <code class="mono">{{ n.totpUri }}</code></p>
        }
        @if (n.recoveryCodes.length > 0) {
          <p>Clés de secours :</p>
          <ul>
            @for (code of n.recoveryCodes; track code) {
              <li class="mono">{{ code }}</li>
            }
          </ul>
        }
        <button class="btn small" type="button" (click)="notice.set(null)">J’ai transmis les secrets</button>
      </section>
    }

    <section class="card">
      <div class="role-checks">
        <label class="check">
          <input
            type="radio"
            name="approvalState"
            [checked]="state() === 'PENDING_APPROVAL'"
            (change)="selectState('PENDING_APPROVAL')"
          />
          En attente ({{ items().length }})
        </label>
        <label class="check">
          <input
            type="radio"
            name="approvalState"
            [checked]="state() === 'APPROVED'"
            (change)="selectState('APPROVED')"
          />
          Approuvées à exécuter
        </label>
      </div>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr>
              <th>Opération</th>
              <th>Cible et motif</th>
              <th>Demandeur</th>
              <th>Risque</th>
              <th>État</th>
              <th>Expire le</th>
              <th>Actions</th>
            </tr>
          </thead>
          <tbody>
            @for (item of items(); track item.operationId) {
              <tr [class.selected]="decisionTarget()?.operationId === item.operationId">
                <td>
                  <strong>{{ item.operationType }}</strong>
                  <div class="small mono">{{ shortId(item.operationId) }}</div>
                  <div class="small">{{ fmtDateTime(item.requestedAt) }}</div>
                </td>
                <td>
                  <div class="small">{{ item.targetType }}{{ item.targetId ? ' · ' + shortId(item.targetId) : '' }}</div>
                  <div>{{ item.reason }}</div>
                </td>
                <td class="mono small">{{ shortId(item.requestedBy) }}</td>
                <td><span class="badge">{{ item.riskLevel }}</span></td>
                <td>
                  <span [class]="stateTone(item.approvalState)">{{ item.approvalState }}</span>
                  @if (item.decidedAt) {
                    <div class="small">{{ fmtDateTime(item.decidedAt) }} — {{ item.decisionReason || '—' }}</div>
                  }
                </td>
                <td class="small">{{ fmtDateTime(item.expiresAt) }}</td>
                <td class="actions">
                  @if (item.approvalState === 'PENDING_APPROVAL') {
                    @if (isSelf(item.requestedBy)) {
                      <button class="btn ghost small" type="button" (click)="cancel(item)" [disabled]="busy()">
                        Annuler ma demande
                      </button>
                    } @else if (isTarget(item)) {
                      <span class="small">Cible : approbation impossible</span>
                    } @else {
                      <button class="btn small" type="button" (click)="pick(item, 'approve')">Approuver</button>
                      <button class="btn danger small" type="button" (click)="pick(item, 'reject')">Rejeter</button>
                    }
                  } @else if (isSelf(item.requestedBy)) {
                    @if (trace(item.operationId); as action) {
                      <button class="btn small" type="button" (click)="prepareExecution(item)" [disabled]="busy()">
                        Exécuter ({{ action.kind }})
                      </button>
                    } @else {
                      <span class="small">Exécution depuis la requête d’origine</span>
                    }
                  }
                </td>
              </tr>
            } @empty {
              <tr>
                <td colspan="7" class="small">Aucune demande dans cet état.</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
      @if (nextCursor()) {
        <div class="form-actions">
          <button class="btn ghost" type="button" (click)="loadMore()" [disabled]="loading()">Charger la suite</button>
        </div>
      }
    </section>

    @if (decisionTarget(); as target) {
      <section class="card">
        <h2>{{ decisionKind() === 'approve' ? 'Approuver' : 'Rejeter' }} — {{ target.operationType }}</h2>
        <p class="hint">
          @if (decisionKind() === 'approve') {
            L’approbation ne réalise aucun effet : le demandeur exécutera l’action une seule fois
            avec sa requête d’origine avant l’expiration.
          } @else {
            Le rejet annule définitivement la demande ; le demandeur devra en créer une nouvelle.
          }
        </p>
        <form class="ops-form" (ngSubmit)="submitDecision()">
          <div class="field">
            <label for="apr-reason">Motif de décision * (8 caractères min.)</label>
            <input
              id="apr-reason"
              name="decisionReason"
              maxlength="500"
              required
              [ngModel]="form().reason"
              (ngModelChange)="patchForm('reason', $event)"
            />
          </div>
          <div class="field">
            <label for="apr-stepup">Code TOTP * (step-up)</label>
            <input
              id="apr-stepup"
              name="decisionStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="form().stepUp"
              (ngModelChange)="patchForm('stepUp', $event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="busy()">
              {{ decisionKind() === 'approve' ? 'Approuver' : 'Rejeter' }}
            </button>
            <button class="btn ghost" type="button" (click)="decisionTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }

    @if (execution(); as exec) {
      <section class="card">
        <h2>Exécuter la demande approuvée — {{ exec.kind }}</h2>
        <p class="hint">
          La requête d’origine est rejouée avec la même clé d’idempotence : l’effet est appliqué une
          seule fois. Un nouveau code TOTP est demandé.
        </p>
        <form class="ops-form" (ngSubmit)="execute()">
          @if (exec.kind === 'create') {
            <div class="field">
              <label for="exec-pwd">Mot de passe provisoire * (12 caractères min.)</label>
              <input
                id="exec-pwd"
                name="execPassword"
                type="password"
                autocomplete="new-password"
                maxlength="200"
                required
                [ngModel]="execPassword()"
                (ngModelChange)="execPassword.set($event)"
              />
            </div>
          }
          @if (exec.kind === 'reset-password') {
            <div class="field">
              <label for="exec-pwd">Nouveau mot de passe * (12 caractères min.)</label>
              <input
                id="exec-pwd"
                name="execPassword"
                type="password"
                autocomplete="new-password"
                maxlength="200"
                required
                [ngModel]="execPassword()"
                (ngModelChange)="execPassword.set($event)"
              />
            </div>
          }
          <div class="field">
            <label for="exec-stepup">Code TOTP * (step-up)</label>
            <input
              id="exec-stepup"
              name="execStepUp"
              inputmode="numeric"
              maxlength="6"
              autocomplete="one-time-code"
              required
              [ngModel]="execStepUp()"
              (ngModelChange)="execStepUp.set($event)"
            />
          </div>
          <div class="form-actions">
            <button class="btn" type="submit" [disabled]="busy()">Exécuter</button>
            <button class="btn ghost" type="button" (click)="execution.set(null)">Fermer</button>
          </div>
        </form>
      </section>
    }
  `,
  styles: `
    .role-checks { display: flex; gap: 1.2rem; flex-wrap: wrap; padding: 0.35rem 0 0.75rem; }
    .check { display: flex; align-items: center; gap: 0.35rem; font-weight: 500; color: inherit; }
  `,
})
export class ApprovalsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly fmtDateTime = fmtDateTime;
  readonly shortId = shortId;

  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly state = signal<'PENDING_APPROVAL' | 'APPROVED'>('PENDING_APPROVAL');
  readonly items = signal<ApprovalView[]>([]);
  readonly nextCursor = signal<string | null>(null);
  readonly decisionTarget = signal<ApprovalView | null>(null);
  readonly decisionKind = signal<Decision | null>(null);
  readonly form = signal<DecisionForm>({ reason: '', stepUp: '' });
  readonly execution = signal<PendingAction | null>(null);
  readonly execStepUp = signal('');
  readonly execPassword = signal('');
  readonly notice = signal<SecretsNotice | null>(null);

  constructor() {
    this.reload();
  }

  selectState(state: 'PENDING_APPROVAL' | 'APPROVED'): void {
    this.state.set(state);
    this.decisionTarget.set(null);
    this.execution.set(null);
    this.reload();
  }

  reload(): void {
    this.loading.set(true);
    this.error.set('');
    this.api.listApprovals(this.state(), null).subscribe({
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
    this.api.listApprovals(this.state(), cursor).subscribe({
      next: (page) => {
        this.items.update((list) => [...list, ...page.items]);
        this.nextCursor.set(page.nextCursor ?? null);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
  }

  isSelf(operatorId: string): boolean {
    return this.auth.operator()?.id === operatorId;
  }

  isTarget(item: ApprovalView): boolean {
    return item.targetType === 'OPERATOR' && item.targetId === this.auth.operator()?.id;
  }

  trace(operationId: string): PendingAction | null {
    return recallPending(operationId);
  }

  stateTone(state: string): string {
    switch (state) {
      case 'APPROVED':
        return 'badge ok';
      case 'PENDING_APPROVAL':
        return 'badge warn';
      case 'REJECTED':
      case 'CANCELLED':
      case 'EXPIRED':
        return 'badge danger';
      default:
        return 'badge';
    }
  }

  pick(item: ApprovalView, kind: Decision): void {
    this.decisionTarget.set(item);
    this.decisionKind.set(kind);
    this.form.set({ reason: '', stepUp: '' });
    this.execution.set(null);
    this.error.set('');
    this.info.set('');
  }

  patchForm(field: keyof DecisionForm, value: string): void {
    this.form.update((f) => ({ ...f, [field]: value }));
  }

  submitDecision(): void {
    const target = this.decisionTarget();
    const kind = this.decisionKind();
    const f = this.form();
    if (!target || !kind || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const key = newIdempotencyKey();
    const request =
      kind === 'approve'
        ? this.api.approveOperation(target.operationId, f.reason.trim(), f.stepUp.trim(), key)
        : this.api.rejectOperation(target.operationId, f.reason.trim(), f.stepUp.trim(), key);
    request.subscribe({
      next: (view) => {
        this.busy.set(false);
        this.decisionTarget.set(null);
        this.info.set(
          kind === 'approve'
            ? 'Demande approuvée (' + view.operationType + '). Le demandeur peut l’exécuter.'
            : 'Demande rejetée (' + view.operationType + ').',
        );
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  cancel(item: ApprovalView): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api.cancelApproval(item.operationId, newIdempotencyKey()).subscribe({
      next: (view) => {
        this.busy.set(false);
        forgetPending(view.operationId);
        this.info.set('Demande annulée (' + view.operationType + ').');
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  prepareExecution(item: ApprovalView): void {
    const action = recallPending(item.operationId);
    if (!action) {
      this.error.set(
        'Aucune trace locale de la requête d’origine. Renvoyez le formulaire d’origine avec la même clé d’idempotence.',
      );
      return;
    }
    this.execution.set(action);
    this.execStepUp.set('');
    this.execPassword.set('');
    this.decisionTarget.set(null);
  }

  execute(): void {
    const action = this.execution();
    if (!action || this.busy()) {
      return;
    }
    const stepUp = this.execStepUp().trim();
    if (!/^\d{6}$/.test(stepUp)) {
      this.error.set('Renseignez le code TOTP à 6 chiffres.');
      return;
    }
    const password = this.execPassword();
    if ((action.kind === 'create' || action.kind === 'reset-password') && password.length < 12) {
      this.error.set('Le mot de passe doit contenir au moins 12 caractères.');
      return;
    }
    const key = action.idempotencyKey;
    const done = (message: string) => {
      this.busy.set(false);
      forgetPending(action.operationId);
      this.execution.set(null);
      this.info.set(message);
      this.reload();
    };
    const failAction = (err: unknown) => {
      this.busy.set(false);
      this.fail(err);
    };
    const handle = (result: unknown, message: string, notice?: SecretsNotice) => {
      if (isApprovalPending(result as ApprovalPending)) {
        this.busy.set(false);
        this.error.set('La demande n’est pas encore approuvée.');
        return;
      }
      if (notice) {
        this.notice.set(notice);
      }
      done(message);
    };
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    switch (action.kind) {
      case 'create':
        this.api
          .createOperator(
            {
              email: action.email ?? '',
              displayName: action.displayName ?? '',
              roles: action.roles ?? [],
              temporaryPassword: password,
              reason: action.reason,
            },
            stepUp,
            key,
          )
          .subscribe({
            next: (res) => {
              if (!isApprovalPending(res)) {
                handle(res, 'Opérateur « ' + res.operator.email + ' » créé.', {
                  title: 'Secrets de l’opérateur créé',
                  totpSecret: res.totpSecret,
                  totpUri: res.totpUri,
                  recoveryCodes: res.recoveryCodes,
                });
              } else {
                handle(res, '');
              }
            },
            error: failAction,
          });
        return;
      case 'disable':
        this.api.disableOperator(action.operatorId ?? '', action.reason, stepUp, key).subscribe({
          next: (res) => handle(res, isApprovalPending(res) ? '' : 'Opérateur « ' + res.email + ' » désactivé, sessions révoquées.'),
          error: failAction,
        });
        return;
      case 'enable':
        this.api.enableOperator(action.operatorId ?? '', action.reason, stepUp, key).subscribe({
          next: (res) => handle(res, isApprovalPending(res) ? '' : 'Opérateur « ' + res.email + ' » réactivé.'),
          error: failAction,
        });
        return;
      case 'reset-password':
        this.api.resetOperatorPassword(action.operatorId ?? '', password, action.reason, stepUp, key).subscribe({
          next: (res) => handle(res, isApprovalPending(res) ? '' : 'Mot de passe de « ' + res.email + ' » réinitialisé, sessions révoquées.'),
          error: failAction,
        });
        return;
      case 'reset-totp':
        this.api.resetOperatorTotp(action.operatorId ?? '', action.reason, stepUp, key).subscribe({
          next: (res) => {
            if (!isApprovalPending(res)) {
              handle(res, 'TOTP et clés de secours de « ' + res.operator.email + ' » réinitialisés.', {
                title: 'Nouveaux secrets TOTP',
                totpSecret: res.totpSecret,
                totpUri: res.totpUri,
                recoveryCodes: res.recoveryCodes,
              });
            } else {
              handle(res, '');
            }
          },
          error: failAction,
        });
        return;
      case 'revoke-sessions':
        this.api.revokeOperatorSessions(action.operatorId ?? '', action.reason, stepUp, key).subscribe({
          next: (res) =>
            handle(
              res,
              isApprovalPending(res) ? '' : 'Sessions révoquées : ' + res.revokedSessions + '.',
            ),
          error: failAction,
        });
        return;
      case 'roles':
        this.api
          .changeOperatorRoles(action.operatorId ?? '', action.roles ?? [], action.reason, stepUp, key)
          .subscribe({
            next: (res) => handle(res, isApprovalPending(res) ? '' : 'Rôles de « ' + res.email + ' » modifiés.'),
            error: failAction,
          });
        return;
      case 'rotate-signing-key':
        this.api.rotateSigningKey(action.reason, stepUp, key).subscribe({
          next: (res) =>
            handle(
              res,
              isApprovalPending(res) ? '' : 'Nouvelle clé active : ' + res.newKeyId + '.',
            ),
          error: failAction,
        });
        return;
    }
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
