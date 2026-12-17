import { Location } from '@angular/common';
import { Component, computed, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AuthService } from '../../../core/auth/auth.service';

/** S-05 · /403 Accès refusé and /404 Page introuvable (kind comes from the route data). */
@Component({
  selector: 'app-error-page',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './error-page.component.html',
  styleUrl: './error-page.component.scss'
})
export class ErrorPageComponent {
  readonly kind = input<'403' | '404'>('404');
  private readonly auth = inject(AuthService);
  private readonly location = inject(Location);
  protected readonly home = computed(() => (this.auth.isLoggedIn() ? this.auth.homeFor(this.auth.role()) : '/login'));

  protected back(): void {
    this.location.back();
  }
}
