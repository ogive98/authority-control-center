import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, catchError, map, of, tap } from 'rxjs';

export interface PortalProfile {
  accountId: string;
  customerId: string;
  email?: string;
  displayName?: string;
  companyName?: string;
  customerStatus?: string;
  mfaEnabled?: boolean;
  csrfToken: string;
  expiresAt: string;
}

export interface PortalLoginResult {
  mfaRequired: boolean;
  mfaToken?: string;
  expiresInSeconds?: number;
}

interface PortalLoginResponse {
  mfaRequired: boolean;
  mfaToken?: string;
  expiresInSeconds?: number;
  accountId?: string;
  customerId?: string;
  companyName?: string;
  displayName?: string;
  email?: string;
  csrfToken?: string;
  expiresAt?: string;
}

export interface PortalMfaSetup {
  secret: string;
  otpauthUri: string;
}

export interface PortalSession {
  id: string;
  current: boolean;
  createdAt: string;
  expiresAt: string;
  ipAddress?: string;
  userAgent?: string;
}

export interface PortalPlan {
  id: string;
  code: string;
  name: string;
  editionCode?: string;
  currency: string;
  interval: string;
  unitAmountMinor: number;
  taxRateBp?: number;
}

export interface PortalEdition {
  code: string;
  label: string;
  description?: string;
  sortOrder?: number;
}

export interface PortalCatalogItem {
  listingId: string;
  code?: string;
  name?: string;
  editionCode?: string;
  category?: string;
  summary?: string;
  publisherName?: string;
  publisherKind?: string;
  version?: { version?: string; releaseNotes?: string } | null;
}

export interface PortalCatalog {
  plans: PortalPlan[];
  editions: PortalEdition[];
  marketplace?: { items?: PortalCatalogItem[]; nextCursor?: string | null } | null;
}

export interface PortalCheckout {
  id: string;
  planId: string;
  planCode?: string;
  planName?: string;
  editionCode?: string;
  instanceName?: string;
  currency: string;
  interval?: string;
  unitAmountMinor: number;
  taxRateBp?: number;
  subtotalMinor?: number;
  taxMinor?: number;
  totalMinor: number;
  periodStart?: string;
  periodEnd?: string;
  status: string;
  provider?: string;
  paymentUrl?: string;
  paymentReference?: string;
  subscriptionId?: string;
  invoiceId?: string;
  instanceId?: string;
  licenseId?: string;
  createdAt: string;
  updatedAt?: string;
  completedAt?: string;
  cancelledAt?: string;
}

export interface PortalSubscription {
  id: string;
  customerId?: string;
  planId?: string;
  planCode?: string;
  planName?: string;
  editionCode?: string;
  quantity?: number;
  status: string;
  startsOn?: string;
  endsOn?: string;
  currency?: string;
  interval?: string;
  unitAmountMinor?: number;
  taxRateBp?: number;
  monthlyRecurringMinor?: number;
  createdAt?: string;
}

export interface PortalPayment {
  id: string;
  invoiceId?: string;
  amountMinor: number;
  currency?: string;
  method?: string;
  reference?: string;
  receivedOn?: string;
  note?: string;
  recordedAt?: string;
}

export interface PortalInvoice {
  id: string;
  number?: string;
  customerId?: string;
  subscriptionId?: string;
  editionCode?: string;
  planCode?: string;
  planName?: string;
  status: string;
  currency?: string;
  subtotalMinor?: number;
  taxMinor?: number;
  totalMinor: number;
  paidMinor?: number;
  balanceMinor?: number;
  dueDate?: string;
  issuedAt?: string;
  paidAt?: string;
  periodStart?: string;
  periodEnd?: string;
  payments?: PortalPayment[];
}

export interface PortalInstance {
  id: string;
  name: string;
  editionCode?: string;
  environment?: string;
  status: string;
  createdAt?: string;
  licenseState?: string;
}

export interface PortalIssuedToken {
  id: string;
  instanceId: string;
  status?: string;
  expiresAt?: string;
  token: string;
}

@Injectable({ providedIn: 'root' })
export class PortalService {
  private readonly http = inject(HttpClient);
  private readonly publicBase = '/control/v1/public';
  private readonly accountBase = '/control/v1/account';
  private csrf = '';

  readonly profile = signal<PortalProfile | null>(null);

