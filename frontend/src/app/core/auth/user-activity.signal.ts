import { DOCUMENT } from '@angular/common';
import { Inject, Injectable } from '@angular/core';

const RECENT_ACTIVITY_WINDOW_MS = 60_000;

@Injectable({ providedIn: 'root' })
export class UserActivitySignal {
  private lastInteractionAt = 0;

  constructor(@Inject(DOCUMENT) document: Document) {
    const recordInteraction = () => { this.lastInteractionAt = Date.now(); };
    document.addEventListener('pointerdown', recordInteraction, { passive: true });
    document.addEventListener('keydown', recordInteraction);
    document.addEventListener('touchstart', recordInteraction, { passive: true });
    document.addEventListener('scroll', recordInteraction, { passive: true });
  }

  isRecent(): boolean {
    return this.lastInteractionAt > 0 && Date.now() - this.lastInteractionAt <= RECENT_ACTIVITY_WINDOW_MS;
  }
}
