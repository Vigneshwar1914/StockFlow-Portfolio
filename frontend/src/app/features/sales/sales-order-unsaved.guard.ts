import { CanDeactivateFn } from '@angular/router';
export interface SalesOrderUnsaved {
  canDeactivate(): boolean | Promise<boolean>;
}
export const salesOrderUnsavedGuard: CanDeactivateFn<SalesOrderUnsaved> = (component) =>
  component.canDeactivate();
