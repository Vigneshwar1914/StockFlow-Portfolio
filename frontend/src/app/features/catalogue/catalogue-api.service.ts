import { HttpClient, HttpParams, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

const headers = new HttpHeaders({ 'API-Version': '1.0' });
export type ProductStatus = 'DRAFT' | 'ACTIVE' | 'INACTIVE' | 'ARCHIVED';
export type CategoryStatus = 'ACTIVE' | 'INACTIVE' | 'ARCHIVED';
export interface Product { id: string; sku: string; name: string; categoryId: string | null; baseUnitCode: string | null; description: string | null; brand: string | null; manufacturer: string | null; modelNumber: string | null; status: ProductStatus; createdAt: string; updatedAt: string; version: number }
export interface Category { id: string; code: string; name: string; normalizedName: string; description: string | null; parentId: string | null; status: CategoryStatus; createdAt: string; updatedAt: string; version: number }
export interface ProductCommercial { productId: string; purchaseReferenceCost: string | null; standardSellingPrice: string | null; currency: string | null; priceBasis: string | null; taxTreatment: string | null; gstRate: string | null; hsn: string | null; primaryBarcode: string | null; barcodeType: string | null; version: number }
export interface ProductConversion { id: string; alternativeUnit: string; baseUnit: string; factor: string; enabled: boolean; version: number; productVersion: number }
export interface UnitOfMeasure { code: string; displayName: string; classification: string; maximumFractionalDigits: number }
export interface PriceWrite { value: string | null; expectedVersion: number; reason: string }
export interface TaxWrite { treatment: string; rate: string | null; hsn: string | null; expectedVersion: number; reason: string }
export interface Page<T> { items: T[]; page: number; size: number; total: number }
export interface ProductQuery { search?: string; categoryId?: string; status?: ProductStatus; page?: number; size?: number }
export interface CategoryQuery { search?: string; status?: CategoryStatus; page?: number; size?: number }
export interface ProductWrite { sku?: string; name: string; categoryId?: string | null; baseUnitCode?: string | null; description?: string | null; brand?: string | null; manufacturer?: string | null; modelNumber?: string | null; expectedVersion?: number; reason?: string }
export interface CategoryWrite { code?: string; name: string; description?: string | null; parentId?: string | null; expectedVersion?: number }
export interface CategoryReparentWrite { parentId: string | null; reason: string; expectedVersion: number }

@Injectable({ providedIn: 'root' })
export class CatalogueApiService {
  private readonly http = inject(HttpClient);
  products(query: ProductQuery = {}): Observable<Page<Product>> { return this.http.get<Page<Product>>('/api/products', { headers, params: this.params(query) }); }
  product(id: string): Observable<Product> { return this.http.get<Product>(`/api/products/${id}`, { headers }); }
  productCommercial(id: string): Observable<ProductCommercial> { return this.http.get<ProductCommercial>(`/api/products/${id}/commercial`, { headers }); }
  conversions(id: string): Observable<ProductConversion[]> { return this.http.get<ProductConversion[]>(`/api/products/${id}/conversions`, { headers }); }
  setPurchaseCost(id: string, body: PriceWrite): Observable<ProductCommercial> { return this.http.put<ProductCommercial>(`/api/products/${id}/commercial/purchase-reference-cost`, body, { headers }); }
  setSellingPrice(id: string, body: PriceWrite): Observable<ProductCommercial> { return this.http.put<ProductCommercial>(`/api/products/${id}/commercial/standard-selling-price`, body, { headers }); }
  setTaxConfiguration(id: string, body: TaxWrite): Observable<ProductCommercial> { return this.http.put<ProductCommercial>(`/api/products/${id}/tax-classification`, body, { headers }); }
  units(): Observable<UnitOfMeasure[]> { return this.http.get<UnitOfMeasure[]>('/api/units', { headers }); }
  createProduct(body: ProductWrite): Observable<Product> { return this.http.post<Product>('/api/products', body, { headers }); }
  updateProduct(id: string, body: ProductWrite): Observable<Product> { return this.http.put<Product>(`/api/products/${id}`, body, { headers }); }
  transitionProduct(id: string, action: 'activation' | 'deactivation' | 'archive' | 'restoration', expectedVersion: number, reason?: string): Observable<Product> { return this.http.post<Product>(`/api/products/${id}/${action}`, { expectedVersion, ...(reason === undefined ? {} : { reason }) }, { headers }); }
  categories(query: CategoryQuery = {}): Observable<Page<Category>> { return this.http.get<Page<Category>>('/api/categories', { headers, params: this.params(query) }); }
  categoryTree(): Observable<CategoryNode[]> { return this.http.get<CategoryNode[]>('/api/categories/tree', { headers }); }
  category(id: string): Observable<Category> { return this.http.get<Category>(`/api/categories/${id}`, { headers }); }
  createCategory(body: CategoryWrite): Observable<Category> { return this.http.post<Category>('/api/categories', body, { headers }); }
  updateCategory(id: string, body: CategoryWrite): Observable<Category> { return this.http.put<Category>(`/api/categories/${id}`, body, { headers }); }
  reparentCategory(id: string, body: CategoryReparentWrite): Observable<Category> { return this.http.put<Category>(`/api/categories/${id}/parent`, body, { headers }); }
  transitionCategory(id: string, action: 'deactivation' | 'reactivation' | 'archive' | 'restoration', expectedVersion: number, reason: string): Observable<Category> { return this.http.post<Category>(`/api/categories/${id}/${action}`, { expectedVersion, reason }, { headers }); }
  private params(query: object): HttpParams { let params = new HttpParams(); for (const [key, value] of Object.entries(query)) if (value !== undefined && value !== null && value !== '') params = params.set(key, String(value)); return params; }
}
export interface CategoryNode extends Category { children: CategoryNode[] }