  catalog(params: { edition?: string; category?: string; publisherId?: string; limit?: number } = {}): Observable<PortalCatalog> {
    let query = new HttpParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== '') {
        query = query.set(key, String(value));
      }
    }
    return this.http.get<PortalCatalog>(`${this.publicBase}/catalog`, { params: query });
  }

  register(payload: { companyName: string; displayName: string; email: string; password: string }): Observable<PortalProfile> {
    return this.http.post<PortalProfile>(`${this.publicBase}/auth/register`, payload).pipe(tap((profile) => this.applyProfile(profile)));
  }

  login(email: string, password: string): Observable<PortalLoginResult> {
    return this.http.post<PortalLoginResponse>(`${this.publicBase}/auth/login`, { email, password }).pipe(
      tap((response) => {
        if (!response.mfaRequired && response.csrfToken && response.accountId && response.customerId && response.expiresAt) {
          this.applyProfile({
            accountId: response.accountId,
            customerId: response.customerId,
            email: response.email,
            displayName: response.displayName,
            companyName: response.companyName,
            mfaEnabled: false,
            csrfToken: response.csrfToken,
            expiresAt: response.expiresAt,
          });
        }
      }),
      map((response) => ({
        mfaRequired: response.mfaRequired,
        mfaToken: response.mfaToken,
        expiresInSeconds: response.expiresInSeconds,
      })),
    );
  }

  verifyMfa(mfaToken: string, code: string): Observable<PortalProfile> {
    return this.http
      .post<PortalProfile>(`${this.publicBase}/auth/mfa/verify`, { mfaToken, code })
      .pipe(tap((profile) => this.applyProfile(profile)));
  }

  logout(): Observable<void> {
    const token = this.csrf;
    return this.http
      .post<void>(`${this.publicBase}/auth/logout`, {}, { headers: token ? { 'X-CSRF-Token': token } : {} })
      .pipe(
        catchError(() => of(undefined)),
        tap(() => this.clear()),
      );
  }

  restore(): Observable<boolean> {
    return this.http.get<PortalProfile>(`${this.accountBase}/me`).pipe(
      tap((profile) => this.applyProfile(profile)),
      map(() => true),
      catchError(() => {
        this.clear();
        return of(false);
      }),
    );
  }

  refreshSession(): Observable<PortalProfile> {
    return this.http.get<PortalProfile>(`${this.accountBase}/me`).pipe(tap((profile) => this.applyProfile(profile)));
  }

  checkouts(): Observable<PortalCheckout[]> {
    return this.http.get<PortalCheckout[]>(`${this.accountBase}/checkouts`, { params: { limit: '50' } });
  }

  checkout(id: string): Observable<PortalCheckout> {
    return this.http.get<PortalCheckout>(`${this.accountBase}/checkouts/${id}`);
  }

  createCheckout(payload: { planId: string; editionCode?: string; instanceName?: string }): Observable<PortalCheckout> {
    return this.http.post<PortalCheckout>(`${this.accountBase}/checkouts`, payload, { headers: this.csrfHeaders() });
  }

  cancelCheckout(id: string): Observable<PortalCheckout> {
    return this.http.post<PortalCheckout>(`${this.accountBase}/checkouts/${id}/cancel`, {}, { headers: this.csrfHeaders() });
  }

  subscriptions(): Observable<PortalSubscription[]> {
    return this.http.get<PortalSubscription[]>(`${this.accountBase}/subscriptions`, { params: { limit: '50' } });
  }

  invoices(): Observable<PortalInvoice[]> {
    return this.http.get<PortalInvoice[]>(`${this.accountBase}/invoices`, { params: { limit: '50' } });
  }

  invoice(id: string): Observable<PortalInvoice> {
    return this.http.get<PortalInvoice>(`${this.accountBase}/invoices/${id}`);
  }

  instances(): Observable<PortalInstance[]> {
    return this.http.get<PortalInstance[]>(`${this.accountBase}/instances`, { params: { limit: '50' } });
  }

  issueEnrollmentToken(instanceId: string, reason?: string): Observable<PortalIssuedToken> {
    const body = reason ? { reason } : {};
    return this.http.post<PortalIssuedToken>(`${this.accountBase}/instances/${instanceId}/enrollment-tokens`, body, {
      headers: this.csrfHeaders(),
    });
  }

  mfaSetup(): Observable<PortalMfaSetup> {
    return this.http.post<PortalMfaSetup>(`${this.accountBase}/mfa/setup`, {}, { headers: this.csrfHeaders() });
  }

  enableMfa(code: string): Observable<void> {
    return this.http.post<void>(`${this.accountBase}/mfa/enable`, { code }, { headers: this.csrfHeaders() });
  }

  disableMfa(password: string, code: string): Observable<void> {
    return this.http.post<void>(`${this.accountBase}/mfa/disable`, { password, code }, { headers: this.csrfHeaders() });
  }

  sessions(): Observable<PortalSession[]> {
    return this.http.get<PortalSession[]>(`${this.accountBase}/sessions`);
  }

  revokeSession(id: string): Observable<void> {
    return this.http.post<void>(`${this.accountBase}/sessions/${id}/revoke`, {}, { headers: this.csrfHeaders() });
  }

  revokeOtherSessions(): Observable<{ revoked: number }> {
    return this.http.post<{ revoked: number }>(`${this.accountBase}/sessions/revoke-others`, {}, { headers: this.csrfHeaders() });
  }

  clear(): void {
    this.csrf = '';
    this.profile.set(null);
  }

  private applyProfile(profile: PortalProfile): void {
    this.csrf = profile.csrfToken ?? '';
    this.profile.set(profile);
  }

  private csrfHeaders(): { [header: string]: string } {
    return this.csrf ? { 'X-CSRF-Token': this.csrf } : {};
  }
}

