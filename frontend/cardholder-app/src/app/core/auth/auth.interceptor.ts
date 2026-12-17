import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';

/**
 * Adds the JWT to every call. The gateway validates it and rewrites X-User-Id from the token
 * (any X-User-Id sent by the browser is stripped). A 401 on an authenticated call = session expired (S-04).
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const session = auth.session();
  const isLogin = req.url.endsWith('/api/auth/login');
  const authed = session && !isLogin
    ? req.clone({ setHeaders: { Authorization: `Bearer ${session.token}` } })
    : req;
  return next(authed).pipe(
    catchError((err: { status?: number }) => {
      if (err?.status === 401 && session && !isLogin) {
        auth.expire();
      }
      return throwError(() => err);
    })
  );
};
