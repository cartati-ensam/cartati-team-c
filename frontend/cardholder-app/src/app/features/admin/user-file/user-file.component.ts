import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Observable } from 'rxjs';
import { AuthService } from '../../../core/auth/auth.service';
import { formatDate } from '../../../core/format';
import { USER_STATUS_META, UserProfile, displayStatus, formatPhone, fullName, initials } from '../../../core/models/auth.model';
import { AdminApi, CreatedUser } from '../../../data/admin/admin.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';
import { ToastService } from '../../../shared/ui/toast.service';

type Action = 'unlock' | 'block' | 'unblock' | 'reset';

const DIALOGS: Record<Action, { title: string; cta: string; btn: string; icon: string }> = {
  unlock: { title: 'Déverrouiller ce compte ?', cta: 'Déverrouiller', btn: 'btn-bank', icon: 'M7 11V7a5 5 0 0 1 9.9-1M5 11h14v10H5z' },
  block: { title: 'Bloquer cet utilisateur ?', cta: 'Bloquer', btn: 'btn-danger', icon: 'M5.6 18.4L18.4 5.6M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z' },
  unblock: { title: 'Débloquer cet utilisateur ?', cta: 'Débloquer', btn: 'btn-bank', icon: 'M7 11V7a5 5 0 0 1 9.9-1M5 11h14v10H5z' },
  reset: { title: 'Réinitialiser le mot de passe ?', cta: 'Réinitialiser', btn: 'btn-bank', icon: 'M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5' }
};

/**
 * D-03 · Fiche utilisateur — /admin/utilisateurs/:id. Every action opens a confirmation dialog.
 * user-service: GET /api/users/{id}, PATCH /block (exist); unblock/unlock USR-02, reset-password USR-03 (missing).
 */
@Component({
  selector: 'app-user-file',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './user-file.component.html',
  styleUrl: './user-file.component.scss'
})
export class UserFileComponent implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(AdminApi);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);

  protected readonly user = signal<UserProfile | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly dialog = signal<Action | null>(null);
  protected readonly dialogError = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly temp = signal<string | null>(null);

  protected readonly name = computed(() => { const u = this.user(); return u ? fullName(u) : ''; });
  protected readonly ini = computed(() => initials(this.name()));
  protected readonly phone = computed(() => formatPhone(this.user()?.phoneNumber ?? ''));
  protected readonly status = computed(() => { const u = this.user(); return u ? displayStatus(u) : 'ACTIF'; });
  protected readonly meta = computed(() => USER_STATUS_META[this.status()]);
  protected readonly self = computed(() => this.user()?.id === this.auth.session()?.userId);
  protected readonly dlg = computed(() => DIALOGS[this.dialog() ?? 'unlock']);

  ngOnInit(): void {
    this.api.user(this.id()).subscribe({ next: (u) => this.user.set(u), error: (e) => this.error.set(e?.status === 404 ? 'Utilisateur introuvable.' : errorMessage(e)) });
  }

  protected text(a: Action): string {
    const first = this.user()?.firstName ?? 'L’utilisateur';
    if (this.temp()) {
      return `Transmettez-le en main propre. ${first} devra le changer à sa prochaine connexion.`;
    }
    switch (a) {
      case 'unlock': return `${first} pourra de nouveau se connecter. Son compteur de tentatives échouées repart à zéro.`;
      case 'block': return `${first} ne pourra plus se connecter tant que vous ne l’aurez pas débloqué. Ses cartes ne sont pas affectées.`;
      case 'unblock': return `${first} pourra de nouveau se connecter.`;
      default: return `Un mot de passe provisoire est généré. ${first} devra le changer à sa prochaine connexion.`;
    }
  }

  protected ask(a: Action): void {
    this.dialogError.set(null);
    this.temp.set(null);
    this.dialog.set(a);
  }

  protected close(force = false): void {
    if (!this.busy() || force) {
      this.dialog.set(null);
      this.temp.set(null);
    }
  }

  protected confirm(a: Action): void {
    const id = this.id();
    this.busy.set(true);
    this.dialogError.set(null);
    if (a === 'reset') {
      this.api.resetPassword(id).subscribe({
        next: (c: CreatedUser) => { this.busy.set(false); this.user.set(c.user); this.temp.set(c.temporaryPassword); },
        error: (e) => { this.busy.set(false); this.dialogError.set(errorMessage(e)); }
      });
      return;
    }
    const call: Observable<UserProfile> = a === 'block' ? this.api.block(id) : this.api.unblock(id);
    call.subscribe({
      next: (u) => {
        this.busy.set(false);
        this.user.set(u);
        this.dialog.set(null);
        this.toast.show(a === 'block' ? 'Utilisateur bloqué' : a === 'unlock' ? 'Compte déverrouillé' : 'Utilisateur débloqué');
      },
      error: (e) => { this.busy.set(false); this.dialogError.set(errorMessage(e)); }
    });
  }

  protected day(iso: string): string { return formatDate(iso, 'day'); }
  protected full(iso: string): string { return formatDate(iso); }
}
