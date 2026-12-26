import { Component, computed, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ApprovalPending,
  ControlApi,
  OperatorAdminView,
  OperatorSessionView,
  PublicKeyHistoryItem,
  SecretVaultStatus,
  SigningKeyRotationStatus,
  isApprovalPending,
  newIdempotencyKey,
} from '../core/api.service';
import { AuthService, problemMessage } from '../core/auth.service';
import { PendingAction, PendingKind, rememberPending } from '../core/pending-approvals';
import { fmtDateTime, isUnauthorized } from '../core/ui';

interface CreateOperatorForm {
  email: string;
  displayName: string;
  roles: string[];
  temporaryPassword: string;
  reason: string;
  stepUp: string;
}

interface SecureForm {
  reason: string;
  stepUp: string;
  newPassword: string;
  roles: string[];
}

interface SessionRevokeForm {
  reason: string;
  stepUp: string;
}

interface SecretsNotice {
  title: string;
  email: string;
  totpSecret?: string | null;
  totpUri?: string | null;
  recoveryCodes: string[];
}

type OperatorAction = 'disable' | 'enable' | 'reset-password' | 'reset-totp' | 'revoke-sessions' | 'roles';

const ROLES = ['OPERATOR', 'ADMIN', 'AUDITOR'];
const EMPTY_CREATE: CreateOperatorForm = {
  email: '',
  displayName: '',
  roles: ['OPERATOR'],
  temporaryPassword: '',
  reason: '',
  stepUp: '',
};
const EMPTY_SECURE: SecureForm = { reason: '', stepUp: '', newPassword: '', roles: [] };
const EMPTY_SESSION_FORM: SessionRevokeForm = { reason: '', stepUp: '' };

const ACTION_LABELS: Record<OperatorAction, string> = {
  disable: 'Désactiver l’opérateur',
  enable: 'Réactiver l’opérateur',
  'reset-password': 'Réinitialiser le mot de passe',
  'reset-totp': 'Réinitialiser le TOTP et les clés de secours',
  'revoke-sessions': 'Révoquer toutes les sessions',
  roles: 'Modifier les rôles',
};

