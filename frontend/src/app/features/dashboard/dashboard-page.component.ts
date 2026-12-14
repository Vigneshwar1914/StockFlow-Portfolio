import { MoneyAmountComponent } from '../../shared/money-amount.component';
import { humanizeStatus } from '../../shared/humanize-status';
import { formatAlertDetail, formatKpiMoney, formatMoney } from '../../shared/display-format';
import { AfterViewInit, Component, ElementRef, OnDestroy, OnInit, ViewChild, inject, signal } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { Chart, CategoryScale, LinearScale, BarElement, Tooltip, Legend, BarController } from 'chart.js';
import { Subject, catchError, of, takeUntil } from 'rxjs';
import { WarehouseApiService } from '../warehouses/warehouse-api.service';
import { DashboardApiService } from './dashboard-api.service';
import { AlertPage, DashboardSummary, DashboardWarehouseScope, dashboardWarehouseScope } from './dashboard.models';
import { AuthService } from '../../core/auth/auth.service';

Chart.register(CategoryScale, LinearScale, BarElement, Tooltip, Legend, BarController);

@Component({
  selector: 'app-dashboard-page',
  imports: [MoneyAmountComponent, DatePipe, DecimalPipe, RouterLink],
  templateUrl: './dashboard-page.component.html',
  styleUrl: './dashboard-page.component.scss',
})
export class DashboardPageComponent implements OnInit, AfterViewInit, OnDestroy {
  readonly humanizeStatus = humanizeStatus;
  private readonly cancelLoad = new Subject<void>();
  private readonly warehouses = inject(WarehouseApiService);
  readonly warehouseLabels = signal(new Map<string, string>());
  readonly labelsLoading = signal(false);
  private readonly api = inject(DashboardApiService);
  private readonly auth = inject(AuthService);
  private chartCanvas?: ElementRef<HTMLCanvasElement>;
  private chart?: Chart;
  private viewReady = false;

  @ViewChild('monthlyChart')
  set monthlyChart(canvas: ElementRef<HTMLCanvasElement> | undefined) {
    this.chartCanvas = canvas;
    if (!canvas) {
      this.chart?.destroy();
      this.chart = undefined;
      return;
    }
    if (this.viewReady) this.renderChart();
  }

  readonly data = signal<DashboardSummary | null>(null);
  readonly alerts = signal<AlertPage | null>(null);
  readonly alertsError = signal('');
  readonly alertsLoading = signal(true);
  readonly loading = signal(true);
  readonly error = signal('');
  readonly refreshing = signal(false);
  readonly access = signal<DashboardWarehouseScope>({ kind: 'none' });
  readonly selectedWarehouseId = signal('');
  get authorizedWarehouseIds(): string[] { const access = this.access(); return access.kind === 'warehouses' ? access.warehouseIds : []; }

  ngOnInit(): void {
    const access = dashboardWarehouseScope(this.auth.currentEmployee());
    this.access.set(access);
    if (access.kind === 'warehouses') this.loadWarehouseLabels();
    if (access.kind === 'organization') this.load();
    else if (access.kind === 'warehouses' && access.warehouseIds.length === 1) {
      this.selectedWarehouseId.set(access.warehouseIds[0]);
      this.load();
    } else this.loading.set(false);
  }
  loadWarehouseLabels(): void {
    const ids = new Set(this.authorizedWarehouseIds);
    if (!ids.size || this.labelsLoading()) return;
    this.labelsLoading.set(true);
    this.warehouses.listAll().pipe(catchError(() => of([]))).subscribe(rows => {
      this.warehouseLabels.set(new Map(rows.filter(row => ids.has(row.id))
        .map(row => [row.id, row.name + ' (' + row.warehouseCode + ')'])));
      this.labelsLoading.set(false);
    });
  }

  ngAfterViewInit(): void { this.viewReady = true; this.renderChart(); }
  ngOnDestroy(): void {
    this.cancelLoad.next();
    this.cancelLoad.complete();
    this.chart?.destroy();
  }

