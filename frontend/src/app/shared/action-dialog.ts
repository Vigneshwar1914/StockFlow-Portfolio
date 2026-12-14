import { humanizeStatus } from './humanize-status';
import { Component, Injectable, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { DIALOG_DATA, Dialog, DialogRef } from '@angular/cdk/dialog';
import { firstValueFrom } from 'rxjs';

export interface ActionField {
  key: string;
  label: string;
  type?: 'password' | 'quantity' | 'select';
  options?: readonly string[];
  hint?: string;
  optional?: boolean;
}
interface ActionOptions {
  title: string;
  action: string;
  description?: string;
  fields?: ActionField[];
  validate?: (values: Record<string,string>) => string;
}

@Component({
  imports: [FormsModule],
  template: `
    <form (ngSubmit)="submit()" novalidate>
      <h2>{{options.title}}</h2>
      @if (options.description) { <p>{{options.description}}</p> }
      @for (field of options.fields; track field.key) {
        <label>{{field.label}}{{field.optional ? '' : ' *'}}
          @if (field.hint) { <small>{{field.hint}}</small> }
          @switch (field.type) {
            @case ('select') { <select [(ngModel)]="values[field.key]" [name]="field.key"><option value="">Choose a category</option>@for (choice of field.options; track choice) { <option [value]="choice">{{humanizeStatus(choice)}}</option> }</select> }
            @case ('quantity') { <input inputmode="decimal" [(ngModel)]="values[field.key]" [name]="field.key" placeholder="0"> }
            @case ('password') { <input type="password" autocomplete="current-password" [(ngModel)]="values[field.key]" [name]="field.key"> }
            @default { <textarea rows="2" maxlength="500" [(ngModel)]="values[field.key]" [name]="field.key"></textarea> }
          }
        </label>
      }
      @if (error()) { <p role="alert">{{error()}}</p> }
      <footer><button type="button" (click)="ref.close()">Cancel</button><button type="submit">{{options.action}}</button></footer>
    </form>`,
  styles: `:host{display:block;background:var(--sf-paper);border-radius:12px;color:var(--sf-ink);max-height:85dvh;overflow:auto}form{padding:clamp(16px,4vw,28px)}h2{margin:0}label{display:grid;gap:6px;margin-block:16px;font-weight:600}small,p{color:var(--sf-muted);font-weight:400}input,select,textarea{box-sizing:border-box;width:100%;padding:10px;border:1px solid var(--sf-hairline);border-radius:6px;font:inherit}footer{display:flex;justify-content:flex-end;gap:8px;flex-wrap:wrap}button{cursor:pointer;border-radius:6px;border:1px solid var(--sf-hairline);background:white;padding:10px 16px;color:var(--sf-pine);font:inherit}button[type=submit]{background:var(--sf-pine);color:white}p[role=alert]{color:var(--sf-crit)}`
})
export class ActionDialogComponent {
  readonly humanizeStatus = humanizeStatus;
  readonly options = inject<ActionOptions>(DIALOG_DATA);
  readonly ref = inject(DialogRef<Record<string,string>>);
  readonly values: Record<string,string> = {};
  readonly error = signal('');
  submit() {
    const missing = this.options.fields?.find(field => !field.optional && !this.values[field.key]?.trim());
    const error = missing ? `Complete the required field: ${missing.label}.` : this.options.validate?.(this.values);
    if (error) this.error.set(error);
    else this.ref.close(this.values);
  }
}

@Injectable({providedIn: 'root'})
export class ActionDialogs {
  private readonly dialog = inject(Dialog);
  open(options: ActionOptions) {
    return firstValueFrom(this.dialog.open<Record<string,string>>(ActionDialogComponent, {
      data: options, ariaLabel: options.title, width: '32rem', maxWidth: 'calc(100vw - 24px)'
    }).closed);
  }
  async discard(title: string) {
    return !!await this.open({title, action:'Discard changes'});
  }
}
