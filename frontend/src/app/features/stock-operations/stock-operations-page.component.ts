import { formatQuantity } from '../../shared/display-format';
import { humanizeStatus } from '../../shared/humanize-status';
import { ContextBackButtonComponent } from '../../layout/context-back-button.component';
import { ActionDialogs, ActionField } from '../../shared/action-dialog';
import { CommonModule } from '@angular/common';
import { ChangeDetectorRef, Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { isGlobalSuperAdmin, inventoryWarehouseIds } from '../../core/auth/auth.models';
import {
  InventoryApiService,
  Balance,
  Product,
  ProductWarehouseMapping,
} from '../inventory/inventory-api.service';
import { Warehouse, WarehouseApiService } from '../warehouses/warehouse-api.service';
import {
  AdjustmentCreate,
  Decision,
  OpeningStockCreate,
  StockRecord,
  isOpeningStock,
  StockAdjustment,
  StockOperationsApiService,
  StockPage,
  StockTransfer,
  TransferCreate,
  TransferPost,
} from './stock-operations-api.service';
import {
  subtractQuantity,
  addQuantity,
  compareQuantity,
  validQuantityPrecision,
  validStockAmount,
} from './stock-quantity';
import { EntityResolution, resolveEntities } from '../../shared/entity-resolution';
import { filterEligibleProducts } from './eligible-product-search';
import {
  finalize,
  switchMap,
  EMPTY,
  expand,
  reduce,
  from,
  mergeMap,
  Observable,
  Subscription,
  tap,
} from 'rxjs';

@Component({
  selector: 'app-stock-operations-page',
  standalone: true,
  imports: [ContextBackButtonComponent, CommonModule, ReactiveFormsModule, RouterLink],
  template: ` <main class="page">
    <header class="heading">
      <div>
        <p class="eyebrow">INVENTORY CONTROL</p>
        <h1>{{ title }}</h1>
        <p class="muted">{{ subtitle }}</p>
      </div>
      <button
        *ngIf="hasFailedProductLookups()"
        class="secondary"
        type="button"
        (click)="retryFailedProductLookups()"
      >
        Retry product lookup</button
      ><a
        *ngIf="
          isList &&
          (mode === 'transfers'
            ? canCreateTransfer()
            : recordKind() === 'adjustments'
              ? canCreateAdjustment()
              : canCreateOpening())
        "
        class="primary"
        [queryParams]="listContext"
        [routerLink]="
          mode === 'transfers'
            ? '/warehouse-transfers/new'
            : recordKind() === 'opening'
              ? '/stock-adjustments/opening/new'
              : '/stock-adjustments/new'
        "
        >{{
          mode === 'transfers'
            ? 'New transfer'
            : recordKind() === 'opening'
              ? 'New opening stock request'
              : 'New adjustment'
        }}</a
      ><app-context-back-button></app-context-back-button>
    </header>
    <p role="status" class="notice" *ngIf="notice()">{{ notice() }}</p>
    <p role="alert" class="error" *ngIf="error()">{{ error() }}</p>
    <section *ngIf="isList" class="panel filters">
      <label
        >Warehouse<select
          [value]="warehouseId()"
          #warehouseSelect
          (change)="selectWarehouse(warehouseSelect.value)"
        >
          <option value="">Select warehouse</option>
          <option *ngFor="let w of scopedWarehouses" [value]="w.id">
            {{ w.warehouseCode }} · {{ w.name }}
          </option>
        </select></label
      ><label
        >Status<select
          [value]="status()"
          #statusSelect
          (change)="status.set(statusSelect.value); loadList()"
        >
          <option value="">All statuses</option>
          <option *ngFor="let s of statusOptions()" [value]="s" [selected]="status() === s">{{ statusLabel(s) }}</option>
        </select></label
      ><button class="secondary" (click)="clearFilters()">Clear filters</button>
    </section>
    <section *ngIf="mode === 'transfers' && isList" class="panel">
      <p *ngIf="!warehouseId()" class="empty" role="status">
        Select an authorized warehouse to view transfers.
      </p>
      <p *ngIf="listLoading()" role="status">Loading transfers…</p>
      <ng-container *ngIf="transferPage() as p"
        ><div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Transfer</th>
                <th>Route</th>
                <th>Status</th>
                <th>Line progress</th>
              </tr>
            </thead>
            <tbody>
              <tr *ngFor="let t of p.content">
                <td>
                  <a [routerLink]="['/warehouse-transfers', t.id]" [queryParams]="listContext">{{
                    t.transferNumber
                  }}</a
                  ><small>{{ t.createdAt | date: 'medium' }}</small>
                </td>
                <td>
                  {{ warehouseName(t.sourceWarehouseId) }} →
                  {{ warehouseName(t.destinationWarehouseId) }}
                </td>
                <td>
                  <span class="badge" [attr.data-status]="t.status">{{
                    statusLabel(t.status)
                  }}</span>
                </td>
                <td>{{ t.lines.length }} product lines</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="empty" *ngIf="!p.content.length && !listLoading() && !error()">
          No transfers match this warehouse and status.
        </p>
        <footer>
          <button
            class="secondary"
            [disabled]="page() === 0"
            (click)="page.set(page() - 1); loadList()"
          >
            Previous</button
          ><span>Page {{ page() + 1 }} of {{ p.totalPages || 1 }}</span
          ><button
            class="secondary"
            [disabled]="page() + 1 >= p.totalPages"
            (click)="page.set(page() + 1); loadList()"
          >
            Next
          </button>
        </footer></ng-container
      >
    </section>
    <section *ngIf="mode === 'adjustments' && isList" class="panel tabs">
      <nav>
        <button
          [class.active]="recordKind() === 'adjustments'"
          (click)="recordKind.set('adjustments'); page.set(0); loadList()"
        >
          Adjustments</button
        ><button
          [class.active]="recordKind() === 'opening'"
          (click)="recordKind.set('opening'); page.set(0); loadList()"
        >
          Opening stock
        </button>
      </nav>
      <p *ngIf="!warehouseId()" class="empty" role="status">
        Select an authorized warehouse to view
        {{ recordKind() === 'opening' ? 'opening stock' : 'adjustments' }}.
      </p>
      <div class="table-wrap" *ngIf="warehouseId()">
        <table>
          <thead>
            <tr>
              <th>Record</th>
              <th>Product</th>
              <th>Status</th>
              <th>Quantity</th>
              <th>Reason</th>
            </tr>
          </thead>
          <tbody>
            <tr *ngFor="let a of adjustmentRows()">
              <td>
                <a
                  [routerLink]="[
                    recordKind() === 'opening'
                      ? '/stock-adjustments/opening'
                      : '/stock-adjustments',
                    a.id,
                  ]"
                  [queryParams]="listContext"
                  [title]="a.id"
                  >{{ businessReference(a.id) }}</a
                ><small>{{ a.createdAt | date: 'medium' }}</small>
              </td>
              <td>{{ productNameForMapping(a.mappingId) }}</td>
              <td>
                <span class="badge" [attr.data-status]="a.status">{{ statusLabel(a.status) }}</span>
              </td>
              <td>{{ recordQuantity(a) }} {{ unitForMapping(a.mappingId) }}</td>
              <td>{{ a.reason }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p
        class="empty"
        *ngIf="warehouseId() && !listLoading() && !error() && !adjustmentRows().length"
      >
        No {{ recordKind() === 'opening' ? 'opening stock records' : 'adjustments' }} match this
        warehouse and status.
      </p>
      <p *ngIf="listLoading()" role="status">
        Loading {{ recordKind() === 'opening' ? 'opening stock' : 'adjustments' }}…
      </p>
      <footer *ngIf="warehouseId() && adjustmentTotalPages() > 1">
        <button
          class="secondary"
          [disabled]="page() === 0 || listLoading()"
          (click)="page.set(page() - 1); loadList()"
        >
          Previous</button
        ><span
          >Page {{ page() + 1 }} of {{ adjustmentTotalPages() }} ·
          {{ adjustmentTotal() }} records</span
        ><button
          class="secondary"
          [disabled]="listLoading() || page() + 1 >= adjustmentTotalPages()"
          (click)="page.set(page() + 1); loadList()"
        >
          Next
        </button>
      </footer>
    </section>
    <section *ngIf="mode === 'transfer-create'" class="panel form-panel">
      <form [formGroup]="transferForm" (ngSubmit)="createTransfer()">
        <div class="grid">
          <label
            >Source warehouse<select formControlName="sourceWarehouseId" (change)="sourceChanged()">
              <option value="">Choose source</option>
              <option *ngFor="let w of sourceWarehouses" [value]="w.id">{{ w.name }}</option>
            </select></label
          ><label
            >Destination warehouse<select formControlName="destinationWarehouseId">
              <option value="">Choose destination</option>
              <option
                *ngFor="let w of destinationWarehouses"
                [value]="w.id"
                [disabled]="w.id === transferForm.value.sourceWarehouseId"
              >
                {{ w.name }}
              </option>
            </select></label
          >
        </div>
        <p class="hint">
          Creation requires inventory manager write scope at both warehouses. Destination receive
          authorization is checked independently when receiving.
        </p>
        <div formArrayName="lines">
          <article
            class="line"
            *ngFor="let group of lineForms.controls; let i = index"
            [formGroupName]="i"
          >
            <label
              >Product<select formControlName="productId">
                <option value="">Choose product</option>
                <option *ngFor="let p of sourceProducts" [value]="p.id">
                  {{ p.name }} · {{ p.baseUnitCode || 'unit' }}
                </option>
              </select></label
            >
            <div class="availability" *ngIf="balanceFor(group.value.productId) as b">
              Available {{ quantity(b.availableQuantity) }} · physical
              {{ quantity(b.physicalQuantity) }}
            </div>
            <label
              >{{ openingQuantityLabel()
              }}<input
                formControlName="quantity"
                inputmode="decimal"
                placeholder="0.000000" /></label
            ><button
              type="button"
              class="secondary"
              (click)="removeLine(i)"
              *ngIf="lineForms.length > 1"
            >
              Remove
            </button>
          </article>
        </div>
        <button type="button" class="secondary" (click)="addLine()">Add product</button
        ><label>Reason *<textarea formControlName="reason" rows="3"></textarea></label>
        <p class="hint">
          Availability is a current snapshot. Available stock is checked again on submission.
        </p>
        <footer>
          <a class="secondary" routerLink="/warehouse-transfers">Cancel</a
          ><button class="primary" [disabled]="busy()">
            {{ busy() ? 'Creating...' : 'Create transfer' }}
          </button>
        </footer>
      </form>
    </section>
    <section *ngIf="mode === 'adjustment-create'" class="panel form-panel">
      <form [formGroup]="adjustForm" (ngSubmit)="createAdjustment()">
        <div class="grid">
          <label
            >Warehouse *<select formControlName="warehouseId" (change)="loadMappings()">
              <option value="">Choose warehouse</option>
              <option *ngFor="let w of scopedWarehouses" [value]="w.id">
                {{ w.warehouseCode }} · {{ w.name }}
              </option>
            </select></label
          ><label
            >Product *<select formControlName="mappingId" (change)="loadBalance()">
              <option value="">Choose product</option>
              <option *ngFor="let m of mappings" [value]="m.id">
                {{ productName(m.productId) }}
              </option></select
            ><small class="error" *ngIf="attempted() && !selectedBalance"
              >Choose a product with an enabled balance.</small
            ></label
          >
        </div>
        <div class="snapshot" *ngIf="selectedBalance as b">
          Current balance · {{ productName(b.productId) }}: sellable
          {{ quantity(b.sellableQuantity) }}, damaged {{ quantity(b.damagedQuantity) }}, quarantined
          {{ quantity(b.quarantinedQuantity) }}<br />After approval · sellable
          {{ projected(b.sellableQuantity, adjustForm.value.sellableDelta) }}, damaged
          {{ projected(b.damagedQuantity, adjustForm.value.damagedDelta) }}, quarantined
          {{ projected(b.quarantinedQuantity, adjustForm.value.quarantinedDelta) }}
          {{ unitFor(b.productId) }}
        </div>
        <p class="hint">
          Enter a positive quantity to add stock or a negative quantity to remove stock. A net
          increase requires a unit cost. Stock posts after independent approval.
        </p>
        <div class="grid three">
          <label
            >Sellable quantity change<input
              formControlName="sellableDelta"
              inputmode="decimal" /></label
          ><label
            >Damaged quantity change<input
              formControlName="damagedDelta"
              inputmode="decimal" /></label
          ><label
            >Quarantined quantity change<input
              formControlName="quarantinedDelta"
              inputmode="decimal"
          /></label>
        </div>
        <label *ngIf="canManageCost && netIncrease()"
          >Unit cost for physical increase *<input
            formControlName="unitCost"
            inputmode="decimal"
          /><small class="error" *ngIf="attempted() && !validCost(adjustForm.value.unitCost)"
            >Enter a nonnegative unit cost.</small
          ></label
        ><label>Reason *<textarea formControlName="reason" rows="3"></textarea></label>
        <footer>
          <a class="secondary" routerLink="/stock-adjustments">Cancel</a
          ><button class="primary" [disabled]="busy()">
            {{ busy() ? 'Submitting...' : 'Submit for approval' }}
          </button>
        </footer>
      </form>
    </section>
    <section *ngIf="mode === 'opening-create'" class="panel form-panel">
      <label
        >Warehouse *<select
          [formControl]="adjustForm.controls.warehouseId"
          (change)="loadMappings()"
        >
          <option value="">Choose warehouse</option>
          <option *ngFor="let w of scopedWarehouses" [value]="w.id">
            {{ w.warehouseCode }} &middot; {{ w.name }}
          </option>
        </select></label
      >
      <p class="hint">Stock posts after independent approval.</p>
      <form [formGroup]="openingForm" (ngSubmit)="createOpening()">
        <div class="snapshot" *ngIf="openingBalance as opening">Empty, unvalued balance</div>
        <div class="grid">
          <label
            >Product with an empty balance *<input
              type="search"
              aria-label="Search eligible products by name or SKU"
              [value]="openingProductSearch()"
              #openingSearch
              (input)="openingProductSearch.set(openingSearch.value)"
              placeholder="Search products by name or SKU"
            /><select formControlName="mappingId" (change)="loadOpeningBalance()">
              <option value="">Choose product</option>
              <option *ngFor="let m of filteredEmptyMappings()" [value]="m.id">
                {{ productName(m.productId) }}
              </option></select
            ><small *ngIf="openingProductSearch() && !filteredEmptyMappings().length"
              >No eligible products match this search.</small
            ></label
          ><label
            >{{ openingQuantityLabel()
            }}<input formControlName="quantity" inputmode="decimal" /></label
          ><label
            >Initial unit cost (INR) *<input formControlName="unitCost" inputmode="decimal" /><small
              class="error"
              *ngIf="attempted() && !validCost(openingForm.value.unitCost)"
              >Enter a nonnegative initial unit cost.</small
            ></label
          >
        </div>
        <label
          >Reason *<textarea formControlName="reason"></textarea
          ><small class="error" *ngIf="attempted() && !openingForm.value.reason?.trim()"
            >Enter the reason for the opening balance.</small
          ></label
        >
        <footer>
          <a
            class="secondary"
            routerLink="/stock-adjustments"
            [queryParams]="{ tab: 'opening', warehouseId: adjustForm.value.warehouseId }"
            >Cancel</a
          ><button class="primary" [disabled]="busy()">
            {{ busy() ? 'Submitting...' : 'Submit opening stock for approval' }}
          </button>
        </footer>
      </form>
    </section>
    <section *ngIf="mode === 'transfer-detail' && transfer() as t" class="panel">
      <div class="detail-head">
        <span class="badge">{{ statusLabel(t.status) }}</span
        ><strong>{{ t.transferNumber }}</strong>
      </div>
      <p>
        {{ warehouseName(t.sourceWarehouseId) }} → {{ warehouseName(t.destinationWarehouseId) }}
      </p>
      <p>{{ t.reason }}</p>
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>Product / line reference</th>
              <th>Requested</th>
              <th>Dispatched</th>
              <th>Received</th>
              <th>In transit</th>
              <th>Cancelled</th>
            </tr>
          </thead>
          <tbody>
            <tr *ngFor="let l of t.lines">
              <td>
                {{ productName(l.productId) }} · {{ unitFor(l.productId) }}
                <details class="line-reference">
                  <summary>Line {{ l.id.slice(0, 8) }}</summary>
                  <code>{{ l.id }}</code>
                </details>
              </td>
              <td>{{ quantity(l.requestedQuantity) }} {{ unitFor(l.productId) }}</td>
              <td>{{ quantity(l.dispatchedQuantity) }} {{ unitFor(l.productId) }}</td>
              <td>{{ quantity(l.receivedQuantity) }} {{ unitFor(l.productId) }}</td>
              <td>{{ quantity(inTransit(l)) }} {{ unitFor(l.productId) }}</td>
              <td>{{ quantity(l.cancelledQuantity) }} {{ unitFor(l.productId) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="hint">Received quantities are added to sellable stock.</p>
      <div class="actions">
        <button
          class="secondary"
          *ngIf="sourceWrite && t.status === 'DRAFT'"
          (click)="submitTransfer(t)"
        >
          Submit for approval</button
        ><button
          class="secondary"
          *ngIf="canApprove && t.status === 'PENDING_APPROVAL' && t.makerId !== employeeId"
          (click)="approveTransfer(t)"
        >
          Approve</button
        ><button
          class="secondary"
          *ngIf="sourceWrite && ['APPROVED', 'IN_TRANSIT', 'PARTIALLY_RECEIVED'].includes(t.status)"
          (click)="postTransfer(t, 'dispatch')"
        >
          Record dispatch</button
        ><button
          class="secondary"
          *ngIf="
            destinationWrite &&
            ['IN_TRANSIT', 'PARTIALLY_RECEIVED', 'PARTIALLY_CANCELLED'].includes(t.status)
          "
          (click)="postTransfer(t, 'receive')"
        >
          Record receipt</button
        ><button
          class="secondary"
          *ngIf="
            sourceWrite &&
            ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'IN_TRANSIT', 'PARTIALLY_RECEIVED'].includes(
              t.status
            )
          "
          (click)="cancelTransfer(t)"
        >
          Cancel transfer</button
        ><button class="secondary" (click)="refreshTransfer()">Refresh latest</button>
      </div>
    </section>
    <section
      *ngIf="(mode === 'adjustment-detail' || mode === 'opening-detail') && adjustment() as a"
      class="panel"
    >
      <span class="badge" [attr.data-status]="a.status">{{ statusLabel(a.status) }}</span>
      <p>{{ warehouseName(a.warehouseId) }}</p>
      <p>{{ productNameForMapping(a.mappingId) }} · {{ a.reason }}</p>
      <div *ngIf="isOpeningRecord()" class="snapshot">
        Opening quantity {{ quantity(openingQuantity()) }} {{ unitForMapping(a.mappingId) }}
      </div>
      <div *ngIf="asAdjustment(a) as change" class="grid three">
        <div>
          Sellable change
          <strong>{{ quantity(change.sellableDelta) }} {{ unitForMapping(a.mappingId) }}</strong>
        </div>
        <div>
          Damaged change
          <strong>{{ quantity(change.damagedDelta) }} {{ unitForMapping(a.mappingId) }}</strong>
        </div>
        <div>
          Quarantined change
          <strong>{{ quantity(change.quarantinedDelta) }} {{ unitForMapping(a.mappingId) }}</strong>
        </div>
      </div>
      <p *ngIf="a.stockMovementId">
        Posted movement
        <a
          routerLink="/inventory/movements"
          [queryParams]="{ warehouseId: a.warehouseId, mappingId: a.mappingId }"
          [title]="a.stockMovementId"
          >{{ businessReference(a.stockMovementId) }}</a
        >
      </p>
      <p class="hint">
        {{
          isOpeningRecord()
            ? 'Approval adds the initial quantity to an empty, unvalued balance.'
            : 'Approval posts the ledger movement atomically. Posted adjustments cannot be edited or reversed.'
        }}
      </p>
      <button
        class="secondary"
        *ngIf="canApprove && a.status === 'PENDING' && a.makerId !== employeeId"
        (click)="decideAdjustment(a, 'APPROVED')"
      >
        Approve and post</button
      ><button
        class="secondary"
        *ngIf="canApprove && a.status === 'PENDING' && a.makerId !== employeeId"
        (click)="decideAdjustment(a, 'REJECTED')"
      >
        Reject</button
      ><button class="secondary" (click)="refreshAdjustment()">Refresh latest</button>
    </section>
  </main>`,
  styles: [
    `
      :host {
        display: block;
        color: #18181b;
      }
      .page {
        min-width: 0;
        padding: 0;
      }
      .heading {
        display: flex;
        flex-wrap: wrap;
        justify-content: space-between;
        align-items: center;
        gap: 12px;
        margin-bottom: 24px;
      }
      .eyebrow {
        font-size: 11px;
        letter-spacing: 0.12em;
        color: #6a9c89;
        font-weight: 700;
      }
      .heading h1 {
        font-size: 28px;
        margin: 6px 0;
      }
      .muted,
      .hint,
      small {
        color: #52525b;
      }
      .panel {
        background: #fff;
        border: 1px solid #e4e4e7;
        border-radius: 12px;
        padding: 20px;
        margin: 16px 0;
      }
      .filters,
      .grid {
        display: grid;
        grid-template-columns: repeat(2, minmax(0, 1fr));
        gap: 16px;
      }
      .filters {
        grid-template-columns: 1fr 1fr auto;
        align-items: end;
      }
      label {
        display: grid;
        gap: 7px;
        font-size: 13px;
        font-weight: 600;
        margin: 10px 0;
      }
      input,
      select,
      textarea {
        font: inherit;
        border: 1px solid #d4d4d8;
        border-radius: 7px;
        padding: 10px;
        background: #fff;
        min-width: 0;
      }
      button,
      a {
        font: inherit;
      }
      .primary,
      .secondary {
        border-radius: 7px;
        padding: 10px 14px;
        text-decoration: none;
        cursor: pointer;
      }
      .primary {
        background: #16423c;
        color: white;
        border: 1px solid #16423c;
      }
      .secondary {
        background: #fff;
        color: #16423c;
        border: 1px solid #cbd5d1;
      }
      .line {
        display: grid;
        grid-template-columns: 2fr 1fr 1fr auto;
        gap: 14px;
        align-items: end;
        border-top: 1px solid #e4e4e7;
        padding: 12px 0;
      }
      .availability,
      .snapshot,
      .hint {
        font-size: 13px;
        background: #f4f4f1;
        padding: 10px;
        border-radius: 6px;
      }
      .table-wrap {
        overflow: auto;
      }
      .line-reference summary {
        cursor: pointer;
        color: #16423c;
      }
      .line-reference code {
        display: block;
        padding: 6px;
        user-select: all;
      }
      .tabs td a {
        color: #16423c;
        font-weight: 600;
        text-decoration: none;
      }
      .tabs td a:hover {
        text-decoration: underline;
      }
      .tabs td a:focus-visible {
        outline: 2px solid #6a9c89;
        outline-offset: 2px;
      }
      table {
        width: 100%;
        border-collapse: collapse;
        text-align: left;
      }
      th,
      td {
        padding: 13px 12px;
        border-bottom: 1px solid #e4e4e7;
        white-space: nowrap;
      }
      td:first-child small {
        display: block;
        margin-top: 4px;
      }
      .badge {
        display: inline-block;
        padding: 5px 9px;
        border-radius: 99px;
        background: #eaf2f0;
        color: #16423c;
        font-size: 12px;
      }
      .empty {
        text-align: center;
        color: #52525b;
        padding: 32px;
      }
      footer,
      .actions,
      .detail-head {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: 10px;
        margin-top: 18px;
      }
      .tabs nav {
        display: flex;
        gap: 8px;
        margin-bottom: 16px;
      }
      .tabs nav button {
        border: 0;
        background: #f4f4f1;
        padding: 10px 14px;
        border-radius: 6px;
      }
      .tabs nav .active {
        background: #eaf2f0;
        color: #16423c;
      }
      .three {
        grid-template-columns: repeat(3, minmax(0, 1fr));
      }
      .badge[data-status='PENDING'],
      .badge[data-status='PENDING_APPROVAL'] {
        color: #674a19;
        background: #fbf2dd;
      }
      .badge[data-status='REJECTED'],
      .badge[data-status='CANCELLED'] {
        color: #853b34;
        background: #fcf0ed;
      }
      .panel > button.secondary {
        margin: 8px 8px 0 0;
      }
      .error {
        color: #991b1b;
      }
      .notice {
        color: #166534;
      }
      @media (max-width: 700px) {
        .page {
          padding: 0;
        }
        .heading {
          align-items: flex-start;
          gap: 12px;
        }
        .filters,
        .grid,
        .three {
          grid-template-columns: 1fr;
        }
        .line {
          grid-template-columns: 1fr 1fr;
        }
        .actions {
          flex-wrap: wrap;
          justify-content: flex-start;
        }
        .panel {
          padding: 14px;
        }
      }
    `,
  ],
})
export class StockOperationsPageComponent implements OnInit {
  private readonly dialogs = inject(ActionDialogs);
  readonly attempted = signal(false);
  private readonly view = inject(ChangeDetectorRef);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly fb = inject(FormBuilder);
  private readonly api = inject(StockOperationsApiService);
  private readonly whApi = inject(WarehouseApiService);
  private readonly invApi = inject(InventoryApiService);
  private readonly auth = inject(AuthService);
  private readonly destroyRef = inject(DestroyRef);
  readonly mode = String(this.route.snapshot.data['mode'] ?? 'transfers');
  id = this.route.snapshot.paramMap.get('id') ?? '';
  get title() {
    if (this.isOpeningRecord()) return 'Opening stock details';
    return this.mode === 'adjustments' && this.recordKind() === 'opening'
      ? 'Opening stock'
      : String(this.route.snapshot.data['title'] ?? 'Stock operations');
  }
  readonly subtitle =
    this.mode === 'transfers'
      ? 'Move inventory between authorized warehouses.'
      : this.mode === 'adjustments'
        ? 'Review controlled stock changes and opening balances.'
        : '';
  readonly isList = this.mode === 'transfers' || this.mode === 'adjustments';
  get listContext() {
    return {
      warehouseId: this.warehouseId() || null,
      status: this.status() || null,
      page: this.page() || null,
      tab: this.recordKind() === 'opening' ? 'opening' : null,
    };
  }
  readonly busy = signal(false);
  readonly listLoading = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly warehouseId = signal('');
  readonly status = signal('');
  readonly page = signal(0);
  readonly transferPage = signal<StockPage<StockTransfer> | null>(null);
  readonly adjustmentRows = signal<StockRecord[]>([]);
  readonly adjustmentTotal = signal(0);
  readonly adjustmentTotalPages = signal(0);
  readonly transfer = signal<StockTransfer | null>(null);
  readonly adjustment = signal<StockRecord | null>(null);
  readonly recordKind = signal<'adjustments' | 'opening'>('adjustments');
  readonly isOpeningRecord = signal(false);
  readonly sourceProducts: Product[] = [];
  mappings: { id: string; productId: string }[] = [];
  emptyMappings: { id: string; productId: string }[] = [];
  readonly scopedWarehouses: Warehouse[] = [];
  sourceWarehouses: Warehouse[] = [];
  destinationWarehouses: Warehouse[] = [];
  readonly balances = signal<Balance[]>([]);
  selectedBalance: Balance | null = null;
  openingBalance: Balance | null = null;
  readonly productNames = new Map<string, Product>();
  readonly productLookupStatus = new Map<
    string,
    'loading' | 'missing' | 'restricted' | 'request-failed'
  >();
  readonly mappingLookupStatus = new Map<
    string,
    'loading' | 'missing' | 'restricted' | 'request-failed'
  >();
  readonly units = new Map<string, string>();
  readonly productByMapping = new Map<string, string>();
  readonly employee = this.auth.currentEmployee();
  readonly employeeId = this.employee?.id ?? '';
  readonly canApprove = isGlobalSuperAdmin(this.employee);
  readonly canManageCost =
    !!this.employee?.globalCapabilities?.includes('PURCHASE_COST_MANAGE') ||
    isGlobalSuperAdmin(this.employee);
  private selectedOperationWarehouse() {
    return this.isList ? this.warehouseId() : (this.adjustForm.value.warehouseId ?? '');
  }
  canCreateAdjustment() {
    const id = this.selectedOperationWarehouse();
    return (
      !!id &&
      (isGlobalSuperAdmin(this.employee) ||
        this.employee?.roles.some((s) => s.role === 'INVENTORY_MANAGER' && s.warehouseId === id) ===
          true)
    );
  }
  canCreateOpening() {
    return this.canCreateAdjustment();
  }
  canCreateTransfer() {
    return (
      isGlobalSuperAdmin(this.employee) ||
      this.employee?.roles.some((s) => s.role === 'INVENTORY_MANAGER' && s.warehouseId !== null) ===
        true
    );
  }
  get sourceWrite() {
    return (
      isGlobalSuperAdmin(this.employee) ||
      this.employee?.roles.some(
        (s) =>
          s.role === 'INVENTORY_MANAGER' && s.warehouseId === this.transfer()?.sourceWarehouseId,
      )
    );
  }
  get destinationWrite() {
    return (
      isGlobalSuperAdmin(this.employee) ||
      this.employee?.roles.some(
        (s) =>
          s.role === 'INVENTORY_MANAGER' &&
          s.warehouseId === this.transfer()?.destinationWarehouseId,
      )
    );
  }
  statusOptions() {
    return this.mode === 'transfers'
      ? [
          'DRAFT',
          'PENDING_APPROVAL',
          'APPROVED',
          'REJECTED',
          'IN_TRANSIT',
          'PARTIALLY_RECEIVED',
          'RECEIVED',
          'CANCELLED',
          'PARTIALLY_CANCELLED',
        ]
      : ['PENDING', 'APPROVED', 'REJECTED'];
  }
  readonly transferForm = this.fb.group({
    sourceWarehouseId: ['', Validators.required],
    destinationWarehouseId: ['', Validators.required],
    reason: ['', [Validators.required, Validators.maxLength(500)]],
    lines: this.fb.array([this.lineGroup()]),
  });
  get lineForms() {
    return this.transferForm.controls.lines as FormArray;
  }
  readonly adjustForm = this.fb.group({
    warehouseId: ['', Validators.required],
    mappingId: ['', Validators.required],
    sellableDelta: ['0', Validators.required],
    damagedDelta: ['0', Validators.required],
    quarantinedDelta: ['0', Validators.required],
    unitCost: [''],
    reason: ['', [Validators.required, Validators.maxLength(500)]],
  });
  readonly openingForm = this.fb.group({
    mappingId: ['', Validators.required],
    quantity: ['', [Validators.required]],
    unitCost: ['', [Validators.required]],
    reason: ['', [Validators.required, Validators.maxLength(500)]],
  });
  private listLookup = 0;
  private recordLookupSubscription?: Subscription;
  private detailRequest = 0;
  canDeactivate() {
    if (this.busy()) return false;
    return (
      !(this.transferForm.dirty || this.adjustForm.dirty || this.openingForm.dirty) ||
      this.dialogs.discard('Discard this stock request?')
    );
  }
  private completeCreation() {
    this.transferForm.markAsPristine();
    this.adjustForm.markAsPristine();
    this.openingForm.markAsPristine();
    this.busy.set(false);
  }
  ngOnInit() {
    const query = this.route.snapshot.queryParamMap;
    if (this.isList) {
      if (query?.get('tab') === 'opening') this.recordKind.set('opening');
      this.status.set(query?.get('status') ?? '');
      const page = Number(query?.get('page'));
      if (Number.isSafeInteger(page) && page > 0) this.page.set(page);
    }
    if (!this.isList && this.id) {
      const load = (id: string | null) => {
        if (!id) return;
        this.id = id;
        this.productLookupStatus.clear();
        this.mappingLookupStatus.clear();
        this.adjustment.set(null);
        this.transfer.set(null);
        this.error.set('');
        this.recordLookupSubscription?.unsubscribe();
        if (this.mode === 'transfer-detail') this.refreshTransfer();
        else this.refreshAdjustment();
      };
      if (this.route.paramMap)
        this.route.paramMap
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe((params) => load(params.get('id')));
      else load(this.id);
    }
    this.whApi.listAll({ lifecycleStatus: 'ACTIVE' }).subscribe({
      next: (rows) => {
        const ids = inventoryWarehouseIds(this.employee);
        this.scopedWarehouses.splice(
          0,
          this.scopedWarehouses.length,
          ...rows.filter((w) => isGlobalSuperAdmin(this.employee) || ids.includes(w.id)),
        );
        this.sourceWarehouses = this.scopedWarehouses.filter(
          (w) =>
            w.allowOutgoingTransfers &&
            (isGlobalSuperAdmin(this.employee) ||
              this.employee?.roles.some(
                (s) => s.role === 'INVENTORY_MANAGER' && s.warehouseId === w.id,
              )),
        );
        this.destinationWarehouses = this.scopedWarehouses.filter(
          (w) =>
            w.allowIncomingTransfers &&
            (isGlobalSuperAdmin(this.employee) ||
              this.employee?.roles.some(
                (s) => s.role === 'INVENTORY_MANAGER' && s.warehouseId === w.id,
              )),
        );
        const requested = this.route.snapshot.queryParamMap?.get('warehouseId');
        if (this.isList && requested && this.scopedWarehouses.some((w) => w.id === requested))
          this.warehouseId.set(requested);
        else if (this.isList && !this.warehouseId() && this.scopedWarehouses.length)
          this.warehouseId.set(this.scopedWarehouses[0].id);
        if (this.isList) this.loadList();
        else if (
          requested &&
          this.scopedWarehouses.some((w) => w.id === requested) &&
          ['adjustment-create', 'opening-create'].includes(this.mode)
        ) {
          this.adjustForm.controls.warehouseId.setValue(requested);
          this.loadMappings();
        }
        this.view.markForCheck();
      },
      error: (e) => this.fail(e),
    });
  }
  lineGroup() {
    return this.fb.group({
      productId: ['', Validators.required],
      quantity: ['', [Validators.required]],
    });
  }
  selectWarehouse(value: string) {
    this.warehouseId.set(value);
    this.page.set(0);
    this.loadList();
  }
  clearFilters() {
    this.warehouseId.set('');
    this.status.set('');
    this.page.set(0);
    this.loadList();
  }
  private listRequest?: Subscription;
  loadList() {
    this.listRequest?.unsubscribe();
    this.recordLookupSubscription?.unsubscribe();
    this.productNames.clear();
    this.productLookupStatus.clear();
    this.productByMapping.clear();
    this.mappingLookupStatus.clear();
    this.units.clear();
    const lookup = ++this.listLookup;
    const id = this.warehouseId();
    if (!id) {
      this.transferPage.set(null);
      this.adjustmentRows.set([]);
      this.adjustmentTotal.set(0);
      this.adjustmentTotalPages.set(0);
      this.listLoading.set(false);
      return;
    }
    const q = { warehouseId: id, status: this.status(), page: this.page(), size: 25 };
    this.listLoading.set(true);
    this.error.set('');
    this.transferPage.set(null);
    this.adjustmentRows.set([]);
    const failed = (error: unknown) => {
      if (lookup !== this.listLookup) return;
      this.listLoading.set(false);
      this.fail(error);
    };
    if (this.mode === 'transfers') {
      this.listRequest = this.api
        .transfers(q)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe({
          next: (page) => {
            if (lookup !== this.listLookup) return;
            this.listLoading.set(false);
            this.transferPage.set(page);
          },
          error: failed,
        });
      return;
    }
    const request: Observable<StockPage<StockRecord>> =
      this.recordKind() === 'adjustments' ? this.api.adjustments(q) : this.api.openingStock(q);
    this.listRequest = request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (page) => {
        if (lookup !== this.listLookup) return;
        this.listLoading.set(false);
        this.adjustmentRows.set(page.content);
        this.adjustmentTotal.set(page.totalElements);
        this.adjustmentTotalPages.set(page.totalPages);
        this.resolveRecordMappings(page.content, () => lookup === this.listLookup);
      },
      error: failed,
    });
  }
  readonly openingProductSearch = signal('');
  filteredEmptyMappings() {
    return filterEligibleProducts(this.emptyMappings, this.openingProductSearch(), (mapping) =>
      this.productName(mapping.productId),
    );
  }
  openingQuantityLabel() {
    const mappingId = this.openingForm.value.mappingId;
    const unit = mappingId ? this.unitForMapping(mappingId) : '';
    return unit ? `Quantity (${unit}) *` : 'Quantity *';
  }
  sourceChanged() {
    this.loadWarehouseStock(this.transferForm.value.sourceWarehouseId ?? '');
  }
  loadMappings() {
    this.openingProductSearch.set('');
    this.adjustForm.controls.mappingId.reset('');
    this.openingForm.controls.mappingId.reset('');
    this.loadWarehouseStock(this.adjustForm.value.warehouseId ?? '');
  }
  private warehouseStock?: Subscription;
  private loadWarehouseStock(warehouseId: string): void {
    this.warehouseStock?.unsubscribe();
    if (this.mode === 'transfer-create') {
      for (const line of this.lineForms.controls) line.get('productId')?.reset('');
    }
    this.selectedBalance = null;
    this.openingBalance = null;
    this.balances.set([]);
    this.mappings = [];
    this.emptyMappings = [];
    this.sourceProducts.length = 0;
    this.productNames.clear();
    this.productByMapping.clear();
    this.units.clear();
    this.error.set('');
    if (!warehouseId) return;
    const page = (index: number) => this.invApi.balances(warehouseId, index, 100);
    this.warehouseStock = page(0)
      .pipe(
        expand((result) => (result.page + 1 < result.totalPages ? page(result.page + 1) : EMPTY)),
        reduce((rows, result) => rows.concat(result.content), [] as Balance[]),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (rows) => {
          const enabled = rows.filter((row) => row.mappingStatus === 'ENABLED');
          this.balances.set(enabled);
          for (const row of enabled) {
            const mapping = { id: row.mappingId, productId: row.productId };
            this.mappings.push(mapping);
            if (
              row.valuationStatus === 'UNVALUED' &&
              compareQuantity(row.physicalQuantity, '0') === 0
            )
              this.emptyMappings.push(mapping);
            if (!row.productName || !row.productSku) continue;
            const product = {
              id: row.productId,
              name: row.productName,
              sku: row.productSku,
              baseUnitCode: row.baseUnitCode ?? null,
            };
            this.productNames.set(product.id, product);
            this.productByMapping.set(mapping.id, product.id);
            if (product.baseUnitCode) this.units.set(product.id, product.baseUnitCode);
            this.sourceProducts.push(product);
          }
          this.view.markForCheck();
        },
        error: (error) => this.fail(error),
      });
  }
  loadBalance() {
    this.selectedBalance =
      this.balances().find((b) => b.mappingId === this.adjustForm.value.mappingId) ?? null;
  }
  loadOpeningBalance() {
    this.openingBalance =
      this.balances().find((b) => b.mappingId === this.openingForm.value.mappingId) ?? null;
  }
  balanceFor(productId: string | null | undefined) {
    return this.balances().find((b) => b.productId === productId);
  }
  addLine() {
    this.lineForms.push(this.lineGroup());
  }
  removeLine(i: number) {
    this.lineForms.removeAt(i);
  }
  createTransfer() {
    if (this.busy()) return;
    if (this.transferForm.invalid || !this.transferForm.value.reason?.trim()) {
      this.error.set('Choose both warehouses and a product, then enter a quantity and reason.');
      return;
    }
    const v = this.transferForm.getRawValue();
    const lines = (v.lines ?? []).map((x) => ({ productId: x.productId!, quantity: x.quantity! }));
    if (v.sourceWarehouseId === v.destinationWarehouseId) {
      this.error.set('Choose different source and destination warehouses.');
      return;
    }
    if (new Set(lines.map((x) => x.productId)).size !== lines.length) {
      this.error.set('Each product may appear once.');
      return;
    }
    for (const x of lines) {
      if (!validQuantityPrecision(x.quantity, 6) || compareQuantity(x.quantity, '0') <= 0) {
        this.error.set('Enter positive quantities with at most six decimal places.');
        return;
      }
      const b = this.balanceFor(x.productId);
      if (b && compareQuantity(x.quantity, b.availableQuantity) > 0) {
        this.error.set(
          `Requested quantity exceeds the current available snapshot for ${this.productName(x.productId)}.`,
        );
        return;
      }
    }
    const body: TransferCreate = {
      idempotencyKey: crypto.randomUUID(),
      sourceWarehouseId: v.sourceWarehouseId!,
      destinationWarehouseId: v.destinationWarehouseId!,
      lines,
      reason: v.reason!,
    };
    this.busy.set(true);
    this.error.set('');
    this.api.createTransfer(body).subscribe({
      next: (r) => {
        this.completeCreation();
        this.router.navigate(['/warehouse-transfers', r.id]);
      },
      error: (e) => {
        this.busy.set(false);
        this.fail(e);
        this.notice.set(
          'If the result is uncertain, verify the transfer list before submitting again.',
        );
      },
    });
  }
  projected(current: string, change: string | null | undefined): string {
    if (!change || !validQuantityPrecision(change, 6)) return '—';
    return this.quantity(addQuantity(current, change));
  }
  validCost(value: string | null | undefined) {
    return validStockAmount(value ?? '');
  }
  netIncrease(): boolean {
    const { sellableDelta, damagedDelta, quarantinedDelta } = this.adjustForm.getRawValue();
    const changes = [sellableDelta, damagedDelta, quarantinedDelta];
    return (
      changes.every((value) => value != null && validQuantityPrecision(value, 6)) &&
      compareQuantity(
        changes.reduce<string>((sum, value) => addQuantity(sum, value!), '0'),
        '0',
      ) > 0
    );
  }
  createAdjustment() {
    if (this.busy()) return;
    this.attempted.set(true);
    this.adjustForm.markAllAsTouched();
    if (this.adjustForm.invalid || !this.selectedBalance || !this.adjustForm.value.reason?.trim()) {
      this.error.set(
        'Choose a warehouse and product, enter each quantity change and provide a reason (1-500 characters).',
      );
      return;
    }
    const v = this.adjustForm.getRawValue();
    const sell = v.sellableDelta ?? '0',
      damaged = v.damagedDelta ?? '0',
      quarantined = v.quarantinedDelta ?? '0';
    if (![sell, damaged, quarantined].every((x) => validQuantityPrecision(x, 6))) {
      this.error.set('Use up to six decimal places.');
      return;
    }
    const balance = this.selectedBalance;
    if (
      [
        [balance.availableQuantity, sell],
        [balance.damagedQuantity, damaged],
        [balance.quarantinedQuantity, quarantined],
      ].some(([current, delta]) => compareQuantity(addQuantity(current, delta), '0') < 0)
    ) {
      this.error.set('The change would use reserved stock or leave a negative balance.');
      return;
    }
    const positive = this.netIncrease();
    if ([sell, damaged, quarantined].every((value) => compareQuantity(value, '0') === 0)) {
      this.error.set('Enter at least one quantity change.');
      return;
    }
    if (positive && !this.canManageCost) {
      this.error.set(
        'A positive physical stock adjustment requires purchase cost management permission.',
      );
      return;
    }
    if (positive && !validStockAmount(v.unitCost ?? '')) {
      this.error.set('Enter a nonnegative unit cost for the stock increase.');
      return;
    }
    const body: AdjustmentCreate = {
      idempotencyKey: crypto.randomUUID(),
      mappingId: v.mappingId!,
      warehouseId: v.warehouseId!,
      expectedBalanceVersion: this.selectedBalance.balanceVersion,
      sellableDelta: sell,
      damagedDelta: damaged,
      quarantinedDelta: quarantined,
      unitCost: positive ? v.unitCost || null : null,
      reason: v.reason!,
    };
    this.busy.set(true);
    this.api.createAdjustment(body).subscribe({
      next: (r) => {
        this.completeCreation();
        this.router.navigate(['/stock-adjustments', r.id], {
          queryParams: { warehouseId: v.warehouseId },
        });
      },
      error: (e) => {
        this.busy.set(false);
        this.fail(e);
      },
    });
  }
  createOpening() {
    if (this.busy()) return;
    this.attempted.set(true);
    this.openingForm.markAllAsTouched();
    if (
      !this.canCreateOpening() ||
      this.openingForm.invalid ||
      !this.openingBalance ||
      !this.openingForm.value.reason?.trim()
    ) {
      this.error.set(
        'Choose an authorized warehouse and eligible product, then enter quantity, initial unit cost and a reason (1-500 characters).',
      );
      return;
    }
    const v = this.openingForm.getRawValue();
    const quantity = (v.quantity ?? '').trim();
    const unitCost = (v.unitCost ?? '').trim();
    const validAmount = (value: string) => validStockAmount(value);
    if (!validAmount(quantity) || compareQuantity(quantity, '0') <= 0) {
      this.error.set(
        'Enter a positive quantity with up to 13 whole digits and six decimal places.',
      );
      return;
    }
    if (!validAmount(unitCost)) {
      this.error.set(
        'Enter a nonnegative unit cost with up to 13 whole digits and six decimal places.',
      );
      return;
    }
    const warehouseId = this.adjustForm.value.warehouseId;
    if (!warehouseId) {
      this.error.set('Choose a warehouse before requesting opening stock.');
      return;
    }
    const body: OpeningStockCreate = {
      mappingId: v.mappingId!,
      warehouseId,
      quantity,
      unitCost,
      expectedBalanceVersion: this.openingBalance.balanceVersion,
      idempotencyKey: crypto.randomUUID(),
      reason: v.reason!,
    };
    this.busy.set(true);
    this.api.createOpeningStock(body).subscribe({
      next: (r) => {
        this.completeCreation();
        this.router.navigate(['/stock-adjustments/opening', r.id], {
          queryParams: { warehouseId, tab: 'opening' },
        });
      },
      error: (e) => {
        this.busy.set(false);
        this.fail(e);
      },
    });
  }
  refreshTransfer() {
    const request = ++this.detailRequest;
    this.api
      .transfer(this.id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (t) => {
          if (request !== this.detailRequest) return;
          this.transfer.set(t);
          this.loadProductDetails(
            t.lines.map((line) => line.productId).filter((id) => !this.productNames.has(id)),
            () => request === this.detailRequest,
          );
        },
        error: (e) => {
          if (request === this.detailRequest) this.fail(e);
        },
      });
  }
  private async review(
    title: string,
    action: string,
    execute: (values: Record<string, string>) => Observable<unknown>,
    refresh: () => void,
    fields: ActionField[] = [],
    description = '',
    validate?: (values: Record<string, string>) => string,
  ) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    const values = await this.dialogs.open({
      title,
      action,
      description,
      fields: [...fields, { key: 'reason', label: 'Reason' }],
      validate,
    });
    if (!values) {
      this.busy.set(false);
      return;
    }
    execute(values)
      .pipe(finalize(() => this.busy.set(false)))
      .subscribe({
        next: () => {
          this.notice.set(title + ' completed.');
          refresh();
        },
        error: (e) => {
          this.fail(e);
          this.notice.set('Refresh the record to confirm its status before retrying.');
        },
      });
  }
  private readonly passwordField: ActionField = {
    key: 'password',
    type: 'password',
    label: 'Current password',
  };
  submitTransfer(t: StockTransfer) {
    return this.review(
      'Submit ' + t.transferNumber,
      'Submit',
      (v) =>
        this.api.submitTransfer(t.id, { expectedVersion: t.version, reason: v['reason'].trim() }),
      () => this.refreshTransfer(),
    );
  }
  approveTransfer(t: StockTransfer) {
    return this.review(
      'Approve ' + t.transferNumber,
      'Approve',
      (v) =>
        this.whApi
          .reauthenticate(v['password'])
          .pipe(
            switchMap(() =>
              this.api.decideTransfer(t.id, {
                outcome: 'APPROVED',
                expectedVersion: t.version,
                reason: v['reason'].trim(),
              }),
            ),
          ),
      () => this.refreshTransfer(),
      [this.passwordField],
    );
  }
  postTransfer(t: StockTransfer, kind: 'dispatch' | 'receive') {
    const receiving = kind === 'receive';
    const label = receiving ? 'Receive' : 'Dispatch';
    const remaining = (line: StockTransfer['lines'][number]) =>
      receiving
        ? this.inTransit(line)
        : subtractQuantity(
            subtractQuantity(line.requestedQuantity, line.cancelledQuantity),
            line.dispatchedQuantity,
          );
    const eligible = t.lines.filter((line) => compareQuantity(remaining(line), '0') > 0);
    if (!eligible.length) {
      this.error.set('No quantities remain available for this action.');
      return;
    }
    const fields: ActionField[] = eligible.map((line) => ({
      key: line.id,
      type: 'quantity',
      optional: true,
      label:
        label + ' ' + this.productName(line.productId) + ' (' + this.unitFor(line.productId) + ')',
      hint:
        'Requested ' +
        this.quantity(line.requestedQuantity) +
        ' / Dispatched ' +
        this.quantity(line.dispatchedQuantity) +
        ' / Received ' +
        this.quantity(line.receivedQuantity) +
        ' / In transit ' +
        this.quantity(this.inTransit(line)) +
        ' / Available to ' +
        kind +
        ' ' +
        this.quantity(remaining(line)),
    }));
    const validate = (v: Record<string, string>) => {
      const selected = eligible.filter((line) => v[line.id]?.trim());
      if (!selected.length) return 'Enter a quantity for at least one product.';
      for (const line of selected) {
        const qty = v[line.id].trim();
        if (
          !validStockAmount(qty) ||
          compareQuantity(qty, '0') <= 0 ||
          compareQuantity(qty, remaining(line)) > 0
        )
          return (
            'Enter a positive quantity up to ' +
            this.quantity(remaining(line)) +
            ' for ' +
            this.productName(line.productId) +
            '.'
          );
      }
      return '';
    };
    return this.review(
      label + ' ' + t.transferNumber,
      label,
      (v) => {
        const lines = eligible
          .filter((line) => v[line.id]?.trim())
          .map((line) => ({ transferLineId: line.id, quantity: v[line.id].trim() }));
        const body: TransferPost = {
          idempotencyKey: crypto.randomUUID(),
          lines,
          reason: v['reason'].trim(),
        };
        return receiving ? this.api.receive(t.id, body) : this.api.dispatch(t.id, body);
      },
      () => this.refreshTransfer(),
      fields,
      this.warehouseName(t.sourceWarehouseId) +
        ' to ' +
        this.warehouseName(t.destinationWarehouseId),
      validate,
    );
  }
  cancelTransfer(t: StockTransfer) {
    return this.review(
      'Cancel ' + t.transferNumber,
      'Cancel transfer',
      (v) =>
        this.api.cancelTransfer(t.id, { expectedVersion: t.version, reason: v['reason'].trim() }),
      () => this.refreshTransfer(),
      [],
      'Undispatched quantities will be cancelled. In-transit stock may still be received.',
    );
  }
  refreshAdjustment() {
    const request = ++this.detailRequest;
    const current = () => request === this.detailRequest;
    const show = (record: StockRecord) => {
      if (!current()) return;
      this.adjustment.set(record);
      this.isOpeningRecord.set(isOpeningStock(record));
      this.resolveRecordMappings([record], current);
    };
    if (this.mode === 'opening-detail') {
      this.api
        .openingStockEntry(this.id)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe({
          next: (record) => show(record),
          error: (e) => {
            if (current()) this.fail(e);
          },
        });
      return;
    }
    this.api
      .adjustment(this.id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (record) => show(record),
        error: (error) => {
          if (!current()) return;
          if (error.status !== 404) {
            this.fail(error);
            return;
          }
          this.api
            .openingStockEntry(this.id)
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe({
              next: (record) => show(record),
              error: (failure) => {
                if (current()) this.fail(failure);
              },
            });
        },
      });
  }
  decideAdjustment(a: StockRecord, outcome: 'APPROVED' | 'REJECTED') {
    const opening = isOpeningStock(a);
    const label = outcome === 'APPROVED' ? 'Approve' : 'Reject';
    return this.review(
      label + ' ' + (opening ? 'opening stock' : 'adjustment'),
      label,
      (v) =>
        this.whApi.reauthenticate(v['password']).pipe(
          switchMap((): Observable<unknown> => {
            const body: Decision = {
              outcome,
              expectedVersion: a.version,
              reason: v['reason'].trim(),
            };
            return opening
              ? this.api.decideOpeningStock(a.id, body)
              : this.api.decideAdjustment(a.id, body);
          }),
        ),
      () => this.refreshAdjustment(),
      [this.passwordField],
      this.productNameForMapping(a.mappingId),
    );
  }
  hasFailedProductLookups() {
    return [...this.productLookupStatus.values(), ...this.mappingLookupStatus.values()].includes(
      'request-failed',
    );
  }
  retryFailedProductLookups() {
    const list = this.listLookup;
    const detail = this.detailRequest;
    const current = () => list === this.listLookup && detail === this.detailRequest;
    const products = [...this.productLookupStatus]
      .filter(([, state]) => state === 'request-failed')
      .map(([id]) => id);
    if (products.length) this.loadProductDetails(products, current);
    if ([...this.mappingLookupStatus.values()].includes('request-failed')) {
      const record = this.adjustment();
      this.resolveRecordMappings(record ? [record] : this.adjustmentRows(), current);
    }
  }
  warehouseName(id: string) {
    const warehouse = this.scopedWarehouses.find((w) => w.id === id);
    return warehouse
      ? `${warehouse.warehouseCode} · ${warehouse.name}`
      : 'Warehouse details unavailable';
  }
  productName(id: string) {
    const product = this.productNames.get(id);
    if (product) return `${product.name}${product.sku ? ` · ${product.sku}` : ''}`;
    switch (this.productLookupStatus.get(id)) {
      case 'loading':
        return 'Loading product…';
      case 'missing':
        return 'Product record not found';
      case 'restricted':
        return 'Product access restricted';
      case 'request-failed':
        return 'Product lookup failed · retry';
      default:
        return 'Product lookup not started';
    }
  }
  productNameForMapping(mappingId: string) {
    const productId = this.productByMapping.get(mappingId);
    if (productId) return this.productName(productId);
    switch (this.mappingLookupStatus.get(mappingId)) {
      case 'loading':
        return 'Loading product mapping…';
      case 'missing':
        return 'Product mapping not found';
      case 'restricted':
        return 'Product mapping access restricted';
      case 'request-failed':
        return 'Product mapping lookup failed · retry';
      default:
        return 'Product mapping lookup not started';
    }
  }
  unitFor(id: string) {
    return this.units.get(id) ?? '';
  }
  unitForMapping(mappingId: string) {
    const productId = this.productByMapping.get(mappingId);
    return productId ? this.unitFor(productId) : '';
  }
  businessReference(id: string) {
    return `Record ${id.slice(0, 8)}`;
  }
  statusLabel(value: string) {
    return value === 'PENDING' && this.mode === 'adjustments'
      ? 'Pending approval'
      : humanizeStatus(value);
  }
  readonly quantity = formatQuantity;
  adjustmentQuantity(a: StockAdjustment) {
    const total = addQuantity(addQuantity(a.sellableDelta, a.damagedDelta), a.quarantinedDelta);
    const changed = [a.sellableDelta, a.damagedDelta, a.quarantinedDelta].some(
      (value) => compareQuantity(value, '0') !== 0,
    );
    return compareQuantity(total, '0') === 0 && changed
      ? `${this.quantity(total)} net (bucket reclassification)`
      : this.quantity(total);
  }
  private productDetails$(
    ids: string[],
    isCurrent: () => boolean = () => true,
  ): Observable<EntityResolution<Product>> {
    const unique = [...new Set(ids.filter(Boolean))];
    for (const id of unique) this.productLookupStatus.set(id, 'loading');
    return resolveEntities(
      unique,
      (id) => this.invApi.product(id),
      (product) => product.id,
    ).pipe(
      tap((result) => {
        if (!isCurrent()) return;
        this.view.markForCheck();
        if (result.entity) {
          this.productNames.set(result.id, result.entity);
          this.units.set(result.id, result.entity.baseUnitCode ?? '');
          this.productLookupStatus.delete(result.id);
        } else this.productLookupStatus.set(result.id, result.failure);
      }),
    );
  }
  private loadProductDetails(ids: string[], isCurrent: () => boolean = () => true): void {
    this.productDetails$(ids, isCurrent).pipe(takeUntilDestroyed(this.destroyRef)).subscribe();
  }
  private mappingDetails$(
    id: string,
    isCurrent: () => boolean = () => true,
  ): Observable<EntityResolution<ProductWarehouseMapping>> {
    if (isCurrent()) this.mappingLookupStatus.set(id, 'loading');
    return resolveEntities(
      [id],
      (mappingId) => this.invApi.mapping(mappingId),
      (mapping) => mapping.id,
    ).pipe(
      tap((result) => {
        if (!isCurrent()) return;
        this.view.markForCheck();
        if (result.entity) {
          this.productByMapping.set(result.id, result.entity.productId);
          this.mappingLookupStatus.delete(result.id);
        } else this.mappingLookupStatus.set(result.id, result.failure);
      }),
    );
  }
  resolveRecordMappings(
    rows: ReadonlyArray<{ mappingId: string }>,
    isCurrent: () => boolean = () => true,
  ): void {
    this.recordLookupSubscription?.unsubscribe();
    const ids = [...new Set(rows.map((row) => row.mappingId).filter(Boolean))];
    this.recordLookupSubscription = from(ids)
      .pipe(
        mergeMap((id) => {
          const known = this.productByMapping.get(id);
          if (known)
            return this.productNames.has(known) ? EMPTY : this.productDetails$([known], isCurrent);
          return this.mappingDetails$(id, isCurrent).pipe(
            mergeMap((result) =>
              result.entity && !this.productNames.has(result.entity.productId)
                ? this.productDetails$([result.entity.productId], isCurrent)
                : EMPTY,
            ),
          );
        }, 6),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe();
  }
  inTransit(l: StockTransfer['lines'][number]) {
    return addQuantity(l.dispatchedQuantity, `-${l.receivedQuantity}`);
  }
  asAdjustment(record: StockRecord) {
    return isOpeningStock(record) ? null : record;
  }
  recordQuantity(record: StockRecord) {
    return isOpeningStock(record)
      ? this.quantity(record.quantity)
      : this.adjustmentQuantity(record);
  }
  openingQuantity() {
    const record = this.adjustment();
    return record && isOpeningStock(record) ? record.quantity : '';
  }
  openingUnitCost() {
    return this.adjustment()?.unitCost ?? null;
  }
  fail(e: unknown) {
    const problem = e && typeof e === 'object' && 'error' in e ? e.error : null;
    const detail = problem && typeof problem === 'object' && 'detail' in problem ? problem.detail : null;
    const message = problem && typeof problem === 'object' && 'message' in problem ? problem.message : null;
    this.error.set(
      typeof detail === 'string' ? detail : typeof message === 'string' ? message :
        'The request could not be completed. Refresh the latest server state and try again if still eligible.',
    );
  }
}
