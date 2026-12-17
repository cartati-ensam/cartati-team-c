import { ApplicationConfig } from '@angular/core';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideRouter, withComponentInputBinding, withInMemoryScrolling } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/standalone';
import { routes } from './app.routes';
import { authInterceptor } from './core/auth/auth.interceptor';
import { provideData } from './data/data.providers';

export const appConfig: ApplicationConfig = {
  providers: [
    // Ionic is used for its mobile building blocks (ion-content, pull-to-refresh, infinite scroll);
    // the look comes from the CARTATI design system, not from the Ionic theme.
    provideIonicAngular({ mode: 'ios' }),
    provideRouter(routes, withComponentInputBinding(), withInMemoryScrolling({ scrollPositionRestoration: 'top' })),
    provideHttpClient(withInterceptors([authInterceptor])),
    provideData()
  ]
};
