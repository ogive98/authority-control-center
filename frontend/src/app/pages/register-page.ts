import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { PortalService, portalErrorMessage } from '../core/portal.service';

@Component({
  selector: 'cc-register-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule, RouterLink],
  template: `
    <main class="cc-auth">
      <section class="cc-auth-brand">
        <div class="cc-auth-brand-inner">
          <span class="mark">AUTHORITY</span>
          <h1>Créer votre compte client</h1>
          <p>
            Un compte unique pour souscrire vos abonnements, payer vos factures, suivre vos instances AUTHORITY et générer vos
            jetons d’installation.
          </p>
          <div class="dots" aria-hidden="true"><span></span><span></span><span></span></div>
        </div>
      </section>
      <section class="cc-auth-panel">
        <form class="cc-auth-form" (ngSubmit)="submit()">
          <h2>Inscription</h2>
          <p class="hint">Créez votre espace client en quelques secondes.</p>
          <label for="companyName">Société</label>
          <input
            id="companyName"
            name="companyName"
            type="text"
            autocomplete="organization"
            required
            [ngModel]="companyName()"
            (ngModelChange)="companyName.set($event)"
          />
          <label for="displayName">Nom et prénom</label>
          <input
            id="displayName"
            name="displayName"
            type="text"
            autocomplete="name"
            required
            [ngModel]="displayName()"
            (ngModelChange)="displayName.set($event)"
          />
          <label for="email">Adresse e-mail</label>
          <input
            id="email"
            name="email"
            type="email"
            autocomplete="email"
            required
            [ngModel]="email()"
            (ngModelChange)="email.set($event)"
          />
          <label for="password">Mot de passe (12 caractères minimum)</label>
          <input
            id="password"
            name="password"
            type="password"
            autocomplete="new-password"
            required
            [ngModel]="password()"
            (ngModelChange)="password.set($event)"
          />
          <label for="passwordConfirm">Confirmer le mot de passe</label>
          <input
            id="passwordConfirm"
            name="passwordConfirm"
            type="password"
            autocomplete="new-password"
            required
            [ngModel]="passwordConfirm()"
            (ngModelChange)="passwordConfirm.set($event)"
          />
          @if (error()) {
            <p class="cc-error" role="alert">{{ error() }}</p>
          }
          <button type="submit" class="primary" [disabled]="loading()">
            {{ loading() ? 'Création…' : 'Créer mon compte' }}
          </button>
          <div class="links">
            <a routerLink="/connexion">J’ai déjà un compte — se connecter</a>
            <a routerLink="/tarifs">Voir les offres et tarifs</a>
          </div>
        </form>
      </section>
    </main>
  `,
})
export class RegisterPage {
  private readonly portal = inject(PortalService);
  private readonly router = inject(Router);

  readonly companyName = signal('');
  readonly displayName = signal('');
  readonly email = signal('');
  readonly password = signal('');
  readonly passwordConfirm = signal('');
  readonly error = signal('');
  readonly loading = signal(false);

  submit(): void {
    if (this.loading()) {
      return;
    }
    const company = this.companyName().trim();
    const name = this.displayName().trim();
    const email = this.email().trim();
    if (company.length < 2 || name.length < 2) {
      this.error.set('Renseignez le nom de votre société et votre nom (2 caractères minimum).');
      return;
    }
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      this.error.set('Saisissez une adresse e-mail valide.');
      return;
    }
    if (this.password().length < 12) {
      this.error.set('Le mot de passe doit contenir au moins 12 caractères.');
      return;
    }
    if (this.password() !== this.passwordConfirm()) {
      this.error.set('Les mots de passe ne correspondent pas.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.portal
      .register({ companyName: company, displayName: name, email, password: this.password() })
      .subscribe({
        next: () => {
          void this.router.navigateByUrl('/portail');
        },
        error: (err) => {
          this.error.set(portalErrorMessage(err, 'Impossible de créer le compte.'));
          this.loading.set(false);
        },
      });
  }
}
