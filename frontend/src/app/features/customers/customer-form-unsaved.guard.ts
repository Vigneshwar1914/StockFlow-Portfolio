import { CanDeactivateFn } from '@angular/router';
import { CustomerFormComponent } from './customer-form.component';
export const customerFormUnsavedGuard: CanDeactivateFn<CustomerFormComponent> = (component) =>
  component.canDeactivate();
