import { inject } from '@angular/core';
import { ActivatedRouteSnapshot, CanActivateFn, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { map } from 'rxjs';
import { AuthService } from './auth.service';

export const authGuard: CanActivateFn = (_route: ActivatedRouteSnapshot, state: RouterStateSnapshot) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const allow = (): boolean | UrlTree => {
    if (auth.operator()?.mustChangePassword && !state.url.startsWith('/change-password')) {
      return router.createUrlTree(['/change-password']);
    }
    return true;
  };
  if (auth.operator()) {
    return allow();
  }
  return auth
    .restore()
    .pipe(map((authenticated) => (authenticated ? allow() : router.createUrlTree(['/login']))));
};

export const guestGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.operator() ? false : true;
};
