import { Component, inject, input } from '@angular/core';
import { CurrentUser } from '../../../core/auth/current-user';
import { longFrDate } from '../../../core/format';

/** Glass top bar of every back-office page: date/greeting or breadcrumb, actions, avatar. */
@Component({
  selector: 'app-bo-topbar',
  standalone: true,
  templateUrl: './bo-topbar.component.html',
  styleUrl: './bo-topbar.component.scss'
})
export class BoTopbarComponent {
  readonly title = input.required<string>();
  readonly sub = input<string>();
  protected readonly user = inject(CurrentUser);
  protected readonly today = longFrDate();

  constructor() {
    this.user.load();
  }
}
