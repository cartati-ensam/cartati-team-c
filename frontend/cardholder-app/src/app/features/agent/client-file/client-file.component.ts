import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { forkJoin, of, catchError } from 'rxjs';
import { formatAmount, formatAmountMad, formatDate, parseAmountToMinor } from '../../../core/format';
import { formatPhone, initials } from '../../../core/models/auth.model';
import { Account, CARD_STATUS_META, Card, CardLimits, PRODUCT_META, ProductType, effectiveStatus } from '../../../core/models/bank.model';
import { AgentApi, ClientFile } from '../../../data/agent/agent.api';
import { ClientApi } from '../../../data/client/client.api';
import { errorMessage } from '../../../data/missing-endpoint';
import { BoTopbarComponent } from '../../../shared/ui/bo-topbar/bo-topbar.component';
import { ToastService } from '../../../shared/ui/toast.service';
import { holderStatus } from '../holder-status';

type Modal = null | 'issue' | 'deposit' | 'block-client' | 'reset-ecode' | { card: Card } | { closing: Card };

/**
 * G-04 · Fiche client — /agent/clients/:id, with G-05 · Émettre une carte (modal).
 * Exists: GET /api/cardholders/{id} + /cards, POST /api/cards/{id}/block|unblock, GET /api/cards/{id}/limits,
 * POST /api/cards/{id}/close (CFL-123: close a prepaid card, its balance paid out in cash or to a current account).
 * GET /api/issuer/accounts?ownerUserId= (accounts of the client).
 * Missing: block client by an AGENT (USR-02 notes).
 */
@Component({
  selector: 'app-client-file',
  standalone: true,
  imports: [RouterLink, BoTopbarComponent],
  templateUrl: './client-file.component.html',
  styleUrl: './client-file.component.scss'
})
export class ClientFileComponent implements OnInit {
  readonly id = input.required<string>();
  private readonly api = inject(AgentApi);
  private readonly clientApi = inject(ClientApi);
  private readonly toast = inject(ToastService);

  protected readonly products: { key: ProductType; n: string; s: string; cls: string }[] = [
    { key: 'CLASSIC', n: 'Classique', s: 'liée au compte courant', cls: 'cv-classic' },
    { key: 'PREPAID', n: 'Prépayée', s: 'solde propre', cls: 'cv-prepaid' }
  ];
  protected readonly file = signal<ClientFile | null>(null);
  protected readonly limits = signal<Record<string, CardLimits | null>>({});
  protected readonly error = signal<string | null>(null);
  protected readonly modal = signal<Modal>(null);
  protected readonly modalError = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly issued = signal<Card | null>(null);
  protected readonly prod = signal<ProductType>('CLASSIC');
  protected readonly accId = signal('');
  protected readonly daily = signal('5 000');
  protected readonly monthly = signal('20 000');
  protected readonly amount = signal('');
  /** Closing a prepaid card: '' = cash at the counter, else the id of the current account that receives the balance. */
  protected readonly payoutTo = signal('');
  /** The accounts that can receive cash: a closed one cannot. */
  protected readonly openAccounts = computed(() => (this.file()?.accounts ?? []).filter((a) => a.status === 'OUVERT'));

