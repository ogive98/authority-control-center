import { HttpErrorResponse } from '@angular/common/http';
import { Component, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService, Problem, problemMessage } from '../core/auth.service';

@Component({
  selector: 'cc-change-password-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FormsModule],
  template: `
    <section class="ops-head">
      <div>
        <h1>Changer le mot de passe</h1>
        <p>
          Mot de passe de 12 à 200 caractères, différent de l’actuel. Le changement déconnecte vos
          autres sessions actives ; la session en cours reste ouverte.
        </p>
      </div>
    </section>

    @if (auth.operator()?.mustChangePassword) {
      <p class="alert error" role="alert">
        Changement de mot de passe obligatoire avant d’utiliser la console (mot de passe initial ou
        réinitialisé par un administrateur).
      </p>
    }
    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }

    <section class="card">
      <h2>Nouveau mot de passe</h2>
      <form class="ops-form" (ngSubmit)="submit()">
        <div class="field">
          <label for="cp-current">Mot de passe actuel *</label>
          <input
            id="cp-current"
            name="currentPassword"
            type="password"
            autocomplete="current-password"
            maxlength="200"
            required
            [ngModel]="currentPassword()"
            (ngModelChange)="currentPassword.set($event)"
          />
        </div>
        <div class="field">
          <label for="cp-new">Nouveau mot de passe * (12 caractères min.)</label>
          <input
            id="cp-new"
            name="newPassword"
            type="password"
            autocomplete="new-password"
            maxlength="200"
            required
            [ngModel]="newPassword()"
            (ngModelChange)="newPassword.set($event)"
          />
        </div>
        <div class="field">
          <label for="cp-confirm">Confirmation *</label>
          <input
            id="cp-confirm"
            name="confirmPassword"
            type="password"
            autocomplete="new-password"
            maxlength="200"
            required
            [ngModel]="confirmPassword()"
            (ngModelChange)="confirmPassword.set($event)"
          />
        </div>
        <div class="form-actions">
          <button class="btn" type="submit" [disabled]="busy()">
            {{ busy() ? 'Enregistrement…' : 'Changer le mot de passe' }}
          </button>
        </div>
      </form>
    </section>
  `,
})
export class ChangePasswordPage {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly currentPassword = signal('');
  readonly newPassword = signal('');
  readonly confirmPassword = signal('');
  readonly error = signal('');
  readonly busy = signal(false);

  submit(): void {
    if (this.busy()) {
      return;
    }
    const current = this.currentPassword();
    const next = this.newPassword();
    if (!current) {
      this.error.set('Saisissez votre mot de passe actuel.');
      return;
    }
    if (next.length < 12 || next.length > 200) {
      this.error.set('Le nouveau mot de passe doit contenir 12 à 200 caractères.');
      return;
    }
    if (next !== this.confirmPassword()) {
      this.error.set('La confirmation ne correspond pas au nouveau mot de passe.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    this.auth.changePassword(current, next).subscribe({
      next: () => {
        this.busy.set(false);
        void this.router.navigateByUrl('/');
      },
      error: (err) => {
        this.busy.set(false);
        if (err instanceof HttpErrorResponse && (err.error as Problem | null)?.code === 'CC.INVALID_CREDENTIALS') {
          this.error.set('Mot de passe actuel incorrect.');
          return;
        }
        this.error.set(problemMessage(err));
      },
    });
  }
}