export function safePortalRedirect(raw: string | null | undefined, fallback = '/portail'): string {
  const candidate = raw?.trim();
  if (!candidate || candidate.startsWith('//') || candidate.startsWith('/\\') || /[\u0000-\u001f\u007f]/.test(candidate)) {
    return fallback;
  }
  if (candidate.startsWith('/')) {
    return candidate;
  }
  if (!/^https?:\/\//i.test(candidate)) {
    return fallback;
  }
  try {
    const url = new URL(candidate);
    if (url.origin === window.location.origin) {
      const normalized = `${url.pathname}${url.search}${url.hash}`;
      if (!normalized.startsWith('//') && !normalized.includes('\\')) {
        return normalized;
      }
    }
  } catch {
    return fallback;
  }
  return fallback;
}

export function portalErrorMessage(error: unknown, fallback = 'Une erreur est survenue.'): string {
  if (error instanceof HttpErrorResponse) {
    const problem = error.error as { code?: string; detail?: string; title?: string } | null;
    const code = problem?.code;
    const messages: Record<string, string> = {
      'CC.INVALID_CREDENTIALS': 'E-mail ou mot de passe incorrect.',
      'CC.MFA_CODE_INVALID': 'Code d’authentification à deux facteurs invalide.',
      'CC.MFA_CHALLENGE_INVALID': 'Vérification expirée. Reconnectez-vous.',
      'CC.MFA_DISABLE_REFUSED': 'Mot de passe ou code invalide : désactivation refusée.',
      'CC.ACCOUNT_DISABLED': 'Ce compte est désactivé. Contactez le support AUTHORITY.',
      'CC.CSRF_INVALID': 'Jeton de session invalide. Reconnectez-vous.',
      'CC.SESSION_REQUIRED': 'Session expirée. Reconnectez-vous.',
      'CC.PAYMENT_PROVIDER_DISABLED': 'Le paiement en ligne est indisponible. Choisissez le virement ou réessayez plus tard.',
      'CC.PAYMENT_PROVIDER_ERROR': 'Le prestataire de paiement est momentanément indisponible. Réessayez dans quelques instants.',
      'CC.SIGNATURE_INVALID': 'Signature de paiement invalide.',
      'CC.VALIDATION_FAILED': 'Certains champs sont invalides. Vérifiez votre saisie.',
      'CC.CONFLICT': 'Cette opération est déjà enregistrée ou en conflit avec l’état courant.',
      'CC.RATE_LIMITED': 'Trop de tentatives. Réessayez dans quelques minutes.',
    };
    if (code && messages[code]) {
      return messages[code];
    }
    if (error.status === 0) {
      return 'Service momentanément inaccessible. Réessayez.';
    }
    if (error.status === 401 || error.status === 403) {
      return 'Session expirée ou accès refusé. Reconnectez-vous.';
    }
    if (typeof problem?.detail === 'string' && problem.detail.trim()) {
      return problem.detail;
    }
    if (error.status === 400) {
      return 'Requête invalide. Vérifiez votre saisie.';
    }
  }
  return fallback;
}