  load(): void {
    this.cancelLoad.next();
    const access = this.access();
    const warehouseId = access.kind === 'organization' ? undefined : this.selectedWarehouseId();
    if (access.kind === 'none' || (access.kind === 'warehouses' && !access.warehouseIds.includes(warehouseId ?? ''))) {
      this.loading.set(false);
      this.refreshing.set(false);
      this.data.set(null);
      this.alerts.set(null);
      return;
    }
    this.refreshing.set(true);
    this.error.set('');
    this.api.dashboard(warehouseId).pipe(takeUntil(this.cancelLoad), catchError((failure: unknown) => {
      this.error.set(failure instanceof Error ? 'Dashboard data is unavailable. Check the connection and try again.' : 'Dashboard data is unavailable. Check the connection and try again.');
      return of(null);
    })).subscribe((summary) => {
      this.data.set(summary);
      this.loading.set(false);
      this.refreshing.set(false);
      this.renderChart();
    });
    this.alertsLoading.set(true);
    this.alertsError.set('');
    this.api.alerts(0, 6, warehouseId).pipe(takeUntil(this.cancelLoad), catchError(() => {
      this.alertsError.set('Alerts are unavailable right now.');
      return of(null);
    })).subscribe((alerts) => {
      this.alerts.set(alerts);
      this.alertsLoading.set(false);
    });
  }

  selectWarehouse(warehouseId: string): void {
    const access = this.access();
    if (access.kind !== 'warehouses' || !access.warehouseIds.includes(warehouseId)) return;
    this.selectedWarehouseId.set(warehouseId);
    this.data.set(null);
    this.alerts.set(null);
    this.loading.set(true);
    this.load();
  }

  get hasFinancialAccess(): boolean {
    const summary = this.data();
    return !!summary && (summary.monthlyPurchases.length > 0 || summary.monthlySales.length > 0);
  }

  get hasFinancialActivity(): boolean {
    const summary = this.data();
    return !!summary && [...summary.monthlyPurchases, ...summary.monthlySales]
      .some((item) => { const total = Number(item.total ?? 0); return Number.isFinite(total) && total !== 0; });
  }

  readonly formatAlertDetail = formatAlertDetail;
  readonly kpiMoney = formatKpiMoney;
  readonly currency = formatMoney;

  private renderChart(): void {
    const summary = this.data();
    const canvas = this.chartCanvas?.nativeElement;
    if (!summary || !canvas || !this.viewReady) return;
    this.chart?.destroy();
    const months = [...new Set([...summary.monthlyPurchases, ...summary.monthlySales].map((row) => row.month))].sort();
    if (months.length === 0) return;
    const purchases = new Map(summary.monthlyPurchases.map((row) => [row.month, row.total == null || String(row.total).trim() === '' ? null : Number(row.total)]));
    const sales = new Map(summary.monthlySales.map((row) => [row.month, row.total == null || String(row.total).trim() === '' ? null : Number(row.total)]));
    this.chart = new Chart(canvas, {
      type: 'bar',
      data: {
        labels: months,
        datasets: [
          { label: 'Purchases', data: months.map((month) => purchases.get(month) ?? null), backgroundColor: '#16423C', borderRadius: 2, maxBarThickness: 24 },
          { label: 'Sales', data: months.map((month) => sales.get(month) ?? null), backgroundColor: '#A44A28', borderRadius: 2, maxBarThickness: 24 },
        ],
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        interaction: { mode: 'index', intersect: false },
        plugins: { legend: { position: 'bottom', labels: { usePointStyle: true, pointStyle: 'rectRounded', boxWidth: 8, color: '#52525B', font: { family: 'IBM Plex Sans', size: 11 } } }, tooltip: { callbacks: { label: (item) => `${item.dataset.label}: ${this.currency(String(item.raw))}` } } },
        scales: {
          x: { grid: { display: false }, ticks: { color: '#52525B', font: { family: 'IBM Plex Mono', size: 10 }, maxRotation: 0 } },
          y: { beginAtZero: true, grid: { color: '#E4E4E7' }, ticks: { color: '#52525B', font: { family: 'IBM Plex Mono', size: 10 }, callback: (value) => this.currency(String(value)) } },
        },
      },
    });
  }
}
