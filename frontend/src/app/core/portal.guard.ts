import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, map, of } from 'rxjs';
import { PortalService } from './portal.service';

export const portalGuard: CanActivateFn = (_route, state) => {
  const portal = inject(PortalService);
  const router = inject(Router);
  if (portal.profile()) {
    return true;
  }
  return portal.restore().pipe(
    map((authenticated) =>
      authenticated ? true : router.createUrlTree(['/connexion'], { queryParams: { redirect: state.url } }),
    ),
    catchError(() => of(router.createUrlTree(['/connexion'], { queryParams: { redirect: state.url } }))),
  );
};

export const portalGuestGuard: CanActivateFn = () => {
  const portal = inject(PortalService);
  const router = inject(Router);
  if (portal.profile()) {
    return router.createUrlTree(['/portail']);
  }
  return portal.restore().pipe(
    map((authenticated) => (authenticated ? router.createUrlTree(['/portail']) : true)),
    catchError(() => of(true)),
  );
};
