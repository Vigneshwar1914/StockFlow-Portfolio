import { CanDeactivateFn } from '@angular/router';
import { SettingsPageComponent } from './settings-page.component';

export const settingsUnsavedGuard: CanDeactivateFn<SettingsPageComponent> = component => component.canDeactivate();
