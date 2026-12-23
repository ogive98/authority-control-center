import { Component, computed, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService, problemMessage } from '../core/auth.service';

@Component({
  selector: 'cc-mfa-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <main class="auth">
      <section class="brand">
        <div class="brand-inner">
          <span class="mark">AUTHORITY</span>
          <h1>Control Center</h1>
          <p>Vérification en deux étapes : code à usage unique ou clé de secours.</p>
          <div class="dots" aria-hidden="true"><span></span><span></span><span></span></div>
        </div>
      </section>
      <section class="panel">
        <div class="card">
          @if (mode() === 'totp') {
            <h2>Code d’authentification</h2>
            <p class="hint">Étape 2 sur 2 — saisissez le code à 6 chiffres de votre application.</p>
            <form (ngSubmit)="submitTotp()" class="form">
              <label for="code">Code TOTP</label>
              <input
                id="code"
                name="code"
                inputmode="numeric"
                autocomplete="one-time-code"
                maxlength="6"
                required
                [ngModel]="code()"
                (ngModelChange)="code.set($event)"
              />
              @if (error()) {
                <p class="cc-error" role="alert">{{ error() }}</p>
              }
              <button type="submit" [disabled]="loading()">
                {{ loading() ? 'Vérification…' : 'Se connecter' }}
              </button>
            </form>
            <button class="link" type="button" (click)="switchToRecovery()">
              Utiliser une clé de secours
            </button>
          } @else {
            <h2>Clé de secours</h2>
            <p class="hint">Une clé ne peut servir qu’une fois ; un nouveau lot de 3 clés sera généré.</p>
            <form (ngSubmit)="submitRecovery()" class="form">
              <label for="rec-email">Adresse e-mail</label>
              <input
                id="rec-email"
                name="rec-email"
                type="email"
                autocomplete="username"
                required
                [ngModel]="recoveryEmail()"
                (ngModelChange)="recoveryEmail.set($event)"
              />
              <label for="rec-code">Clé de secours (XXXXX-XXXXX)</label>
              <input
                id="rec-code"
                name="rec-code"
                autocomplete="off"
                maxlength="40"
                required
                [ngModel]="recoveryCode()"
                (ngModelChange)="recoveryCode.set($event)"
              />
              @if (error()) {
                <p class="cc-error" role="alert">{{ error() }}</p>
              }
              <button type="submit" [disabled]="loading()">
                {{ loading() ? 'Vérification…' : 'Se connecter' }}
              </button>
            </form>
            <button class="link" type="button" (click)="mode.set('totp')">
              Revenir au code d’authentification
            </button>
          }
        </div>
      </section>
    </main>
  `,
  styles: `
    .auth { display: grid; grid-template-columns: 65fr 35fr; min-height: 100vh; }
    .brand { background: linear-gradient(160deg, #0b2b33 0%, #0e4a54 55%, #0e7c86 100%); color: #f2fbfc; display: flex; align-items: center; padding: 4rem; }
    .brand-inner { max-width: 34rem; }
    .mark { letter-spacing: 0.42em; font-size: 0.85rem; font-weight: 600; opacity: 0.85; }
    h1 { font-size: clamp(2.2rem, 4vw, 3.4rem); font-weight: 300; margin: 0.6rem 0 1.2rem; }
    .brand p { font-size: 1.05rem; line-height: 1.6; opacity: 0.82; margin: 0; }
    .dots { display: flex; gap: 0.5rem; margin-top: 2.4rem; }
    .dots span { width: 0.55rem; height: 0.55rem; border-radius: 50%; background: #4fd1c5; }
    .panel { background: var(--cc-surface); display: flex; align-items: center; justify-content: center; padding: 2.5rem; }
    .card { width: 100%; max-width: 22rem; display: flex; flex-direction: column; gap: 0.55rem; }
    .form { display: flex; flex-direction: column; gap: 0.55rem; }
    h2 { margin: 0; font-size: 1.35rem; font-weight: 600; }
    .hint { margin: 0 0 1rem; color: var(--cc-muted); font-size: 0.9rem; }
    label { font-size: 0.82rem; font-weight: 600; color: var(--cc-muted); }
    input { padding: 0.65rem 0.75rem; border: 1px solid var(--cc-border); border-radius: var(--cc-radius); outline: none; }
    input:focus { border-color: var(--cc-teal); box-shadow: 0 0 0 3px rgba(14, 124, 134, 0.15); }
    button { margin-top: 0.9rem; padding: 0.75rem 1rem; border: 0; border-radius: var(--cc-radius); background: var(--cc-teal); color: #fff; font-weight: 600; cursor: pointer; }
    button:hover:not(:disabled) { background: var(--cc-teal-dark); }
    button:disabled { opacity: 0.65; cursor: default; }
    .link { background: none; color: var(--cc-teal); padding: 0.4rem 0; margin-top: 0.4rem; font-weight: 500; text-align: left; }
    .link:hover { background: none; text-decoration: underline; }
    @media (max-width: 860px) { .auth { grid-template-columns: 1fr; } .brand { padding: 2rem; } }
  `,
})
export class MfaPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly mode = signal<'totp' | 'recovery'>('totp');
  readonly code = signal('');
  readonly recoveryEmail = signal(this.auth.pendingEmail());
  readonly recoveryCode = signal('');
  readonly error = signal('');
  readonly loading = signal(false);
  readonly hasChallenge = computed(() => !!this.auth.mfaToken());

  constructor() {
    if (!this.auth.mfaToken() && !this.auth.pendingEmail()) {
      void this.router.navigateByUrl('/login');
    }
  }

  switchToRecovery(): void {
    this.error.set('');
    this.mode.set('recovery');
  }

  private afterLoginUrl(): string {
    return this.auth.operator()?.mustChangePassword ? '/change-password' : '/';
  }

  submitTotp(): void {
    if (this.loading()) {
      return;
    }
    const token = this.auth.mfaToken();
    if (!token) {
      void this.router.navigateByUrl('/login');
      return;
    }
    if (!/^\d{6}$/.test(this.code().trim())) {
      this.error.set('Le code doit contenir 6 chiffres.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.auth.verifyMfa(token, this.code().trim()).subscribe({
      next: () => void this.router.navigateByUrl(this.afterLoginUrl()),
      error: (err) => {
        this.error.set(problemMessage(err));
        this.loading.set(false);
      },
    });
  }

  submitRecovery(): void {
    if (this.loading()) {
      return;
    }
    if (!this.recoveryEmail().trim() || !this.recoveryCode().trim()) {
      this.error.set('Renseignez votre e-mail et la clé de secours.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.auth.recovery(this.recoveryEmail(), this.recoveryCode().trim()).subscribe({
      next: () => {
        this.recoveryCode.set('');
        void this.router.navigateByUrl(this.afterLoginUrl());
      },
      error: (err) => {
        this.error.set(problemMessage(err));
        this.loading.set(false);
      },
    });
  }
}
