import { CanDeactivateFn } from '@angular/router';
import { CataloguePageComponent } from './catalogue-page.component';

export const catalogueUnsavedGuard: CanDeactivateFn<CataloguePageComponent> = (component) => component.canDeactivate();