  protected readonly st = computed(() => holderStatus(this.file()?.holder ?? { status: 'ACTIVE' }));
  protected readonly ini = computed(() => { const h = this.file()?.holder; return h ? initials(`${h.firstName} ${h.lastName}`) : ''; });
  protected readonly phone = computed(() => formatPhone(this.file()?.holder.phoneNumber ?? ''));
  protected readonly eligible = computed(() => (this.file()?.accounts ?? []).filter((a) => a.status === 'OUVERT' && a.type === (this.prod() === 'PREPAID' ? 'PREPAYE' : 'COURANT')));
  protected readonly amountMinor = computed(() => parseAmountToMinor(this.amount()));
  protected readonly title = computed(() => {
    const m = this.modal();
    if (m === 'issue') { return this.issued() ? 'Carte émise' : 'Émettre une carte'; }
    if (m === 'deposit') { return 'Déposer de l’argent'; }
    if (m === 'block-client') { return 'Bloquer le client ?'; }
    if (m === 'reset-ecode') { return 'Réinitialiser l\'e-code ?'; }
    if (this.closingOf(m)) { return 'Clôturer la carte prépayée ?'; }
    return 'Bloquer la carte ?';
  });

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    this.api.clientFile(this.id()).subscribe({
      next: (f) => {
        this.file.set(f);
        const reqs = Object.fromEntries(f.cards.filter((c) => c.productType !== 'VIRTUAL').map((c) => [c.id, this.clientApi.limits(c.id).pipe(catchError(() => of(null)))]));
        if (Object.keys(reqs).length) {
          forkJoin(reqs).subscribe((l) => this.limits.set(l));
        }
      },
      error: (e) => this.error.set(e?.status === 404 ? 'Client introuvable.' : errorMessage(e))
    });
  }

  protected cardOf(m: Modal): Card | null {
    return m && typeof m === 'object' && 'card' in m ? m.card : null;
  }

  protected closingOf(m: Modal): Card | null {
    return m && typeof m === 'object' && 'closing' in m ? m.closing : null;
  }

  /** The holder's open current accounts: where the balance of a closed prepaid card can go. */
  protected readonly currentAccounts = computed(() => (this.file()?.accounts ?? []).filter((a) => a.type === 'COURANT' && a.status === 'OUVERT'));

  /** The prepaid account of a card, when the screen knows it, to show the amount refunded. */
  protected accountOf(c: Card): Account | undefined {
    return this.file()?.accounts.find((a) => a.id === c.accountId);
  }

  /** "•••• 1597": the physical cards that pay from this account; '' when there is none. */
  protected cardsOn(a: Account): string {
    return (this.file()?.cards ?? []).filter((c) => c.accountId === a.id && c.productType !== 'VIRTUAL')
      .map((c) => `•••• ${c.maskedPan.slice(-4)}`).join(', ');
  }

  protected canClose(c: Card): boolean {
    return c.productType === 'PREPAID' && c.status !== 'CLOSED';
  }

  protected openClosing(c: Card): void {
    this.modalError.set(null);
    this.payoutTo.set(this.currentAccounts()[0]?.id ?? '');
    this.modal.set({ closing: c });
  }

  /** CFL-123: the bank pays out the balance first, then the card is closed. Refused: the card stays as it is. */
  protected closePrepaid(c: Card): void {
    this.busy.set(true);
    this.modalError.set(null);
    this.api.closePrepaidCard(c.id, this.payoutTo() || undefined).subscribe({
      next: (r) => {
        this.busy.set(false);
        this.modal.set(null);
        const how = r.payout === 'TRANSFER' ? 'virés sur le compte courant' : 'remis en espèces';
        this.toast.show(`Carte clôturée · ${formatAmountMad(r.paidOutMinor)} ${how}`);
        this.load();   // the card, its virtual cards and both accounts changed
      },
      error: (e) => { this.busy.set(false); this.modalError.set(errorMessage(e)); }
    });
  }

  protected openIssue(): void {
    this.issued.set(null);
    this.modalError.set(null);
    this.pickProduct('CLASSIC');
    this.modal.set('issue');
  }

  protected pickProduct(p: ProductType): void {
    this.prod.set(p);
    this.accId.set(this.eligible()[0]?.id ?? '');
  }

  protected openDeposit(): void {
    this.modalError.set(null);
    this.amount.set('');
    // the account of a card first: money put on an account without a card cannot be spent
    const open = this.openAccounts();
    this.accId.set((open.find((a) => this.cardsOn(a)) ?? open[0])?.id ?? '');
    this.modal.set('deposit');
  }

  protected close(): void {
    if (!this.busy()) {
      this.modal.set(null);
    }
  }

  protected openAccount(type: Account['type'] = 'COURANT'): void {
    const f = this.file();
    if (!f) { return; }
    this.busy.set(true);
    this.api.openAccount(f.holder, type).subscribe({
      next: (a) => {
        this.busy.set(false);
        this.file.set({ ...f, accounts: [...f.accounts, a] });
        this.accId.set(a.id);
        this.toast.show(type === 'PREPAYE' ? 'Compte prépayé ouvert' : 'Compte courant ouvert');
      },
      error: (e) => { this.busy.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  protected issue(): void {
    const f = this.file();
    const d = Number(this.daily().replace(/\D/g, '')) * 100;
    const m = Number(this.monthly().replace(/\D/g, '')) * 100;
    if (!f || !this.accId()) { return; }
    this.busy.set(true);
    this.modalError.set(null);
    // An agent always has the national ID card in hand (G-03 asks for it): a prepaid card is issued as VERIFIED.
    this.api.issueCard({ holderId: f.holder.id, accountId: this.accId(), productType: this.prod(),
      kycLevel: this.prod() === 'PREPAID' ? 'VERIFIE' : undefined, dailyLimitMinor: d, monthlyLimitMinor: m }).subscribe({
      next: (c) => {
        this.busy.set(false);
        this.issued.set(c);
        this.file.set({ ...f, cards: [...f.cards, c] });
        this.limits.update((l) => ({ ...l, [c.id]: { dailyLimitMinor: d, monthlyLimitMinor: m } }));
      },
      error: (e) => { this.busy.set(false); this.modalError.set(errorMessage(e)); }
    });
  }

  protected doDeposit(): void {
    const f = this.file();
    const amt = this.amountMinor();
    const account = f?.accounts.find((a) => a.id === this.accId());
    if (!f || !amt || !account) { return; }
    this.busy.set(true);
    this.modalError.set(null);
    this.api.deposit(account, amt).subscribe({
      next: (a) => {
        this.busy.set(false);
        this.modal.set(null);
        this.file.set({ ...f, accounts: f.accounts.map((x) => (x.id === a.id ? a : x)) });
        this.toast.show(`Dépôt de ${formatAmountMad(amt)} enregistré`);
      },
      error: (e) => { this.busy.set(false); this.modalError.set(errorMessage(e)); }
    });
  }

  protected block(c: Card): void {
    this.busy.set(true);
    this.modalError.set(null);
    this.api.blockCard(c.id).subscribe({
      next: (u) => { this.busy.set(false); this.modal.set(null); this.patch(u); this.toast.show('Carte bloquée'); },
      error: (e) => { this.busy.set(false); this.modalError.set(errorMessage(e)); }
    });
  }

  protected unblock(c: Card): void {
    this.busy.set(true);
    this.api.unblockCard(c.id).subscribe({
      next: (u) => { this.busy.set(false); this.patch(u); this.toast.show('Carte débloquée'); },
      error: (e) => { this.busy.set(false); this.toast.show(errorMessage(e), 'err'); }
    });
  }

  /** CFL-167: the client forgot his e-code or locked it; he chooses a new one in his app. */
  protected resetEcode(): void {
    const f = this.file();
    if (!f) { return; }
    this.busy.set(true);
    this.modalError.set(null);
    this.api.resetEcode(f.holder.id).subscribe({
      next: () => { this.busy.set(false); this.modal.set(null); this.toast.show('E-code réinitialisé : le client en choisira un nouveau'); },
      error: (e) => { this.busy.set(false); this.modalError.set(errorMessage(e)); }
    });
  }

  protected blockClient(): void {
    const f = this.file();
    if (!f) { return; }
    this.busy.set(true);
    this.modalError.set(null);
    this.api.blockClient(f.holder.userId).subscribe({
      next: () => {
        this.busy.set(false);
        this.modal.set(null);
        this.file.set({ ...f, holder: { ...f.holder, status: 'BLOCKED' } });
        this.toast.show('Client bloqué');
      },
      error: (e) => {
        this.busy.set(false);
        this.modalError.set(e?.status === 403 ? 'Refusé : aujourd’hui seul un administrateur peut bloquer un utilisateur (user-service).' : errorMessage(e));
      }
    });
  }

  private patch(c: Card): void {
    const f = this.file();
    if (f) {
      this.file.set({ ...f, cards: f.cards.map((x) => (x.id === c.id ? c : x)) });
    }
  }

  protected effective(c: Card) { return effectiveStatus(c); }
  protected cardMeta(c: Card) { return CARD_STATUS_META[effectiveStatus(c)]; }
  protected prodCls(p: ProductType): string { return PRODUCT_META[p].cls; }
  protected prodLabel(p: ProductType): string { return PRODUCT_META[p].label; }
  protected face(m: string): string { return m.replace(/\*/g, '•').replace(/(.{4})(?=.)/g, '$1 '); }
  protected exp(c: Card): string { return `${c.expiryMonth.toString().padStart(2, '0')}/${(c.expiryYear % 100).toString().padStart(2, '0')}`; }
  protected accLabel(c: Card): string {
    const a = this.file()?.accounts.find((x) => x.id === c.accountId);
    return a ? (a.type === 'PREPAYE' ? 'Prépayé' : 'Courant') : c.productType === 'PREPAID' ? 'Prépayé' : 'Courant';
  }
  protected dailyOf(c: Card): string {
    if (c.status === 'OPPOSED' || c.status === 'CLOSED') { return '—'; }
    if (c.productType === 'VIRTUAL') { return c.maxAmountMinor ? `${formatAmount(c.maxAmountMinor).replace(/,00$/, '')} MAD` : '—'; }
    const l = this.limits()[c.id];
    return l ? `${formatAmount(l.dailyLimitMinor).replace(/,00$/, '')} MAD` : '…';
  }
  protected units(m: number): string { return formatAmount(m); }
  protected mad(m: number): string { return formatAmountMad(m); }
  protected day(iso: string): string { return formatDate(iso, 'day'); }
}
