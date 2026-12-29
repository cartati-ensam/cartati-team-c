import { Component, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter, map } from 'rxjs';
import { AuthService } from '../../../core/auth/auth.service';
import { CurrentUser } from '../../../core/auth/current-user';

const TAB_URLS = ['/accueil', '/cartes', '/operations', '/profil', '/portefeuille'];

/**
 * Cardholder space (role CLIENT): bank scene + navigation.
 * Phones: X-TabBar, shown on the main tabs only, not on detail screens or flows (C-07, C-08, C-09, C-11b).
 * Desktop (≥ 1024 px): a labelled sidebar on every page instead of the tab bar.
 */
@Component({
  selector: 'app-client-shell',
  standalone: true,
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './client-shell.component.html',
  styleUrl: './client-shell.component.scss'
})
export class ClientShellComponent {
  protected readonly auth = inject(AuthService);
  protected readonly user = inject(CurrentUser);
  private readonly router = inject(Router);
  private readonly url = toSignal(this.router.events.pipe(filter((e) => e instanceof NavigationEnd), map(() => this.router.url)), { initialValue: this.router.url });
  protected readonly showTabs = computed(() => TAB_URLS.includes(this.url().split('?')[0]));

  constructor() {
    this.user.load();
  }
}