@Component({
  selector: 'cc-operators-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Opérateurs &amp; clés de signature</h1>
        <p>
          Gestion réservée au rôle ADMIN : création, désactivation, réinitialisation du mot de passe
          ou du TOTP, révocation des sessions, changement de rôles et rotation de la paire Ed25519 de
          signature. Chaque action exige un motif, un code TOTP (step-up) et une clé d’idempotence.
          Dès deux administrateurs actifs, les actions sensibles passent en double contrôle (202 en
          attente d’approbation par un autre administrateur).
        </p>
      </div>
      <div class="ops-actions">
        @if (dualControl()) {
          <span class="badge warn">Double contrôle actif</span>
        } @else {
          <span class="badge">Administrateur unique</span>
        }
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
        <p>
          Secrets affichés une seule fois pour <strong>{{ n.email }}</strong> : transmettez-les par un
          canal sûr, ils ne seront plus jamais affichés.
        </p>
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
      <h2>Nouvel opérateur</h2>
      <p class="hint">
        L’opérateur créé a le statut ACTIVE et doit changer son mot de passe à la première connexion.
        Son secret TOTP et ses clés de secours sont générés et affichés une seule fois.
      </p>
      <form class="ops-form" (ngSubmit)="create()">
        <div class="field">
          <label for="op-email">Adresse e-mail *</label>
          <input
            id="op-email"
            name="email"
            type="email"
            maxlength="254"
            required
            [ngModel]="createForm().email"
            (ngModelChange)="patchCreate('email', $event)"
          />
        </div>
        <div class="field">
          <label for="op-name">Nom affiché *</label>
          <input
            id="op-name"
            name="displayName"
            maxlength="120"
            required
            [ngModel]="createForm().displayName"
            (ngModelChange)="patchCreate('displayName', $event)"
          />
        </div>
        <div class="field span2">
          <label>Rôles *</label>
          <div class="role-checks">
            @for (role of allRoles; track role) {
              <label class="check">
                <input
                  type="checkbox"
                  [checked]="createForm().roles.includes(role)"
                  (change)="toggleRole(role, $any($event.target).checked)"
                />
                {{ role }}
              </label>
            }
          </div>
        </div>
        <div class="field">
          <label for="op-pwd">Mot de passe provisoire * (12 caractères min.)</label>
          <input
            id="op-pwd"
            name="temporaryPassword"
            type="password"
            autocomplete="new-password"
            maxlength="200"
            required
            [ngModel]="createForm().temporaryPassword"
            (ngModelChange)="patchCreate('temporaryPassword', $event)"
          />
        </div>
        <div class="field">
          <label for="op-reason">Motif * (8 caractères min.)</label>
          <input
            id="op-reason"
            name="reason"
            maxlength="500"
            required
            [ngModel]="createForm().reason"
            (ngModelChange)="patchCreate('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="op-stepup">Code TOTP * (step-up)</label>
          <input
            id="op-stepup"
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
            {{ busy() ? 'Création…' : 'Créer l’opérateur' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Opérateurs ({{ operators().length }})</h2>
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr>
              <th>Opérateur</th>
              <th>Rôles</th>
              <th>Statut</th>
              <th>Sessions actives</th>
              <th>Mot de passe</th>
              <th>Créé le</th>
              <th>Actions</th>
            </tr>
          </thead>
          <tbody>
            @for (op of operators(); track op.id) {
              <tr [class.selected]="actionTarget()?.id === op.id">
                <td>
                  <strong>{{ op.displayName }}</strong>
                  <div class="small">{{ op.email }}</div>
                  @if (op.mustChangePassword) {
                    <span class="badge warn">changement de mot de passe requis</span>
                  }
                </td>
                <td>
                  @for (role of op.roles; track role) {
                    <span class="badge">{{ role }}</span>
                  }
                </td>
                <td>
                  <span [class]="op.status === 'ACTIVE' ? 'badge ok' : 'badge danger'">{{ op.status }}</span>
                  @if (op.disabledAt) {
                    <div class="small">
                      {{ fmtDateTime(op.disabledAt) }} — {{ op.disabledReason || '—' }}
                    </div>
                  }
                </td>
                <td>{{ op.activeSessions }}</td>
                <td class="small">{{ fmtDateTime(op.passwordChangedAt) }}</td>
                <td class="small">{{ fmtDateTime(op.createdAt) }}</td>
                <td class="actions">
                  @if (op.status === 'ACTIVE') {
                    <button class="btn danger small" type="button" (click)="pickAction(op, 'disable')">
                      Désactiver
                    </button>
                  } @else {
                    <button class="btn small" type="button" (click)="pickAction(op, 'enable')">Réactiver</button>
                  }
                  <button class="btn ghost small" type="button" (click)="pickAction(op, 'reset-password')">
                    Réinit. mot de passe
                  </button>
                  <button class="btn ghost small" type="button" (click)="pickAction(op, 'reset-totp')">
                    Réinit. TOTP
                  </button>
                  <button class="btn ghost small" type="button" (click)="pickAction(op, 'revoke-sessions')">
                    Révoquer sessions
                  </button>
                  <button class="btn ghost small" type="button" (click)="pickAction(op, 'roles')">
                    Rôles
                  </button>
                  <button class="btn ghost small" type="button" (click)="openSessions(op)">
                    Sessions ({{ op.activeSessions }})
                  </button>
                </td>
              </tr>
            } @empty {
              <tr>
                <td colspan="7" class="small">Aucun opérateur.</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    </section>

    @if (actionTarget(); as target) {
      <section class="card">
        <h2>{{ actionLabels[actionKind()!] }} — {{ target.displayName }}</h2>
        <p class="hint">
          @switch (actionKind()) {
            @case ('disable') {
              La désactivation révoque immédiatement toutes les sessions de l’opérateur. Refusée
              pour votre propre compte et pour le dernier administrateur actif.
            }
            @case ('enable') {
              L’opérateur retrouve l’accès avec ses facteurs actuels ; aucune session n’est rouverte.
            }
            @case ('reset-password') {
              Le mot de passe est remplacé, le changement obligatoire est réactivé et toutes les
              sessions sont révoquées.
            }
            @case ('reset-totp') {
              Nouveau secret TOTP affiché une seule fois, anciennes clés de secours invalidées,
              nouveau lot de 3 clés généré, toutes les sessions révoquées.
            }
            @case ('revoke-sessions') {
              Toutes les sessions actives de l’opérateur sont révoquées immédiatement.
            }
            @case ('roles') {
              Les rôles sont remplacés par la sélection. Refusé pour votre propre compte, si les rôles
              sont identiques ou si le dernier administrateur actif perd le rôle ADMIN. Toucher un
              administrateur déclenche le double contrôle.
            }
          }
        </p>
        <form class="ops-form" (ngSubmit)="submitAction()">
          @if (actionKind() === 'roles') {
            <div class="field span2">
              <label>Nouveaux rôles *</label>
              <div class="role-checks">
                @for (role of allRoles; track role) {
                  <label class="check">
                    <input
                      type="checkbox"
                      [checked]="actionForm().roles.includes(role)"
                      (change)="toggleActionRole(role, $any($event.target).checked)"
                    />
                    {{ role }}
                  </label>
                }
              </div>
            </div>
          }
          @if (actionKind() === 'reset-password') {
            <div class="field">
              <label for="act-pwd">Nouveau mot de passe * (12 caractères min.)</label>
              <input
                id="act-pwd"
                name="newPassword"
                type="password"
                autocomplete="new-password"
                maxlength="200"
                required
                [ngModel]="actionForm().newPassword"
                (ngModelChange)="patchAction('newPassword', $event)"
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
            <label for="act-stepup">Code TOTP * (step-up)</label>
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
            <button class="btn danger" type="submit" [disabled]="busy()">Confirmer</button>
            <button class="btn ghost" type="button" (click)="actionTarget.set(null)">Annuler</button>
          </div>
        </form>
      </section>
    }

    @if (sessionsTarget(); as target) {
      <section class="card">
        <h2>Sessions actives — {{ target.displayName }}</h2>
        <p class="hint">
          Plafond de 5 sessions actives par opérateur : au-delà, les plus anciennes sont évincées à
          la connexion. La révocation ciblée est immédiate (contrôle simple, motif et code TOTP requis).
        </p>
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Session</th>
                <th>Créée le</th>
                <th>Expire le</th>
                <th>Adresse IP</th>
                <th>Agent</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              @for (session of sessions(); track session.sessionId) {
                <tr [class.selected]="sessionRevoke()?.sessionId === session.sessionId">
                  <td class="mono small">
                    {{ session.sessionId }}
                    @if (session.current) {
                      <span class="badge ok">session courante</span>
                    }
                  </td>
                  <td class="small">{{ fmtDateTime(session.createdAt) }}</td>
                  <td class="small">{{ fmtDateTime(session.expiresAt) }}</td>
                  <td class="small">{{ session.ipAddress || '—' }}</td>
                  <td class="small">{{ session.userAgent || '—' }}</td>
                  <td class="actions">
                    <button class="btn danger small" type="button" (click)="pickSessionRevoke(session)">
                      Révoquer
                    </button>
                  </td>
                </tr>
              } @empty {
                <tr>
                  <td colspan="6" class="small">Aucune session active.</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        @if (sessionRevoke(); as session) {
          <form class="ops-form" (ngSubmit)="submitSessionRevoke()">
            <div class="field">
              <label for="ses-reason">Motif de révocation * (8 caractères min.)</label>
              <input
                id="ses-reason"
                name="sessionReason"
                maxlength="500"
                required
                [ngModel]="sessionForm().reason"
                (ngModelChange)="patchSessionForm('reason', $event)"
              />
            </div>
            <div class="field">
              <label for="ses-stepup">Code TOTP * (step-up)</label>
              <input
                id="ses-stepup"
                name="sessionStepUp"
                inputmode="numeric"
                maxlength="6"
                autocomplete="one-time-code"
                required
                [ngModel]="sessionForm().stepUp"
                (ngModelChange)="patchSessionForm('stepUp', $event)"
              />
            </div>
            <div class="form-actions">
              <button class="btn danger" type="submit" [disabled]="busy()">
                Révoquer la session {{ session.sessionId.slice(0, 8) }}
              </button>
              <button class="btn ghost" type="button" (click)="sessionRevoke.set(null)">Annuler</button>
            </div>
          </form>
        }
        <div class="form-actions">
          <button class="btn ghost small" type="button" (click)="sessionsTarget.set(null)">Fermer</button>
        </div>
      </section>
    }

    <section class="card">
      <h2>Clés de signature Ed25519 ({{ keys().length }})</h2>
      <p class="hint">
        La clé ACTIVE signe licences, entitlements et manifestes de release. Une rotation retire la
        clé active et en génère une nouvelle ; les clés retirées restent publiées dans
        <code>/control/v1/keys/history</code> pour vérifier les documents déjà signés, avec une
        fenêtre de chevauchement explicite après rotation.
      </p>
      @if (rotationStatus(); as rs) {
        <div class="rotation-status">
          <div>
            <span class="hint">Clé active</span>
            <span class="mono">{{ rs.activeKey.keyId }}</span>
            <span [class]="expiryBadge(rs.activeKey.state)">{{ rs.activeKey.state }}</span>
          </div>
          <div class="small">
            Âge : {{ fmtDuration(rs.activeKey.ageSeconds) }} / {{ fmtDuration(rs.maxAgeSeconds) }} —
            expiration le {{ fmtDateTime(rs.activeKey.expiresAt) }}
            ({{ rs.activeKey.expiresInSeconds >= 0 ? 'dans ' + fmtDuration(rs.activeKey.expiresInSeconds) : 'dépassée de ' + fmtDuration(-rs.activeKey.expiresInSeconds) }}).
          </div>
          @if (rs.overlap) {
            <div class="small">
              Chevauchement de la clé retirée <span class="mono">{{ rs.overlap.previousKeyId }}</span> :
              jusqu’au {{ fmtDateTime(rs.overlap.overlapUntil) }}
              <span [class]="rs.overlap.active ? 'badge ok' : 'badge'">{{ rs.overlap.active ? 'ACTIF' : 'TERMINÉ' }}</span>
            </div>
          }
        </div>
      }
      <div class="table-wrap">
        <table class="ops-table">
          <thead>
            <tr>
              <th>Identifiant</th>
              <th>Algorithme</th>
              <th>Statut</th>
              <th>Clé publique (SPKI base64)</th>
              <th>Créée le</th>
              <th>Retirée le</th>
              <th>Chevauchement jusqu’au</th>
            </tr>
          </thead>
          <tbody>
            @for (key of keys(); track key.keyId) {
              <tr>
                <td class="mono">{{ key.keyId }}</td>
                <td>{{ key.algorithm }}</td>
                <td>
                  <span [class]="key.status === 'ACTIVE' ? 'badge ok' : 'badge danger'">{{ key.status }}</span>
                </td>
                <td class="mono small key-pub">{{ key.publicKey }}</td>
                <td class="small">{{ fmtDateTime(key.createdAt) }}</td>
                <td class="small">{{ fmtDateTime(key.retiredAt) }}</td>
                <td class="small">{{ fmtDateTime(key.overlapUntil) }}</td>
              </tr>
            } @empty {
              <tr>
                <td colspan="7" class="small">Aucune clé enregistrée pour l’instant.</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
      <h3>Rotation de la paire de signature</h3>
      <p class="hint">
        Les documents déjà émis gardent leur <code>keyId</code> d’origine ; les nouveaux documents
        utilisent la nouvelle clé dès la rotation. Opération L3 : motif et code TOTP requis.
      </p>
      <form class="ops-form" (ngSubmit)="rotateKeys()">
        <div class="field">
          <label for="key-reason">Motif * (8 caractères min.)</label>
          <input
            id="key-reason"
            name="keyReason"
            maxlength="500"
            required
            [ngModel]="rotateForm().reason"
            (ngModelChange)="patchRotate('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="key-stepup">Code TOTP * (step-up)</label>
          <input
            id="key-stepup"
            name="keyStepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="rotateForm().stepUp"
            (ngModelChange)="patchRotate('stepUp', $event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn danger" type="submit" [disabled]="busy()">
            {{ busy() ? 'Rotation…' : 'Retirer la clé active et générer une nouvelle paire' }}
          </button>
        </div>
      </form>
    </section>

    <section class="card">
      <h2>Coffre de secrets et rotation</h2>
      <p class="hint">
        Les secrets de chiffrement MFA, de défi MFA et la clé maître de signature acceptent des
        références opaques <code>file:&lt;chemin&gt;</code> ou <code>env:&lt;VARIABLE&gt;</code>
        (les valeurs littérales restent réservées au développement). Seul un secret adossé à un
        fichier peut être tourné ici : le fichier est réécrit atomiquement, les données stockées
        sont rechiffrées et seules les empreintes SHA-256 tronquées sont auditées.
      </p>
      @if (vaultStatus(); as vs) {
        <p class="small">
          Politique de production :
          <span [class]="vs.requireOpaque ? 'badge ok' : 'badge warn'">
            {{ vs.requireOpaque ? 'références opaques exigées' : 'références littérales tolérées' }}
          </span>
        </p>
        <div class="table-wrap">
          <table class="ops-table">
            <thead>
              <tr>
                <th>Secret</th>
                <th>Provider</th>
                <th>Opaque</th>
                <th>Présent</th>
                <th>Rotation fichier</th>
                <th>Empreinte SHA-256 (16)</th>
                <th>Clé précédente</th>
              </tr>
            </thead>
            <tbody>
              @for (secret of vs.secrets; track secret.name) {
                <tr>
                  <td class="mono">{{ secret.name }}</td>
                  <td>
                    <span [class]="secret.provider === 'LITERAL' ? 'badge warn' : 'badge ok'">{{ secret.provider }}</span>
                  </td>
                  <td>
                    <span [class]="secret.opaque ? 'badge ok' : 'badge danger'">{{ secret.opaque ? 'oui' : 'non' }}</span>
                  </td>
                  <td>
                    <span [class]="secret.present ? 'badge ok' : 'badge danger'">{{ secret.present ? 'oui' : 'non' }}</span>
                  </td>
                  <td>
                    <span [class]="secret.writable ? 'badge ok' : 'badge'">{{ secret.writable ? 'oui' : 'lecture seule' }}</span>
                  </td>
                  <td class="mono small">{{ secret.fingerprint || '—' }}</td>
                  <td class="small">{{ secret.previousConfigured ? 'configurée' : '—' }}</td>
                </tr>
              } @empty {
                <tr>
                  <td colspan="7" class="small">Aucun secret exposé par le coffre.</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
      <h3>Rotation d’un secret de fichier</h3>
      <p class="hint">
        Rotation réservée au rôle ADMIN (motif ≥ 8 caractères, code TOTP step-up, idempotence).
        La clé MFA rechiffre les secrets TOTP des opérateurs ; la clé de défi MFA invalide les
        défis en cours ; la clé maître rechiffre les clés privées de signature sans changer la
        clé publique active.
      </p>
      <form class="ops-form" (ngSubmit)="rotateVaultSecret()">
        <div class="field">
          <label for="vault-secret">Secret à tourner *</label>
          <select
            id="vault-secret"
            name="vaultSecret"
            [ngModel]="vaultSecret()"
            (ngModelChange)="vaultSecret.set($event)"
          >
            @for (secret of writableVaultSecrets(); track secret.name) {
              <option [value]="secret.name">{{ secret.name }}</option>
            }
          </select>
        </div>
        <div class="field">
          <label for="vault-reason">Motif * (8 caractères min.)</label>
          <input
            id="vault-reason"
            name="vaultReason"
            maxlength="500"
            required
            [ngModel]="vaultForm().reason"
            (ngModelChange)="patchVault('reason', $event)"
          />
        </div>
        <div class="field">
          <label for="vault-stepup">Code TOTP * (step-up)</label>
          <input
            id="vault-stepup"
            name="vaultStepUp"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            required
            [ngModel]="vaultForm().stepUp"
            (ngModelChange)="patchVault('stepUp', $event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn danger" type="submit" [disabled]="busy() || writableVaultSecrets().length === 0">
            {{ busy() ? 'Rotation…' : 'Tourner le secret sélectionné' }}
          </button>
        </div>
      </form>
    </section>
  `,
  styles: `
    .role-checks { display: flex; gap: 1rem; flex-wrap: wrap; padding: 0.35rem 0; }
    .check { display: flex; align-items: center; gap: 0.35rem; font-weight: 500; color: inherit; }
    .key-pub { max-width: 22rem; overflow-wrap: anywhere; }
    .rotation-status { display: flex; flex-direction: column; gap: 0.4rem; padding: 0.6rem 0.8rem; margin: 0.5rem 0 0.8rem; border: 1px solid var(--cc-border); border-radius: var(--cc-radius); }
    .rotation-status > div { display: flex; align-items: center; gap: 0.5rem; flex-wrap: wrap; }
    h3 { margin: 1.4rem 0 0.3rem; font-size: 1.05rem; }
  `,
})
export class OperatorsPage {
  private readonly api = inject(ControlApi);
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly allRoles = ROLES;
  readonly actionLabels = ACTION_LABELS;
  readonly fmtDateTime = fmtDateTime;

  expiryBadge(state: string): string {
    return state === 'EXPIRED' ? 'badge danger' : state === 'EXPIRING' ? 'badge warn' : 'badge ok';
  }

  fmtDuration(seconds: number): string {
    const d = Math.floor(seconds / 86400);
    const h = Math.floor((seconds % 86400) / 3600);
    const m = Math.floor((seconds % 3600) / 60);
    if (d > 0) {
      return `${d} j ${h} h`;
    }
    if (h > 0) {
      return `${h} h ${m} min`;
    }
    if (m > 0) {
      return `${m} min`;
    }
    return `${Math.max(0, Math.floor(seconds))} s`;
  }

  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly info = signal('');
  readonly operators = signal<OperatorAdminView[]>([]);
  readonly keys = signal<PublicKeyHistoryItem[]>([]);
  readonly rotationStatus = signal<SigningKeyRotationStatus | null>(null);
  readonly vaultStatus = signal<SecretVaultStatus | null>(null);
  readonly vaultSecret = signal('mfa-encryption-key');
  readonly vaultForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly writableVaultSecrets = computed(() => this.vaultStatus()?.secrets.filter((s) => s.writable) ?? []);
  readonly notice = signal<SecretsNotice | null>(null);
  readonly createForm = signal<CreateOperatorForm>({ ...EMPTY_CREATE, roles: ['OPERATOR'] });
  readonly actionTarget = signal<OperatorAdminView | null>(null);
  readonly actionKind = signal<OperatorAction | null>(null);
  readonly actionForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly rotateForm = signal<SecureForm>({ ...EMPTY_SECURE });
  readonly sessionsTarget = signal<OperatorAdminView | null>(null);
  readonly sessions = signal<OperatorSessionView[]>([]);
  readonly sessionRevoke = signal<OperatorSessionView | null>(null);
  readonly sessionForm = signal<SessionRevokeForm>({ ...EMPTY_SESSION_FORM });
  readonly dualControl = computed(
    () => this.operators().filter((op) => op.status === 'ACTIVE' && op.roles.includes('ADMIN')).length >= 2,
  );

  constructor() {
    this.reload();
  }

  reload(): void {
    this.loading.set(true);
    this.api.listOperators().subscribe({
      next: (operators) => {
        this.operators.set(operators);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.fail(err);
      },
    });
    this.api.listSigningKeys().subscribe({
      next: (keys) => this.keys.set(keys),
      error: (err) => this.fail(err),
    });
    this.api.signingKeyRotationStatus().subscribe({
      next: (status) => this.rotationStatus.set(status),
      error: (err) => this.fail(err),
    });
    this.api.secretVaultStatus().subscribe({
      next: (status) => {
        this.vaultStatus.set(status);
        const writable = status.secrets.filter((s) => s.writable);
        if (writable.length > 0 && !writable.some((s) => s.name === this.vaultSecret())) {
          this.vaultSecret.set(writable[0].name);
        }
      },
      error: (err) => this.fail(err),
    });
  }

  patchCreate(field: keyof CreateOperatorForm, value: string): void {
    this.createForm.update((f) => ({ ...f, [field]: value }));
  }

  patchAction(field: keyof SecureForm, value: string): void {
    this.actionForm.update((f) => ({ ...f, [field]: value }));
  }

  patchRotate(field: keyof SecureForm, value: string): void {
    this.rotateForm.update((f) => ({ ...f, [field]: value }));
  }

  patchVault(field: keyof SecureForm, value: string): void {
    this.vaultForm.update((f) => ({ ...f, [field]: value }));
  }

  toggleRole(role: string, checked: boolean): void {
    this.createForm.update((f) => ({
      ...f,
      roles: checked ? [...new Set([...f.roles, role])] : f.roles.filter((r) => r !== role),
    }));
  }

  toggleActionRole(role: string, checked: boolean): void {
    this.actionForm.update((f) => ({
      ...f,
      roles: checked ? [...new Set([...f.roles, role])] : f.roles.filter((r) => r !== role),
    }));
  }

  openSessions(operator: OperatorAdminView): void {
    this.sessionsTarget.set(operator);
    this.sessionRevoke.set(null);
    this.sessionForm.set({ ...EMPTY_SESSION_FORM });
    this.api.listOperatorSessions(operator.id).subscribe({
      next: (sessions) => this.sessions.set(sessions),
      error: (err) => this.fail(err),
    });
  }

  pickSessionRevoke(session: OperatorSessionView): void {
    this.sessionRevoke.set(session);
    this.sessionForm.set({ ...EMPTY_SESSION_FORM });
    this.error.set('');
  }

  patchSessionForm(field: keyof SessionRevokeForm, value: string): void {
    this.sessionForm.update((f) => ({ ...f, [field]: value }));
  }

  submitSessionRevoke(): void {
    const target = this.sessionsTarget();
    const session = this.sessionRevoke();
    const f = this.sessionForm();
    if (!target || !session || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .revokeOperatorSession(target.id, session.sessionId, f.reason.trim(), f.stepUp.trim(), newIdempotencyKey())
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.sessionRevoke.set(null);
          this.sessionForm.set({ ...EMPTY_SESSION_FORM });
          this.info.set('Session révoquée pour « ' + target.email + ' ».');
          this.openSessions(target);
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  private pendingMessage(pending: ApprovalPending): string {
    return (
      'Action enregistrée en double contrôle (opération ' +
      pending.operationId.slice(0, 8) +
      ') : un autre administrateur doit l’approuver avant le ' +
      fmtDateTime(pending.expiresAt) +
      '. Aucun effet n’a été appliqué.'
    );
  }

  create(): void {
    if (this.busy()) {
      return;
    }
    const f = this.createForm();
    if (
      !f.email.trim() ||
      !f.displayName.trim() ||
      f.roles.length === 0 ||
      f.temporaryPassword.length < 12 ||
      f.reason.trim().length < 8 ||
      !/^\d{6}$/.test(f.stepUp.trim())
    ) {
      this.error.set(
        'Renseignez l’e-mail, le nom, au moins un rôle, un mot de passe (12 caractères min.), un motif (8 caractères min.) et le code TOTP.',
      );
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.notice.set(null);
    const key = newIdempotencyKey();
    const reason = f.reason.trim();
    this.api
      .createOperator(
        {
          email: f.email.trim().toLowerCase(),
          displayName: f.displayName.trim(),
          roles: f.roles,
          temporaryPassword: f.temporaryPassword,
          reason,
        },
        f.stepUp.trim(),
        key,
      )
      .subscribe({
        next: (created) => {
          this.busy.set(false);
          if (isApprovalPending(created)) {
            rememberPending({
              operationId: created.operationId,
              idempotencyKey: key,
              kind: 'create',
              email: f.email.trim().toLowerCase(),
              displayName: f.displayName.trim(),
              roles: f.roles,
              reason,
            });
            this.info.set(this.pendingMessage(created));
            this.reload();
            return;
          }
          this.createForm.set({ ...EMPTY_CREATE, roles: ['OPERATOR'] });
          this.info.set('Opérateur « ' + created.operator.email + ' » créé.');
          this.notice.set({
            title: 'Secrets de l’opérateur créé',
            email: created.operator.email,
            totpSecret: created.totpSecret,
            totpUri: created.totpUri,
            recoveryCodes: created.recoveryCodes,
          });
          this.reload();
        },
        error: (err) => {
          this.busy.set(false);
          this.fail(err);
        },
      });
  }

  pickAction(operator: OperatorAdminView, action: OperatorAction): void {
    this.actionTarget.set(operator);
    this.actionKind.set(action);
    this.actionForm.set({ ...EMPTY_SECURE });
    this.error.set('');
  }

  submitAction(): void {
    const target = this.actionTarget();
    const kind = this.actionKind();
    const f = this.actionForm();
    if (!target || !kind || this.busy()) {
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    if (kind === 'reset-password' && (f.newPassword.length < 12 || f.newPassword.length > 200)) {
      this.error.set('Le nouveau mot de passe doit contenir 12 à 200 caractères.');
      return;
    }
    if (kind === 'roles' && f.roles.length === 0) {
      this.error.set('Sélectionnez au moins un rôle.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const reason = f.reason.trim();
    const stepUp = f.stepUp.trim();
    const key = newIdempotencyKey();
    const done = (message: string) => {
      this.busy.set(false);
      this.actionTarget.set(null);
      this.actionForm.set({ ...EMPTY_SECURE });
      this.info.set(message);
      this.reload();
    };
    const pending = (res: ApprovalPending, kind: PendingKind, extra: Partial<PendingAction> = {}) => {
      rememberPending({
        operationId: res.operationId,
        idempotencyKey: key,
        kind,
        reason,
        ...extra,
      });
      this.busy.set(false);
      this.actionTarget.set(null);
      this.actionForm.set({ ...EMPTY_SECURE });
      this.info.set(this.pendingMessage(res));
      this.reload();
    };
    const failAction = (err: unknown) => {
      this.busy.set(false);
      this.fail(err);
    };
    switch (kind) {
      case 'disable':
        this.api.disableOperator(target.id, reason, stepUp, key).subscribe({
          next: (res) => {
            if (isApprovalPending(res)) {
              pending(res, 'disable', { operatorId: target.id });
              return;
            }
            done('Opérateur « ' + res.email + ' » désactivé, sessions révoquées.');
          },
          error: failAction,
        });
        return;
      case 'enable':
        this.api.enableOperator(target.id, reason, stepUp, key).subscribe({
          next: (res) => {
            if (isApprovalPending(res)) {
              pending(res, 'enable', { operatorId: target.id });
              return;
            }
            done('Opérateur « ' + res.email + ' » réactivé.');
          },
          error: failAction,
        });
        return;
      case 'reset-password':
        this.api.resetOperatorPassword(target.id, f.newPassword, reason, stepUp, key).subscribe({
          next: (res) => {
            if (isApprovalPending(res)) {
              pending(res, 'reset-password', { operatorId: target.id });
              return;
            }
            done('Mot de passe de « ' + res.email + ' » réinitialisé, sessions révoquées.');
          },
          error: failAction,
        });
        return;
      case 'reset-totp':
        this.api.resetOperatorTotp(target.id, reason, stepUp, key).subscribe({
          next: (reset) => {
            if (isApprovalPending(reset)) {
              pending(reset, 'reset-totp', { operatorId: target.id });
              return;
            }
            this.notice.set({
              title: 'Nouveaux secrets TOTP',
              email: reset.operator.email,
              totpSecret: reset.totpSecret,
              totpUri: reset.totpUri,
              recoveryCodes: reset.recoveryCodes,
            });
            done('TOTP et clés de secours de « ' + reset.operator.email + ' » réinitialisés, sessions révoquées.');
          },
          error: failAction,
        });
        return;
      case 'revoke-sessions':
        this.api.revokeOperatorSessions(target.id, reason, stepUp, key).subscribe({
          next: (result) => {
            if (isApprovalPending(result)) {
              pending(result, 'revoke-sessions', { operatorId: target.id });
              return;
            }
            done('Sessions révoquées pour « ' + target.email + ' » : ' + result.revokedSessions + '.');
          },
          error: failAction,
        });
        return;
      case 'roles':
        this.api.changeOperatorRoles(target.id, f.roles, reason, stepUp, key).subscribe({
          next: (res) => {
            if (isApprovalPending(res)) {
              pending(res, 'roles', { operatorId: target.id, roles: f.roles });
              return;
            }
            done('Rôles de « ' + res.email + ' » modifiés.');
          },
          error: failAction,
        });
        return;
    }
  }

  rotateKeys(): void {
    if (this.busy()) {
      return;
    }
    const f = this.rotateForm();
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    const key = newIdempotencyKey();
    const reason = f.reason.trim();
    this.api.rotateSigningKey(reason, f.stepUp.trim(), key).subscribe({
      next: (rotation) => {
        this.busy.set(false);
        if (isApprovalPending(rotation)) {
          rememberPending({
            operationId: rotation.operationId,
            idempotencyKey: key,
            kind: 'rotate-signing-key',
            reason,
          });
          this.info.set(this.pendingMessage(rotation));
          this.reload();
          return;
        }
        this.rotateForm.set({ ...EMPTY_SECURE });
        this.info.set(
          'Nouvelle clé active : ' + rotation.newKeyId +
            (rotation.previousKeyId ? ' (clé retirée : ' + rotation.previousKeyId + ')' : '') + '.',
        );
        this.reload();
      },
      error: (err) => {
        this.busy.set(false);
        this.fail(err);
      },
    });
  }

  rotateVaultSecret(): void {
    if (this.busy()) {
      return;
    }
    const name = this.vaultSecret();
    const f = this.vaultForm();
    if (!name || !this.writableVaultSecrets().some((s) => s.name === name)) {
      this.error.set('Aucun secret de fichier inscriptible n’est configuré.');
      return;
    }
    if (f.reason.trim().length < 8 || !/^\d{6}$/.test(f.stepUp.trim())) {
      this.error.set('Renseignez un motif (8 caractères min.) et le code TOTP à 6 chiffres.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.info.set('');
    this.api
      .rotateSecretVaultSecret(name, f.reason.trim(), f.stepUp.trim(), newIdempotencyKey())
      .subscribe({
        next: (rotation) => {
          this.busy.set(false);
          this.vaultForm.set({ ...EMPTY_SECURE });
          this.info.set(
            'Secret « ' + rotation.name + ' » tourné (empreinte ' +
              rotation.previousFingerprint + ' → ' + rotation.newFingerprint + ').',
          );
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
