import { Routes } from '@angular/router';
import { authGuard, guestGuard } from './core/auth.guard';
import { AuditPage } from './pages/audit-page';
import { BillingPage } from './pages/billing-page';
import { ChangePasswordPage } from './pages/change-password-page';
import { ClientsPage } from './pages/clients-page';
import { CommandsPage } from './pages/commands-page';
import { EditionsPage } from './pages/editions-page';
import { EntitlementsPage } from './pages/entitlements-page';
import { InstancesPage } from './pages/instances-page';
import { LicensesPage } from './pages/licenses-page';
import { LoginPage } from './pages/login-page';
import { MarketplacePage } from './pages/marketplace-page';
import { MfaPage } from './pages/mfa-page';
import { OperatorsPage } from './pages/operators-page';
import { RegistryPage } from './pages/registry-page';
import { ReleasesPage } from './pages/releases-page';
import { ShellPage } from './pages/shell-page';
import { SupportPage } from './pages/support-page';
import { SupervisionPage } from './pages/supervision-page';

export const routes: Routes = [
  { path: 'login', component: LoginPage, canActivate: [guestGuard] },
  { path: 'mfa', component: MfaPage, canActivate: [guestGuard] },
  {
    path: '',
    component: ShellPage,
    canActivate: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'supervision' },
      { path: 'supervision', component: SupervisionPage },
      { path: 'clients', component: ClientsPage },
      { path: 'instances', component: InstancesPage },
      { path: 'licences', component: LicensesPage },
      { path: 'entitlements', component: EntitlementsPage },
      { path: 'commands', component: CommandsPage },
      { path: 'registry', component: RegistryPage },
      { path: 'releases', component: ReleasesPage },
      { path: 'facturation', component: BillingPage },
      { path: 'marketplace', component: MarketplacePage },
      { path: 'support', component: SupportPage },
      { path: 'audit', component: AuditPage },
      { path: 'editions', component: EditionsPage },
      { path: 'change-password', component: ChangePasswordPage },
      { path: 'operateurs', component: OperatorsPage },
    ],
  },
  { path: '**', redirectTo: '' },
];
