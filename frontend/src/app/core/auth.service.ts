import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, catchError, map, of, tap } from 'rxjs';

export interface OperatorView {
  id: string;
  email: string;
  displayName: string;
  roles: string[];
  mustChangePassword: boolean;
}

export interface SessionResponse {
  operator: OperatorView;
  permissions: string[];
  csrfToken: string;
  expiresAt: string;
}

export interface LoginResponse {
  mfaRequired: boolean;
  mfaToken: string;
  expiresInSeconds: number;
}

export interface RecoveryResponse extends SessionResponse {
  recoveryCodes: string[];
}

export interface Problem {
  title?: string;
  detail?: string;
  code?: string;
  status?: number;
}

const BASE = '/control/v1/operator';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);

  readonly operator = signal<OperatorView | null>(null);
  readonly permissions = signal<string[]>([]);
  readonly pendingEmail = signal('');
  readonly mfaToken = signal('');
  readonly freshRecoveryCodes = signal<string[]>([]);
  private csrfToken = '';

  login(email: string, password: string): Observable<LoginResponse> {
    return this.http
      .post<LoginResponse>(`${BASE}/auth/login`, { email, password })
      .pipe(tap(() => this.pendingEmail.set(email.trim().toLowerCase())));
  }

  verifyMfa(mfaToken: string, code: string): Observable<SessionResponse> {
    return this.http
      .post<SessionResponse>(`${BASE}/auth/mfa/verify`, { mfaToken, code })
      .pipe(tap((session) => this.applySession(session)));
  }

  recovery(email: string, recoveryCode: string): Observable<RecoveryResponse> {
    return this.http
      .post<RecoveryResponse>(`${BASE}/auth/recovery`, { email, recoveryCode })
      .pipe(
        tap((response) => {
          this.applySession(response);
          this.freshRecoveryCodes.set(response.recoveryCodes);
        }),
      );
  }

  restore(): Observable<boolean> {
    return this.http.get<{ operator: OperatorView; permissions: string[] }>(`${BASE}/me`).pipe(
      tap((me) => {
        this.operator.set(me.operator);
        this.permissions.set(me.permissions);
      }),
      map(() => true),
      catchError(() => {
        this.clear();
        return of(false);
      }),
    );
  }

  logout(): Observable<void> {
    return this.http
      .post<void>(`${BASE}/auth/logout`, null, { headers: { 'X-CSRF-Token': this.csrfToken } })
      .pipe(
        tap({
          next: () => this.clear(),
          error: () => this.clear(),
        }),
      );
  }

  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.http
      .post<void>(
        `${BASE}/auth/password`,
        { currentPassword, newPassword },
        { headers: { 'X-CSRF-Token': this.csrfToken } },
      )
      .pipe(tap(() => this.markPasswordChanged()));
  }

  markPasswordChanged(): void {
    this.operator.update((operator) => (operator ? { ...operator, mustChangePassword: false } : operator));
  }

  clear(): void {
    this.operator.set(null);
    this.permissions.set([]);
    this.csrfToken = '';
  }

  csrfTokenValue(): string {
    return this.csrfToken;
  }

  private applySession(session: SessionResponse): void {
    this.operator.set(session.operator);
    this.permissions.set(session.permissions);
    this.csrfToken = session.csrfToken;
    this.mfaToken.set('');
  }
}

export function problemMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const problem = error.error as Problem | null;
    if (problem?.code === 'CC.OPERATOR_DISABLED') {
      return 'Compte opérateur désactivé. Contactez un administrateur.';
    }
    if (problem?.code === 'CC.PASSWORD_CHANGE_REQUIRED') {
      return 'Vous devez changer votre mot de passe avant d’utiliser la console.';
    }
    if (problem?.code === 'CC.INVALID_CREDENTIALS') {
      return 'E-mail ou mot de passe incorrect.';
    }
    if (problem?.code === 'CC.MFA_CODE_INVALID') {
      return 'Code d’authentification invalide.';
    }
    if (problem?.code === 'CC.MFA_CHALLENGE_INVALID') {
      return 'Défi MFA expiré. Reconnectez-vous.';
    }
    if (problem?.code === 'CC.RECOVERY_CODE_INVALID') {
      return 'Clé de secours invalide ou déjà utilisée.';
    }
    if (problem?.code === 'CC.RATE_LIMITED') {
      return 'Trop de tentatives échouées. Réessayez dans quelques minutes.';
    }
    if (problem?.code === 'CC.STEP_UP_REQUIRED') {
      return 'Code de validation (TOTP) requis ou invalide.';
    }
    if (problem?.code === 'CC.CSRF_INVALID') {
      return 'Jeton de session invalide. Reconnectez-vous.';
    }
    if (problem?.code === 'CC.SESSION_REQUIRED') {
      return 'Session expirée. Reconnectez-vous.';
    }
    if (problem?.code === 'CC.ACCOUNT_DISABLED') {
      return 'Ce compte est désactivé. Contactez le support AUTHORITY.';
    }
    if (problem?.code === 'CC.PAYMENT_PROVIDER_DISABLED') {
      return 'Le paiement en ligne est indisponible. Choisissez le virement ou réessayez plus tard.';
    }
    if (problem?.code === 'CC.PAYMENT_PROVIDER_ERROR') {
      return 'Le prestataire de paiement est momentanément indisponible. Réessayez dans quelques instants.';
    }
    if (problem?.code === 'CC.SIGNATURE_INVALID') {
      return 'Signature de paiement invalide.';
    }
    if (problem?.code === 'CC.IDEMPOTENCY_REQUIRED') {
      return 'Clé d’idempotence manquante.';
    }
    if (problem?.code === 'CC.CONFLICT') {
      return problem.detail
        ? 'Conflit : ' + problem.detail + '.'
        : 'Conflit : l’élément a déjà été modifié.';
    }
    if (problem?.code === 'CC.NOT_FOUND') {
      return 'Élément introuvable.';
    }
    if (problem?.code === 'CC.VALIDATION_FAILED') {
      return problem.detail ? 'Données invalides : ' + problem.detail + '.' : 'Données invalides.';
    }
    if (problem?.code === 'CC.APPROVAL_UNAVAILABLE') {
      return 'Aucun administrateur éligible pour approuver cette action (double contrôle).';
    }
    if (problem?.code === 'CC.APPROVAL_EXPIRED') {
      return 'La demande d’approbation a expiré. Relancez l’action.';
    }
    if (problem?.code === 'CC.APPROVAL_REJECTED') {
      return 'La demande d’approbation a été rejetée.';
    }
    if (problem?.code === 'CC.APPROVAL_CANCELLED') {
      return 'La demande d’approbation a été annulée.';
    }
    if (problem?.code === 'CC.APPROVAL_PAYLOAD_MISMATCH') {
      return 'La charge de la requête diffère de la demande approuvée.';
    }
    if (problem?.code === 'CC.APPROVAL_FORBIDDEN') {
      return 'Action refusée : vous êtes le demandeur ou la cible de cette demande.';
    }
    if (problem?.detail) {
      return problem.detail;
    }
  }
  return 'Erreur inattendue. Réessayez.';
}
