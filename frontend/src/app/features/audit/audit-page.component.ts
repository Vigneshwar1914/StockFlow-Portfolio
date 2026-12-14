import { DatePipe } from '@angular/common';
import { Component, DestroyRef, HostListener, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { catchError, of, Subscription } from 'rxjs';
import { AuditApiService, AuditPage } from './audit-api.service';
import { EmployeeApiService, EmployeeRecord } from '../employees/employee-api.service';
import { resolveEntities } from '../../shared/entity-resolution';

@Component({ selector: 'app-audit-page', imports: [FormsModule, DatePipe], templateUrl: './audit-page.component.html', styleUrl: './audit-page.component.scss' })
export class AuditPageComponent {
  private readonly api = inject(AuditApiService);
  private readonly employees = inject(EmployeeApiService);
  readonly action = signal(''); readonly resourceType = signal(''); readonly actorId = signal(''); readonly from = signal(''); readonly to = signal('');
  readonly actorNames = signal<Record<string, string>>({});
  readonly actorSearch = signal(''); readonly actorOptions = signal<EmployeeRecord[]>([]); readonly actorLoading = signal(false); readonly actorSearchError = signal(''); readonly actorPage = signal(0); readonly actorTotal = signal(0); readonly actorLoadedCount = signal(0);
  readonly actionChoices=computed(()=>[...new Set(this.data()?.content.map(event=>event.action))].sort());
  readonly resourceChoices=computed(()=>[...new Set(this.data()?.content.map(event=>event.resourceType))].sort());
  readonly actors = computed(() => [...new Set((this.data()?.content ?? []).map(event => event.actorId).filter((id): id is string => !!id))]);
  readonly data = signal<AuditPage | null>(null); readonly selectedId = signal(''); readonly busy = signal(false); readonly error = signal(''); readonly pageSize = 25;
  private actorSearchTimer: ReturnType<typeof setTimeout> | undefined; private actorSearchVersion = 0; private actorResolutionVersion = 0; private actorResolutionSubscription?: Subscription;
  private readonly destroyRef = inject(DestroyRef);
  private drawerTrigger: HTMLElement | null = null;
  readonly copyNotice = signal('');
  selectedEvent() { return this.data()?.content.find(event => event.id === this.selectedId()) ?? null; }
  constructor() { this.load(); }
  load(page = 0): void {
    if(this.actorSearch().trim() && !this.actorId()){this.error.set('Choose a matching employee or clear the actor field.');return;}
    if (this.busy() || (this.from() && this.to() && this.from() > this.to())) { if (this.from() && this.to() && this.from() > this.to()) this.error.set('Start date must be on or before end date.'); return; }
    this.busy.set(true); this.error.set(''); this.selectedId.set('');
    this.api.list({ action: this.action(), resourceType: this.resourceType(), actorId: this.actorId(), from: this.from(), to: this.to(), page, size: this.pageSize })
      .pipe(catchError(() => { this.error.set('Audit history could not be loaded. Check your filters or access, then retry.'); return of(null); }))
      .subscribe(value => { this.busy.set(false); if (value) { this.data.set(value); this.resolveActors(value); } });
  }
  clear(): void { this.action.set(''); this.resourceType.set(''); this.actorId.set(''); this.actorSearch.set(''); this.actorOptions.set([]); this.actorSearchError.set(''); if(this.actorSearchTimer)clearTimeout(this.actorSearchTimer); this.actorSearchVersion++;this.actorLoading.set(false);this.actorTotal.set(0);this.actorLoadedCount.set(0);this.actorSearchError.set('');this.load(); }
  openDetails(id: string, trigger: HTMLElement): void { this.drawerTrigger = trigger; this.selectedId.set(id); this.copyNotice.set(''); }
  closeDetails(): void { this.selectedId.set(''); this.copyNotice.set(''); this.drawerTrigger?.focus(); this.drawerTrigger = null; }
  @HostListener('document:keydown.escape') closeOnEscape(): void { if (this.selectedId()) this.closeDetails(); }
  async copy(value: string | null): Promise<void> {
    if (!value) return;
    try { await navigator.clipboard.writeText(value); this.copyNotice.set('Copied to clipboard.'); }
    catch { this.copyNotice.set('Clipboard access is unavailable. Select and copy the value.'); }
  }
  actorLabel(actorId: string | null): string {
    if (!actorId) return 'System / unavailable';
    return this.actorNames()[actorId] ?? `Employee ${actorId.slice(0, 8)}`;
  }
  outcome(value:string|null):string { return value && /^[A-Z_]+$/.test(value)?this.humanize(value):value||'Not recorded'; }
  humanize(value: string): string {
    const known: Record<string, string> = { LOGIN_SUCCESS: 'Login successful', LOGIN_FAILURE: 'Login failed', REFRESH_SUCCESS: 'Session refreshed', REFRESH_FAILURE: 'Session refresh failed' };
    return known[value] ?? value.toLocaleLowerCase().replaceAll(':', ' \u00b7 ').replaceAll('_', ' ').replace(/\b\w/g, letter => letter.toLocaleUpperCase());
  }
  readonly actorChoices = computed(()=>[...new Set([...this.actors(), ...this.actorOptions().map(employee=>employee.id)])]);
  actorOptionLabel(id:string):string { const employee=this.actorOptions().find(option=>option.id===id); return this.actorLabel(id)+' · '+(employee?.employeeCode??id.slice(0,8)); }
  chooseActor(value:string):void {
    const match=this.actorChoices().find(id=>this.actorOptionLabel(id)===value);
    this.actorId.set(match??'');
    if(match)this.actorSearch.set(value);
    else this.searchActors(value);
  }
  searchActors(value: string): void {
    this.actorSearch.set(value);
    if (this.actorSearchTimer) clearTimeout(this.actorSearchTimer);
    this.actorSearchVersion++;
    this.actorLoading.set(true);
    this.actorPage.set(0); this.actorTotal.set(0); this.actorLoadedCount.set(0); this.actorSearchError.set('');
    this.actorSearchTimer = setTimeout(() => this.loadActorOptions(), 250);
  }
  loadActorOptions(page = 0, append = false): void {
    const version = ++this.actorSearchVersion;
    this.actorLoading.set(true); this.actorSearchError.set('');
    this.employees.list({ search: this.actorSearch().trim() || undefined, page, size: 25 }).subscribe({
      next: (result) => {
        if (version !== this.actorSearchVersion) return;
        const selected = this.actorOptions().find(employee => employee.id === this.actorId());
        const options = append ? [...this.actorOptions(), ...result.items] : [...result.items];
        if (selected && !options.some(employee => employee.id === selected.id)) options.push(selected);
        this.actorOptions.set([...new Map(options.map(employee => [employee.id, employee])).values()]);
        const names = { ...this.actorNames() };
        for (const employee of result.items) names[employee.id] = [employee.firstName, employee.lastName].filter(Boolean).join(' ') || employee.employeeCode;
        this.actorNames.set(names); this.actorPage.set(page); this.actorTotal.set(result.total); this.actorLoadedCount.set(append ? this.actorLoadedCount() + result.items.length : result.items.length); this.actorLoading.set(false);
      },
      error: () => { if (version === this.actorSearchVersion) { this.actorLoading.set(false); this.actorSearchError.set('Employee choices could not be loaded. Actors on this page remain available.'); } },
    });
  }
  private resolveActors(page: AuditPage): void {
    this.actorResolutionSubscription?.unsubscribe();
    const version = ++this.actorResolutionVersion;
    const ids = [...new Set(page.content.map(event => event.actorId ?? '').filter(Boolean))];
    this.actorNames.set({});
    if (!ids.length) return;
    this.actorResolutionSubscription = resolveEntities(ids, id => this.employees.get(id), (employee: EmployeeRecord) => employee.id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: result => {
          if (version !== this.actorResolutionVersion || !result.entity) return;
          const employee = result.entity;
          this.actorNames.update(current => ({
            ...current,
            [result.id]: [employee.firstName, employee.lastName].filter(Boolean).join(' ') || employee.employeeCode,
          }));
        },
      });
  }
}
