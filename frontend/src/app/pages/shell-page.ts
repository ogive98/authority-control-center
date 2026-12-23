import { Component, computed, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { EditionContext } from '../core/edition-context.service';

const NAV: { path: string; label: string; permission: string }[] = [
  { path: '/supervision', label: 'Supervision', permission: 'read' },
  { path: '/slo', label: 'SLO', permission: 'read' },
  { path: '/clients', label: 'Clients', permission: 'read' },
  { path: '/instances', label: 'Instances', permission: 'read' },
  { path: '/licences', label: 'Licences', permission: 'read' },
  { path: '/entitlements', label: 'Entitlements', permission: 'read' },
  { path: '/commands', label: 'Commandes', permission: 'read' },
  { path: '/registry', label: 'Registre', permission: 'read' },
  { path: '/releases', label: 'Releases', permission: 'read' },
  { path: '/facturation', label: 'Facturation', permission: 'read' },
  { path: '/marketplace', label: 'Marketplace', permission: 'read' },
  { path: '/support', label: 'Support', permission: 'read' },
  { path: '/audit', label: 'Audit', permission: 'audit.read' },
  { path: '/editions', label: 'Éditions', permission: 'read' },
  { path: '/operateurs', label: 'Opérateurs', permission: 'admin' },
  { path: '/approbations', label: 'Approbations', permission: 'admin' },
];

@Component({
  selector: 'cc-shell-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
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
        @for (item of nav(); track item.path) {
          <a [routerLink]="item.path" routerLinkActive="active">{{ item.label }}</a>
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
  readonly nav = computed(() => {
    const permissions = this.auth.permissions();
    return NAV.filter((item) => permissions.includes(item.permission));
  });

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
