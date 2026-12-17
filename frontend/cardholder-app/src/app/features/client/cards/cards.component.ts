import { Component, OnInit, computed, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Card } from '../../../core/models/bank.model';
import { CardVisualComponent } from '../../../shared/ui/card-visual/card-visual.component';
import { ClientStore } from '../client-store';

interface Group { title: string; desc: string; cards: Card[]; wallet: boolean }

/** C-02 · Mes cartes — /cartes. Cards grouped by product as overlapping stacks, + new virtual card. */
@Component({
  selector: 'app-cards',
  standalone: true,
  imports: [RouterLink, CardVisualComponent],
  templateUrl: './cards.component.html',
  styleUrl: './cards.component.scss'
})
export class CardsComponent implements OnInit {
  protected readonly store = inject(ClientStore);
  protected readonly count = computed(() => this.store.visibleCards().length);

  protected readonly groups = computed<Group[]>(() => {
    const cards = this.store.visibleCards();
    const prepaid = cards.find((c) => c.productType === 'PREPAID');
    const all: Group[] = [
      { title: 'Classique', desc: 'liées au compte courant', cards: cards.filter((c) => c.productType === 'CLASSIC'), wallet: false },
      { title: 'Prépayée', desc: prepaid?.kycLevel === 'ANONYME' ? 'niveau anonyme' : 'niveau vérifié', cards: cards.filter((c) => c.productType === 'PREPAID'), wallet: false },
      { title: 'Virtuelles', desc: 'temporaires', cards: cards.filter((c) => c.productType === 'VIRTUAL'), wallet: false },
      { title: 'Portefeuille', desc: 'paiement par QR →', cards: this.store.walletCards(), wallet: true }
    ];
    return all.filter((g) => g.cards.length > 0);
  });

  ngOnInit(): void {
    this.store.ensure();
  }
}
