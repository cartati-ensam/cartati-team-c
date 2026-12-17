import { Component, inject } from '@angular/core';
import { Router } from '@angular/router';
import { AuthService } from '../../../core/auth/auth.service';

/** S-04 · Session expirée: global modal shown when an authenticated call answers 401. */
@Component({
  selector: 'app-session-expired',
  standalone: true,
  templateUrl: './session-expired.component.html',
  styleUrl: './session-expired.component.scss'
})
export class SessionExpiredComponent {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  protected relogin(): void {
    const returnUrl = this.router.url;
    this.auth.logout();
    void this.router.navigate(['/login'], { queryParams: { returnUrl } });
  }
}
