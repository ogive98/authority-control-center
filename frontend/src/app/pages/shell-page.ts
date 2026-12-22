import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';

@Component({
  selector: 'cc-shell-page',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, FormsModule],
  template: `
    <div class="cc-shell">
      <header class="cc-header">
        <div class="cc-brand">
          <span class="mark">AUTHORITY</span>
          <span class="sub">Control Center</span>
        </div>
        <div class="cc-ctx">
          <label for="edition-select">Édition</label>
          <select
            id="edition-select"
            name="edition"
            [ngModel]="editions.selected()"
            (ngModelChange)="editions.select($event)"
          >
            <option value="">Toutes éditions (vue consolidée)</option>
            @for (e of editions.editions(); track e.code) {
              <option [value]="e.code">{{ e.label }}{{ e.status === 'RETIRED' ? ' (retirée)' : '' }}</option>
            }
          </select>
        </div>
        @if (auth.operator(); as op) {
          <div class="cc-who">
            <div>
              <strong>{{ op.displayName }}</strong>
              <span>{{ op.email }} · {{ op.roles.join(', ') }}</span>
              <a routerLink="/change-password" routerLinkActive="active">Changer le mot de passe</a>
            </div>
            <button type="button" (click)="logout()" [disabled]="busy()">Se déconnecter</button>
          </div>
        }
      </header>

      <nav class="cc-tabs" aria-label="Navigation principale">
        <a routerLink="/supervision" routerLinkActive="active">Supervision</a>
        <a routerLink="/clients" routerLinkActive="active">Clients</a>
        <a routerLink="/instances" routerLinkActive="active">Instances</a>
        <a routerLink="/licences" routerLinkActive="active">Licences</a>
        <a routerLink="/entitlements" routerLinkActive="active">Entitlements</a>
        <a routerLink="/commands" routerLinkActive="active">Commandes</a>
        <a routerLink="/registry" routerLinkActive="active">Registre</a>
        <a routerLink="/releases" routerLinkActive="active">Releases</a>
        <a routerLink="/facturation" routerLinkActive="active">Facturation</a>
        <a routerLink="/marketplace" routerLinkActive="active">Marketplace</a>
        <a routerLink="/support" routerLinkActive="active">Support</a>
        <a routerLink="/audit" routerLinkActive="active">Audit</a>
        <a routerLink="/editions" routerLinkActive="active">Éditions</a>
        @if (isAdmin()) {
          <a routerLink="/operateurs" routerLinkActive="active">Opérateurs</a>
        }
      </nav>

      <main class="cc-main">
        @if (auth.operator()?.mustChangePassword) {
          <p class="alert error" role="alert">
            Changement de mot de passe obligatoire avant d’utiliser la console.
            <a routerLink="/change-password">Changer maintenant</a>
          </p>
        }
        @if (editions.error()) {
          <p class="alert error" role="alert">{{ editions.error() }}</p>
        }
        @if (auth.freshRecoveryCodes().length > 0) {
          <section class="ops-notice" role="alert">
            <h2>Nouvelles clés de secours</h2>
            <p>
              Notez ces 3 clés maintenant : elles ne seront plus jamais affichées. Chaque clé sert une
              seule fois.
            </p>
            <ul>
              @for (code of auth.freshRecoveryCodes(); track code) {
                <li>{{ code }}</li>
              }
            </ul>
            <button class="btn small" type="button" (click)="dismissCodes()">J’ai noté mes clés</button>
          </section>
        }
        <router-outlet />
      </main>
    </div>
  `,
})
export class ShellPage {
  readonly auth = inject(AuthService);
  readonly editions = inject(EditionContext);
  private readonly router = inject(Router);
  readonly busy = signal(false);
  readonly isAdmin = computed(() => this.auth.operator()?.roles.includes('ADMIN') ?? false);

  constructor() {
    this.editions.load();
  }

  dismissCodes(): void {
    this.auth.freshRecoveryCodes.set([]);
  }

  logout(): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.auth.logout().subscribe({
      next: () => void this.router.navigateByUrl('/login'),
      error: () => void this.router.navigateByUrl('/login'),
    });
  }
}
