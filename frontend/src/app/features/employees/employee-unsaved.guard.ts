import { CanDeactivateFn } from '@angular/router';

export interface EmployeeUnsavedComponent {
  canDeactivate(): boolean | Promise<boolean>;
}

export const employeeUnsavedGuard: CanDeactivateFn<EmployeeUnsavedComponent> = component => component.canDeactivate();
