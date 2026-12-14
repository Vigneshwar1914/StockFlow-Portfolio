import { Component, EventEmitter, Input, Output, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ContextReturnService } from './context-return.service';

@Component({
  selector: 'app-context-back-button',
  standalone: true,
  imports: [RouterLink],
  template: `@if (context.link; as link) {
    <a class="context-back-button" [routerLink]="link.path" [queryParams]="context.queryParams">Back to {{ label || link.label }}</a>
  } @else if (label) {
    <button class="context-back-button" type="button" (click)="activated.emit()">Back to {{ label }}</button>
  }`,
  styleUrl: './context-back-button.component.scss',
})
export class ContextBackButtonComponent {
  readonly context = inject(ContextReturnService);
  @Input() label = '';
  @Output() readonly activated = new EventEmitter<void>();
}
