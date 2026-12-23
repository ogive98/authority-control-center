import { Routes } from '@angular/router';
import { authGuard, guestGuard } from './core/auth.guard';
import { portalGuard, portalGuestGuard } from './core/portal.guard';
import { ShellPage } from './pages/shell-page';

export const routes: Routes = [
  {
    path: 'login',
    loadComponent: () => import('./pages/login-page').then((m) => m.LoginPage),
    canActivate: [guestGuard],
  },
  {
    path: 'mfa',
    loadComponent: () => import('./pages/mfa-page').then((m) => m.MfaPage),
    canActivate: [guestGuard],
  },
  {
    path: 'tarifs',
    loadComponent: () => import('./pages/pricing-page').then((m) => m.PricingPage),
  },
  {
    path: 'inscription',
    loadComponent: () => import('./pages/register-page').then((m) => m.RegisterPage),
    canActivate: [portalGuestGuard],
  },
  {
    path: 'connexion',
    loadComponent: () => import('./pages/portal-login-page').then((m) => m.PortalLoginPage),
    canActivate: [portalGuestGuard],
  },
  {
    path: 'portail',
    loadComponent: () => import('./pages/portal-page').then((m) => m.PortalPage),
    canActivate: [portalGuard],
  },
  {
    path: '',
    component: ShellPage,
    canActivate: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'supervision' },
      {
        path: 'supervision',
        loadComponent: () => import('./pages/supervision-page').then((m) => m.SupervisionPage),
      },
      {
        path: 'clients',
        loadComponent: () => import('./pages/clients-page').then((m) => m.ClientsPage),
      },
      {
        path: 'instances',
        loadComponent: () => import('./pages/instances-page').then((m) => m.InstancesPage),
      },
      {
        path: 'licences',
        loadComponent: () => import('./pages/licenses-page').then((m) => m.LicensesPage),
      },
      {
        path: 'entitlements',
        loadComponent: () => import('./pages/entitlements-page').then((m) => m.EntitlementsPage),
      },
      {
        path: 'commands',
        loadComponent: () => import('./pages/commands-page').then((m) => m.CommandsPage),
      },
      {
        path: 'registry',
        loadComponent: () => import('./pages/registry-page').then((m) => m.RegistryPage),
      },
      {
        path: 'releases',
        loadComponent: () => import('./pages/releases-page').then((m) => m.ReleasesPage),
      },
      {
        path: 'facturation',
        loadComponent: () => import('./pages/billing-page').then((m) => m.BillingPage),
      },
      {
        path: 'marketplace',
        loadComponent: () => import('./pages/marketplace-page').then((m) => m.MarketplacePage),
      },
      {
        path: 'support',
        loadComponent: () => import('./pages/support-page').then((m) => m.SupportPage),
      },
      {
        path: 'audit',
        loadComponent: () => import('./pages/audit-page').then((m) => m.AuditPage),
      },
      {
        path: 'editions',
        loadComponent: () => import('./pages/editions-page').then((m) => m.EditionsPage),
      },
      {
        path: 'change-password',
        loadComponent: () => import('./pages/change-password-page').then((m) => m.ChangePasswordPage),
      },
      {
        path: 'operateurs',
        loadComponent: () => import('./pages/operators-page').then((m) => m.OperatorsPage),
      },
      {
        path: 'approbations',
        loadComponent: () => import('./pages/approvals-page').then((m) => m.ApprovalsPage),
      },
      {
        path: 'slo',
        loadComponent: () => import('./pages/slo-page').then((m) => m.SloPage),
      },
    ],
  },
  { path: '**', redirectTo: '' },
];
