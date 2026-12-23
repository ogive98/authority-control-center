import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { PortalService, portalErrorMessage, safePortalRedirect } from '../core/portal.service';

@Component({
  selector: 'cc-portal-login-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink],
  template: `
    <main class="cc-auth">
      <section class="cc-auth-brand">
        <div class="cc-auth-brand-inner">
          <span class="mark">AUTHORITY</span>
          <h1>Espace client</h1>
          <p>Retrouvez vos abonnements, vos factures, vos instances et vos licences AUTHORITY.</p>
          <div class="dots" aria-hidden="true"><span></span><span></span><span></span></div>
        </div>
      </section>
      <section class="cc-auth-panel">
        <form class="cc-auth-form" (ngSubmit)="submit()">
          <h2>Connexion client</h2>
          <p class="hint">Accédez à votre espace de souscription et de facturation.</p>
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
          <button type="submit" class="primary" [disabled]="loading()">
            {{ loading() ? 'Connexion…' : 'Se connecter' }}
          </button>
          <div class="links">
            <a routerLink="/inscription">Pas encore de compte ? Créer un compte</a>
            <a routerLink="/tarifs">Découvrir les offres et tarifs</a>
          </div>
        </form>
      </section>
    </main>
  `,
})
export class PortalLoginPage {
  private readonly portal = inject(PortalService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  readonly email = signal('');
  readonly password = signal('');
  readonly error = signal('');
  readonly loading = signal(false);

  submit(): void {
    if (this.loading()) {
      return;
    }
    const email = this.email().trim();
    if (!email || !this.password()) {
      this.error.set('Renseignez votre e-mail et votre mot de passe.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.portal.login(email, this.password()).subscribe({
      next: () => {
        const redirect = safePortalRedirect(this.route.snapshot.queryParamMap.get('redirect'), '/portail');
        void this.router.navigateByUrl(redirect);
      },
      error: (err) => {
        this.error.set(portalErrorMessage(err, 'Connexion impossible.'));
        this.loading.set(false);
      },
    });
  }
}
