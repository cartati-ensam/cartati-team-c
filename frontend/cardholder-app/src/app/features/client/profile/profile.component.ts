import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { environment } from '../../../../environments/environment';
import { AuthService } from '../../../core/auth/auth.service';
import { CurrentUser } from '../../../core/auth/current-user';
import { formatPhone } from '../../../core/models/auth.model';
import { errorMessage } from '../../../data/missing-endpoint';
import { ToastService } from '../../../shared/ui/toast.service';
import { PASSWORD_RULES } from '../../auth/first-login/first-login.component';
import { ClientStore } from '../client-store';

/** C-12 · Profil — /profil. Name, phone, change password (POST /api/auth/change-password, exists), sign out, version. */
@Component({
  selector: 'app-profile',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './profile.component.html',
  styleUrl: './profile.component.scss'
})
export class ProfileComponent implements OnInit {
  protected readonly auth = inject(AuthService);
  protected readonly user = inject(CurrentUser);
  protected readonly store = inject(ClientStore);
  private readonly toast = inject(ToastService);
  protected readonly version = environment.appVersion;
  protected readonly mocks = environment.useMocks;

  protected readonly help = signal(false);
  protected readonly pwOpen = signal(false);
  protected readonly cur = signal('');
  protected readonly pw = signal('');
  protected readonly confirm = signal('');
  protected readonly saving = signal(false);
  protected readonly pwError = signal<string | null>(null);
  protected readonly phone = computed(() => formatPhone(this.user.profile()?.phoneNumber ?? ''));
  protected readonly checks = computed(() => PASSWORD_RULES.map((r) => ({ label: r.label === 'Différent du provisoire' ? 'Différent de l’actuel' : r.label, ok: r.test(this.pw(), this.cur()) })));
  protected readonly mismatch = computed(() => this.confirm().length > 0 && this.confirm() !== this.pw());
  protected readonly pwValid = computed(() => !!this.cur() && this.checks().every((c) => c.ok) && this.confirm() === this.pw());

  ngOnInit(): void {
    this.user.load();
    this.store.ensure();
  }

  protected openPw(): void {
    this.cur.set('');
    this.pw.set('');
    this.confirm.set('');
    this.pwError.set(null);
    this.pwOpen.set(true);
  }

  protected closePw(): void {
    if (!this.saving()) {
      this.pwOpen.set(false);
    }
  }

  protected savePw(e: Event): void {
    e.preventDefault();
    if (!this.pwValid()) {
      return;
    }
    this.saving.set(true);
    this.auth.changePassword(this.cur(), this.pw()).subscribe({
      next: () => { this.saving.set(false); this.pwOpen.set(false); this.toast.show('Mot de passe modifié'); },
      error: (err) => { this.saving.set(false); this.pwError.set(errorMessage(err, 'Mot de passe actuel incorrect.')); }
    });
  }
}
