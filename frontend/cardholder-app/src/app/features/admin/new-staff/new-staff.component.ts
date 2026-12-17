import { Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AdminApi, CreatedUser } from '../../../data/admin/admin.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';

/** D-02 · Créer un agent ou un admin — /admin/utilisateurs/nouveau. user-service: POST /api/users (exists). */
@Component({
  selector: 'app-new-staff',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './new-staff.component.html',
  styleUrl: './new-staff.component.scss'
})
export class NewStaffComponent {
  private readonly api = inject(AdminApi);
  protected readonly role = signal<'AGENT' | 'ADMIN'>('AGENT');
  protected readonly first = signal('');
  protected readonly last = signal('');
  protected readonly phone = signal('');
  protected readonly cin = signal('');
  protected readonly email = signal('');
  protected readonly tried = signal(false);
  protected readonly saving = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly created = signal<CreatedUser | null>(null);
  protected readonly copied = signal(false);
  protected readonly phoneOk = computed(() => /^0[5-7]\d{8}$/.test(this.phone().replace(/\D/g, '')));

  protected pick(r: 'AGENT' | 'ADMIN'): void {
    this.role.set(r);
  }

  protected create(e: Event): void {
    e.preventDefault();
    this.tried.set(true);
    if (!this.first().trim() || !this.last().trim() || !this.phoneOk() || !this.cin().trim() || this.saving()) {
      return;
    }
    this.saving.set(true);
    this.error.set(null);
    this.api.createStaff({ role: this.role(), firstName: this.first().trim(), lastName: this.last().trim(), phoneNumber: this.phone().replace(/\D/g, ''),
      nationalId: this.cin().trim(), email: this.email().trim() || undefined }).subscribe({
      next: (c) => { this.saving.set(false); this.created.set(c); },
      error: (err) => { this.saving.set(false); this.error.set(errorMessage(err)); }
    });
  }

  protected copy(v: string): void {
    void navigator.clipboard?.writeText(v).catch(() => undefined);
    this.copied.set(true);
  }

  protected reset(): void {
    for (const s of [this.first, this.last, this.phone, this.cin, this.email]) { s.set(''); }
    this.created.set(null);
    this.copied.set(false);
    this.tried.set(false);
  }
}
