import { Component, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter, map } from 'rxjs';
import { AuthService } from '../../../core/auth/auth.service';
import { CurrentUser } from '../../../core/auth/current-user';

/** Back-office of the bank (AGENT and ADMIN): X-SideBank + content. Admin links only for an ADMIN. */
@Component({
  selector: 'app-bank-shell',
  standalone: true,
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './bank-shell.component.html',
  styleUrl: './bank-shell.component.scss'
})
export class BankShellComponent {
  protected readonly auth = inject(AuthService);
  protected readonly isAdmin = computed(() => this.auth.role() === 'ADMIN');
  private readonly router = inject(Router);
  private readonly url = toSignal(this.router.events.pipe(filter((e) => e instanceof NavigationEnd), map(() => this.router.url)), { initialValue: this.router.url });

  /** A list and its detail pages, but not the "nouveau" page next to it. */
  protected active(base: string): boolean {
    const path = this.url().split('?')[0];
    return path === base || (path.startsWith(`${base}/`) && !path.endsWith('/nouveau'));
  }

  constructor() {
    inject(CurrentUser).load();
  }
}
