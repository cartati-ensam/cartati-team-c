import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { Role } from '../models/auth.model';
import { AuthService } from './auth.service';

/** Logged in, password already changed, and one of the allowed roles; otherwise /login, S-02 or /403. */
export function roleGuard(...roles: Role[]): CanActivateFn {
  return (_route, state) => {
    const auth = inject(AuthService);
    const router = inject(Router);
    const session = auth.session();
    if (!session) {
      return router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
    }
    if (session.passwordChangeRequired) {
      return router.createUrlTree(['/premiere-connexion']);
    }
    return roles.includes(session.role) ? true : router.createUrlTree(['/403']);
  };
}

/** S-02 is only reachable with a session that still has a temporary password. */
export const firstLoginGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const session = auth.session();
  if (!session) {
    return router.createUrlTree(['/login']);
  }
  return session.passwordChangeRequired ? true : router.createUrlTree([auth.homeFor(session.role)]);
};
