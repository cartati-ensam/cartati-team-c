import { Pipe, PipeTransform } from '@angular/core';
import { Card } from '../../core/models/bank.model';

/** Router link to the card (C-03) that carries this masked PAN, or /cartes if it is not one of the holder's cards. */
@Pipe({ name: 'cardDetailLink', standalone: true })
export class CardDetailLinkPipe implements PipeTransform {
  transform(maskedPan: string, cards: Card[] | null): string[] {
    const card = cards?.find((c) => c.maskedPan === maskedPan);
    return card ? ['/cartes', card.id] : ['/cartes'];
  }
}
