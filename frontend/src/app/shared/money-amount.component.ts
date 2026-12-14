import { Component, input } from '@angular/core';

@Component({
  selector: 'app-money-amount',
  template: `
    @if (text().startsWith('INR ')) {
      <span class="currency-code">INR</span><span>{{ text().slice(3) }}</span>
    } @else {
      <ng-container>{{ text() }}</ng-container>
    }
  `,
  styles: `
    :host { font-variant-numeric: tabular-nums; }
    .currency-code {
      color: var(--sf-muted);
      font: 500 max(10px, 0.8em)/1 var(--sf-interface);
      letter-spacing: 0.025em;
    }
  `,
})
export class MoneyAmountComponent {
  readonly text = input.required<string>();
}
