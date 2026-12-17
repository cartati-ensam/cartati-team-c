import { Injectable, signal } from '@angular/core';

export interface Toast { id: number; text: string; kind: 'ok' | 'err' | 'info' }

@Injectable({ providedIn: 'root' })
export class ToastService {
  readonly toasts = signal<Toast[]>([]);
  private next = 1;

  show(text: string, kind: Toast['kind'] = 'ok', ms = 3200): void {
    const id = this.next++;
    this.toasts.update((list) => [...list, { id, text, kind }]);
    setTimeout(() => this.toasts.update((list) => list.filter((t) => t.id !== id)), ms);
  }
}
