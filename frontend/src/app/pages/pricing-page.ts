import { ChangeDetectionStrategy, Component, OnInit, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { PortalCatalog, PortalEdition, PortalPlan, PortalService, portalErrorMessage } from '../core/portal.service';
import { fmtMoneyMinor } from '../core/ui';

@Component({
  selector: 'cc-pricing-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [RouterLink],
  template: `
    <div class="cc-shell">
      <header class="pub-header">
        <a class="pub-brand" routerLink="/tarifs">
          <span class="mark">AUTHORITY</span>
          <span class="sub">Control Center</span>
        </a>
        <nav class="pub-nav" aria-label="Navigation publique">
          <a routerLink="/tarifs">Tarifs</a>
          @if (portal.profile()) {
            <a class="btn small" routerLink="/portail">Mon espace client</a>
          } @else {
            <a routerLink="/connexion">Connexion</a>
            <a class="btn small" routerLink="/inscription">Créer un compte</a>
          }
        </nav>
      </header>

      <main class="pub-main">
        <section class="pub-hero">
          <h1>AUTHORITY — abonnements et marketplace</h1>
          <p>
            Choisissez votre édition AUTHORITY, souscrivez en ligne et recevez immédiatement votre abonnement, votre licence et
            votre instance. Paiement sécurisé par carte ou virement sur facture.
          </p>
        </section>

        @if (error()) {
          <div class="alert error" role="alert">
            <span>{{ error() }}</span>
            <button type="button" class="btn ghost small" (click)="load()">Réessayer</button>
          </div>
        }

        <section class="portal-section">
          <h2>Offres et tarifs</h2>
          @if (loading()) {
            <div class="card"><p class="hint">Chargement des offres…</p></div>
          } @else if (catalog().plans.length === 0) {
            <div class="card"><p class="hint">Aucune offre n’est publiée pour le moment. Contactez le support AUTHORITY.</p></div>
          } @else {
            <div class="plan-grid">
              @for (plan of catalog().plans; track plan.id) {
                <article class="plan-card">
                  <div class="chips">
                    <span class="badge edition">{{ plan.editionCode || 'Toutes éditions' }}</span>
                    <span class="badge">{{ intervalLabel(plan.interval) }}</span>
                  </div>
                  <h3>{{ plan.name }}</h3>
                  <div class="price">
                    {{ fmtMoneyMinor(plan.unitAmountMinor, plan.currency) }}
                    <small>HT {{ intervalSuffix(plan.interval) }}</small>
                  </div>
                  <div class="tax">
                    TVA {{ taxLabel(plan.taxRateBp) }} · soit
                    <strong>{{ fmtMoneyMinor(ttcMinor(plan), plan.currency) }} TTC</strong>
                  </div>
                  <div class="spacer"></div>
                  <button type="button" class="btn" (click)="choose(plan)">Souscrire</button>
                </article>
              }
            </div>
          }
        </section>

        @if (catalog().editions.length > 0) {
          <section class="portal-section">
            <h2>Éditions AUTHORITY couvertes</h2>
            <div class="plan-grid">
              @for (edition of catalog().editions; track edition.code) {
                <article class="plan-card">
                  <div class="chips"><span class="badge edition">{{ edition.code }}</span></div>
                  <h3>{{ edition.label }}</h3>
                  @if (edition.description) {
                    <p class="hint">{{ edition.description }}</p>
                  }
                </article>
              }
            </div>
          </section>
        }

        <section class="portal-section">
          <h2>Marketplace</h2>
          @if (marketplaceItems().length === 0) {
            <div class="card"><p class="hint">Aucun module publié au catalogue pour le moment.</p></div>
          } @else {
            <div class="table-wrap">
              <table class="ops-table">
                <thead>
                  <tr>
                    <th>Module</th>
                    <th>Édition</th>
                    <th>Catégorie</th>
                    <th>Éditeur</th>
                    <th>Version</th>
                  </tr>
                </thead>
                <tbody>
                  @for (item of marketplaceItems(); track item.listingId) {
                    <tr>
                      <td>
                        <strong>{{ item.name || item.code }}</strong>
                        @if (item.summary) {
                          <div class="muted small">{{ item.summary }}</div>
                        }
                      </td>
                      <td><span class="badge edition">{{ editionLabel(item.editionCode) }}</span></td>
                      <td>{{ item.category || '—' }}</td>
                      <td>{{ item.publisherName || '—' }}</td>
                      <td class="mono">{{ item.version?.version || '—' }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        </section>

        <section class="card">
          <h2>Besoin d’aide ou d’un paiement par virement ?</h2>
          <p class="hint">
            Créez votre compte, passez commande : si le paiement en ligne n’est pas disponible, la commande est enregistrée en
            virement. L’équipe AUTHORITY la confirme après réception des fonds, et votre instance est provisionnée automatiquement.
          </p>
          <div class="ops-actions">
            @if (portal.profile()) {
              <a class="btn" routerLink="/portail">Ouvrir mon espace client</a>
            } @else {
              <a class="btn" routerLink="/inscription">Créer mon compte</a>
              <a class="btn ghost" routerLink="/connexion">J’ai déjà un compte</a>
            }
          </div>
        </section>
      </main>
    </div>
  `,
})
export class PricingPage implements OnInit {
  readonly portal = inject(PortalService);
  private readonly router = inject(Router);

  readonly catalog = signal<PortalCatalog>({ plans: [], editions: [], marketplace: null });
  readonly loading = signal(true);
  readonly error = signal('');

  readonly marketplaceItems = computed(() => this.catalog().marketplace?.items ?? []);

  ngOnInit(): void {
    if (!this.portal.profile()) {
      this.portal.restore().subscribe();
    }
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.error.set('');
    this.portal.catalog({ limit: 24 }).subscribe({
      next: (catalog) => {
        this.catalog.set({
          plans: catalog.plans ?? [],
          editions: catalog.editions ?? [],
          marketplace: catalog.marketplace ?? null,
        });
        this.loading.set(false);
      },
      error: (err) => {
        this.error.set(portalErrorMessage(err, 'Impossible de charger le catalogue public.'));
        this.loading.set(false);
      },
    });
  }

  choose(plan: PortalPlan): void {
    const target = `/portail?plan=${encodeURIComponent(plan.id)}`;
    if (this.portal.profile()) {
      void this.router.navigate(['/portail'], { queryParams: { plan: plan.id } });
      return;
    }
    void this.router.navigate(['/connexion'], { queryParams: { redirect: target } });
  }

  ttcMinor(plan: PortalPlan): number {
    const bp = plan.taxRateBp ?? 0;
    return Math.round((plan.unitAmountMinor * (10000 + bp)) / 10000);
  }

  taxLabel(bp: number | null | undefined): string {
    return `${((bp ?? 0) / 100).toLocaleString('fr-FR', { maximumFractionDigits: 2 })} %`;
  }

  intervalLabel(interval: string | undefined): string {
    switch ((interval || '').toUpperCase()) {
      case 'MONTHLY':
        return 'Mensuel';
      case 'YEARLY':
        return 'Annuel';
      default:
        return interval || '—';
    }
  }

  intervalSuffix(interval: string | undefined): string {
    switch ((interval || '').toUpperCase()) {
      case 'MONTHLY':
        return '/ mois';
      case 'YEARLY':
        return '/ an';
      default:
        return '';
    }
  }

  editionLabel(code: string | undefined): string {
    if (!code) {
      return 'Toutes';
    }
    const editions: PortalEdition[] = this.catalog().editions;
    return editions.find((e) => e.code === code)?.label || code;
  }

  protected readonly fmtMoneyMinor = fmtMoneyMinor;
}
