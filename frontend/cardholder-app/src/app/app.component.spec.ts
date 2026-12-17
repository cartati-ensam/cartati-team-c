import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideIonicAngular } from '@ionic/angular/standalone';
import { AppComponent } from './app.component';
import { AuthService } from './core/auth/auth.service';
import { provideData } from './data/data.providers';

describe('AppComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AppComponent],
      providers: [provideRouter([]), provideIonicAngular(), provideData(true)]
    }).compileComponents();
  });

  it('should create the app', () => {
    const fixture = TestBed.createComponent(AppComponent);
    expect(fixture.componentInstance).toBeTruthy();
  });

  it('shows the session-expired modal (S-04) only when the session expired', () => {
    const fixture = TestBed.createComponent(AppComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).not.toContain('Session expirée');
    sessionStorage.setItem('cartati.bank.session', JSON.stringify({ token: 't', userId: 'u', role: 'CLIENT', expiresAt: Date.now() + 60000, passwordChangeRequired: false }));
    const auth = TestBed.inject(AuthService);
    auth.sessionExpired.set(true);
    fixture.detectChanges();
    expect(el.textContent).toContain('Session expirée');
    sessionStorage.removeItem('cartati.bank.session');
  });
});
