import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService, problemMessage } from '../core/auth.service';

@Component({
  selector: 'cc-login-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <main class="auth">
      <section class="brand">
        <div class="brand-inner">
          <span class="mark">AUTHORITY</span>
          <h1>Control Center</h1>
          <p>Licences, modules et instances AUTHORITY — un point de contrôle unique.</p>
          <div class="dots" aria-hidden="true"><span></span><span></span><span></span></div>
        </div>
      </section>
      <section class="panel">
        <form class="card" (ngSubmit)="submit()">
          <h2>Connexion opérateur</h2>
          <p class="hint">Étape 1 sur 2 : identifiants, puis code d’authentification.</p>
          <label for="email">Adresse e-mail</label>
          <input
            id="email"
            name="email"
            type="email"
            autocomplete="username"
            required
            [ngModel]="email()"
            (ngModelChange)="email.set($event)"
          />
          <label for="password">Mot de passe</label>
          <input
            id="password"
            name="password"
            type="password"
            autocomplete="current-password"
            required
            [ngModel]="password()"
            (ngModelChange)="password.set($event)"
          />
          @if (error()) {
            <p class="cc-error" role="alert">{{ error() }}</p>
          }
          <button type="submit" [disabled]="loading()">
            {{ loading() ? 'Vérification…' : 'Continuer' }}
          </button>
        </form>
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
    .dots span { width: 0.55rem; height: 0.55rem; border-radius: 50%; background: #4fd1c5; animation: pulse 1.8s ease-in-out infinite; }
    .dots span:nth-child(2) { animation-delay: 0.25s; }
    .dots span:nth-child(3) { animation-delay: 0.5s; }
    @keyframes pulse { 0%, 100% { opacity: 0.35; transform: translateY(0); } 50% { opacity: 1; transform: translateY(-3px); } }
    .panel { background: var(--cc-surface); display: flex; align-items: center; justify-content: center; padding: 2.5rem; }
    .card { width: 100%; max-width: 22rem; display: flex; flex-direction: column; gap: 0.55rem; }
    h2 { margin: 0; font-size: 1.35rem; font-weight: 600; }
    .hint { margin: 0 0 1rem; color: var(--cc-muted); font-size: 0.9rem; }
    label { font-size: 0.82rem; font-weight: 600; color: var(--cc-muted); }
    input { padding: 0.65rem 0.75rem; border: 1px solid var(--cc-border); border-radius: var(--cc-radius); outline: none; }
    input:focus { border-color: var(--cc-teal); box-shadow: 0 0 0 3px rgba(14, 124, 134, 0.15); }
    button { margin-top: 0.9rem; padding: 0.75rem 1rem; border: 0; border-radius: var(--cc-radius); background: var(--cc-teal); color: #fff; font-weight: 600; cursor: pointer; }
    button:hover:not(:disabled) { background: var(--cc-teal-dark); }
    button:disabled { opacity: 0.65; cursor: default; }
    @media (max-width: 860px) { .auth { grid-template-columns: 1fr; } .brand { padding: 2rem; } }
  `,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly email = signal('');
  readonly password = signal('');
  readonly error = signal('');
  readonly loading = signal(false);

  submit(): void {
    if (this.loading()) {
      return;
    }
    if (!this.email().trim() || !this.password()) {
      this.error.set('Renseignez votre e-mail et votre mot de passe.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.auth.login(this.email(), this.password()).subscribe({
      next: (result) => {
        this.auth.mfaToken.set(result.mfaToken);
        void this.router.navigateByUrl('/mfa');
      },
      error: (err) => {
        this.error.set(problemMessage(err));
        this.loading.set(false);
      },
    });
  }
}
