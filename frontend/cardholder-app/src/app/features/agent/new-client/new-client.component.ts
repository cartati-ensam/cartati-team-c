import { Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Observable, catchError, map, of, switchMap } from 'rxjs';
import { formatAmountMad, parseAmountToMinor } from '../../../core/format';
import { formatPhone } from '../../../core/models/auth.model';
import { Account, Card } from '../../../core/models/bank.model';
import { AgentApi, NewClientResult } from '../../../data/agent/agent.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';

type AccType = Account['type'];
interface Outcome { result: NewClientResult; account?: Account; card?: Card; problems: string[] }

/**
 * G-03 · Nouveau client — /agent/clients/nouveau. Wizard: identity → account → first card → summary.
 * Backend wins over the design: user-service generates the temporary password on POST /api/users,
 * so it is shown once AFTER creation (the design showed it at step 1).
 * Then: POST /api/cardholders, POST /api/issuer/accounts, POST /api/cards (masked card only), POST .../deposits.
 */
@Component({
  selector: 'app-new-client',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './new-client.component.html',
  styleUrl: './new-client.component.scss'
})
export class NewClientComponent {
  private readonly api = inject(AgentApi);
  protected readonly stepList = [
    { t: 'Identité', d: 'nom, téléphone, CIN' }, { t: 'Compte', d: 'courant ou prépayé' },
    { t: 'Première carte', d: 'produit et plafonds' }, { t: 'Récapitulatif', d: 'vérifier et créer' }
  ];
  protected readonly accTypes: { key: AccType; t: string; d: string; cls: string }[] = [
    { key: 'COURANT', t: 'Compte courant', d: 'Carte classique, liée au compte', cls: 'cv-classic' },
    { key: 'PREPAYE', t: 'Prépayé', d: 'Solde propre, pas de découvert', cls: 'cv-prepaid' }
  ];

  protected readonly step = signal(1);
  protected readonly tried = signal(false);
  protected readonly first = signal('');
  protected readonly last = signal('');
  protected readonly phone = signal('');
  protected readonly cin = signal('');
  protected readonly email = signal('');
  protected readonly acc = signal<AccType>('COURANT');
  protected readonly deposit = signal('');
  protected readonly daily = signal('5 000');
  protected readonly monthly = signal('20 000');
  protected readonly creating = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly outcome = signal<Outcome | null>(null);
  protected readonly copied = signal(false);
  protected readonly done = computed(() => this.outcome() !== null);

  protected readonly phoneDigits = computed(() => this.phone().replace(/\D/g, ''));
  protected readonly phoneOk = computed(() => /^0[5-7]\d{8}$/.test(this.phoneDigits()));
  protected readonly cinOk = computed(() => /^[A-Za-z]{1,2}\d{3,8}$/.test(this.cin().trim()));
  protected readonly emailOk = computed(() => !this.email().trim() || /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(this.email().trim()));
  protected readonly depositMinor = computed(() => this.deposit().trim() ? parseAmountToMinor(this.deposit()) : 0);
  protected readonly depositErr = computed(() => {
    const m = this.depositMinor();
    if (m === null) { return 'Montant invalide.'; }
    if (this.acc() === 'PREPAYE' && m > 500000) { return 'Un compte prépayé est plafonné à 5 000,00 MAD.'; }
    return null;
  });
  protected readonly dailyMinor = computed(() => Number(this.daily().replace(/\D/g, '')) * 100);
  protected readonly monthlyMinor = computed(() => Number(this.monthly().replace(/\D/g, '')) * 100);
  protected readonly limitErr = computed(() => {
    if (!this.dailyMinor() || !this.monthlyMinor()) { return 'Saisissez les deux plafonds.'; }
    return this.dailyMinor() > this.monthlyMinor() ? 'Le plafond journalier ne peut pas dépasser le plafond mensuel.' : null;
  });
  protected readonly cardTag = computed(() => this.acc() === 'PREPAYE' ? 'Prépayée' : 'Classique');

  protected markBg(n: number): string {
    if (n < this.step() || this.done()) { return '#15803D'; }
    return n === this.step() ? 'var(--a600)' : 'rgba(31,20,24,.1)';
  }

  protected next(): void {
    this.tried.set(true);
    const ok = this.step() === 1 ? !!this.first().trim() && !!this.last().trim() && this.phoneOk() && this.cinOk() && this.emailOk()
      : this.step() === 2 ? !this.depositErr()
      : this.step() === 3 ? !this.limitErr() : true;
    if (ok) {
      this.tried.set(false);
      this.step.update((s) => s + 1);
    }
  }

  protected back(): void {
    this.error.set(null);
    this.step.update((s) => Math.max(1, s - 1));
  }

  /** Client first (the only part that must succeed), then account → card → deposit; later failures are reported, not fatal. */
  protected create(): void {
    this.creating.set(true);
    this.error.set(null);
    const problems: string[] = [];
    const note = (what: string) => (e: unknown) => { problems.push(`${what} : ${errorMessage(e)}`); return of(undefined); };
    this.api.createClient({ firstName: this.first().trim(), lastName: this.last().trim(), phoneNumber: this.phoneDigits(), email: this.email().trim() || undefined,
      nationalId: this.cin().trim().toUpperCase(), openAccount: false, initialDepositMinor: 0 }).pipe(
      switchMap((result) => this.api.openAccount(result.holder, this.acc()).pipe(
        catchError(note('Compte non ouvert')),
        switchMap((account): Observable<Outcome> => {
          if (!account) {
            return of({ result, problems });
          }
          return this.api.issueCard({ holderId: result.holder.id, accountId: account.id, productType: this.acc() === 'PREPAYE' ? 'PREPAID' : 'CLASSIC',
            kycLevel: this.acc() === 'PREPAYE' ? 'VERIFIE' : undefined, // the national ID was checked in step 1
            dailyLimitMinor: this.dailyMinor(), monthlyLimitMinor: this.monthlyMinor() }).pipe(
            catchError(note('Carte non émise')),
            switchMap((card) => {
              const dep = this.depositMinor() ?? 0;
              const deposit$ = dep > 0 ? this.api.deposit(account, dep).pipe(catchError(note('Dépôt non effectué'))) : of(account);
              return deposit$.pipe(map((acc) => ({ result, account: acc ?? account, card: card ?? undefined, problems })));
            })
          );
        })
      ))
    ).subscribe({
      next: (o) => { this.creating.set(false); this.outcome.set(o); },
      error: (e) => { this.creating.set(false); this.error.set(errorMessage(e)); }
    });
  }

  protected copy(v: string): void {
    void navigator.clipboard?.writeText(v).catch(() => undefined);
    this.copied.set(true);
  }

  protected reset(): void {
    for (const s of [this.first, this.last, this.phone, this.cin, this.email, this.deposit]) { s.set(''); }
    this.daily.set('5 000');
    this.monthly.set('20 000');
    this.acc.set('COURANT');
    this.outcome.set(null);
    this.copied.set(false);
    this.step.set(1);
  }

  protected mad(m: number): string { return formatAmountMad(m); }
  protected fmtPhone(p: string): string { return formatPhone(p); }
}
