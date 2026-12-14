import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { AddressWrite, ContactWrite, Eligibility, OfferPage, PreferredOffer, Quotation, Recommendation, SupplierAmendmentHistory, SupplierApprovalHistory, SupplierDetails, SupplierOffer, SupplierPage, SupplierQuery, SupplierWrite, VersionCommand } from './supplier.models';

const API_HEADERS = new HttpHeaders({ 'API-Version': '1.0' });

@Injectable({ providedIn: 'root' })
export class SupplierApiService {
  private readonly http = inject(HttpClient);

  list(query: SupplierQuery = {}): Observable<SupplierPage> {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(query)) {
      if (value === undefined || value === null || value === '') continue;
      if (typeof value === 'string' && !value.trim()) continue;
      params = params.set(key, String(value));
    }
    return this.http.get<SupplierPage>('/api/suppliers', { headers: API_HEADERS, params });
  }

  get(id: string): Observable<SupplierDetails> {
    return this.http.get<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}`, { headers: API_HEADERS });
  }

  create(body: SupplierWrite): Observable<SupplierDetails> { return this.http.post<SupplierDetails>('/api/suppliers', body, { headers: API_HEADERS }); }
  update(id: string, body: SupplierWrite & { expectedVersion: number }): Observable<SupplierDetails> { return this.http.put<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}`, body, { headers: API_HEADERS }); }
  addContact(id: string, body: ContactWrite): Observable<string> { return this.http.post<string>(`/api/suppliers/${encodeURIComponent(id)}/contacts`, body, { headers: API_HEADERS }); }
  replaceContact(id:string,contactId:string,body:ContactWrite):Observable<string>{return this.http.put<string>(`/api/suppliers/${encodeURIComponent(id)}/contacts/${encodeURIComponent(contactId)}`,body,{headers:API_HEADERS});}
  deactivateContact(id:string,contactId:string,reason:string):Observable<void>{return this.http.post<void>(`/api/suppliers/${encodeURIComponent(id)}/contacts/${encodeURIComponent(contactId)}/deactivations`,{reason},{headers:API_HEADERS});}
  addAddress(id: string, body: AddressWrite): Observable<string> { return this.http.post<string>(`/api/suppliers/${encodeURIComponent(id)}/addresses`, body, { headers: API_HEADERS }); }
  replaceAddress(id:string,addressId:string,body:AddressWrite):Observable<string>{return this.http.put<string>(`/api/suppliers/${encodeURIComponent(id)}/addresses/${encodeURIComponent(addressId)}`,body,{headers:API_HEADERS});}
  deactivateAddress(id:string,addressId:string,reason:string):Observable<void>{return this.http.post<void>(`/api/suppliers/${encodeURIComponent(id)}/addresses/${encodeURIComponent(addressId)}/deactivations`,{reason},{headers:API_HEADERS});}
  submit(id: string, expectedVersion: number): Observable<SupplierDetails> { return this.http.post<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}/approval-submissions`, { expectedVersion }, { headers: API_HEADERS }); }
  decide(id: string, submittedVersion: number, decision: 'APPROVED' | 'REJECTED' | 'RETURNED', reason: string): Observable<SupplierDetails> { return this.http.post<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}/approval-decisions`, { submittedVersion, decision, reason }, { headers: API_HEADERS }); }
  withdrawSubmission(id:string,command:VersionCommand):Observable<SupplierDetails>{return this.http.post<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}/approval-withdrawals`,command,{headers:API_HEADERS});}
  approvalHistory(id:string):Observable<SupplierApprovalHistory[]>{return this.http.get<SupplierApprovalHistory[]>(`/api/suppliers/${encodeURIComponent(id)}/approval-history`,{headers:API_HEADERS});}
  transition(id: string, action: 'suspensions' | 'reinstatements' | 'archivals' | 'restorations', command: VersionCommand): Observable<SupplierDetails> { return this.http.post<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}/${action}`, command, { headers: API_HEADERS }); }
  amendments(id: string): Observable<SupplierAmendmentHistory[]> { return this.http.get<SupplierAmendmentHistory[]>(`/api/suppliers/${encodeURIComponent(id)}/amendments`, { headers: API_HEADERS }); }
  submitAmendment(id: string, body: Record<string, unknown>): Observable<string> { return this.http.post<string>(`/api/suppliers/${encodeURIComponent(id)}/amendments`, body, { headers: API_HEADERS }); }
  decideAmendment(id:string,amendmentId:string,decision:'APPROVED'|'REJECTED',reason:string):Observable<SupplierDetails>{return this.http.post<SupplierDetails>(`/api/suppliers/${encodeURIComponent(id)}/amendments/${encodeURIComponent(amendmentId)}/decisions`,{decision,reason},{headers:API_HEADERS});}
  offers(params: { supplierId?: string; productId?: string; query?: string; status?: string } = {}): Observable<OfferPage> { let httpParams=new HttpParams(); for(const [key,value] of Object.entries(params)) if(value) httpParams=httpParams.set(key,value); return this.http.get<OfferPage>('/api/supplier-offers', { headers: API_HEADERS, params: httpParams }); }
  createOffer(body: { supplierId:string;productId:string;purchaseUnitCode:string;supplierProductCode?:string;supplierProductDescription?:string;minimumOrderQuantity:string;orderIncrement:string;leadTimeDays?:number }): Observable<SupplierOffer> { return this.http.post<SupplierOffer>('/api/supplier-offers',body,{headers:API_HEADERS}); }
  updateOffer(id:string,body:Record<string,unknown>):Observable<SupplierOffer>{return this.http.put<SupplierOffer>(`/api/supplier-offers/${encodeURIComponent(id)}`,body,{headers:API_HEADERS});}
  changeOfferState(id:string,active:boolean,body:VersionCommand):Observable<SupplierOffer>{return this.http.post<SupplierOffer>(`/api/supplier-offers/${encodeURIComponent(id)}/${active?'activate':'deactivate'}`,body,{headers:API_HEADERS});}
  replaceQuotation(id:string,body:Record<string,unknown>):Observable<Quotation>{return this.http.put<Quotation>(`/api/supplier-offers/${encodeURIComponent(id)}/quotation`,body,{headers:API_HEADERS});}
  withdrawQuotation(id:string,body:VersionCommand):Observable<Quotation>{return this.http.post<Quotation>(`/api/supplier-offers/${encodeURIComponent(id)}/quotation/withdraw`,body,{headers:API_HEADERS});}
  quotation(offerId: string): Observable<Quotation> { return this.http.get<Quotation>(`/api/supplier-offers/${encodeURIComponent(offerId)}/quotation`, { headers: API_HEADERS }); }
  quotationHistory(offerId: string): Observable<Quotation[]> { return this.http.get<Quotation[]>(`/api/supplier-offers/${encodeURIComponent(offerId)}/quotation-history`, { headers: API_HEADERS }); }
  recommend(offerId: string, requiredBaseQuantity: string): Observable<Recommendation> { return this.http.post<Recommendation>(`/api/supplier-offers/${encodeURIComponent(offerId)}/purchase-quantity`, { requiredBaseQuantity }, { headers: API_HEADERS }); }
  eligibility(offerId: string, requiredBaseQuantity: string): Observable<Eligibility> { return this.http.post<Eligibility>(`/api/supplier-offers/${encodeURIComponent(offerId)}/eligibility`, { requiredBaseQuantity }, { headers: API_HEADERS }); }
  preferred(productId: string): Observable<PreferredOffer> { return this.http.get<PreferredOffer>(`/api/products/${encodeURIComponent(productId)}/preferred-offer`, { headers: API_HEADERS }); }
  selectPreferred(productId: string, offerId: string, expectedSelectionVersion: number, reason: string): Observable<PreferredOffer> { return this.http.put<PreferredOffer>(`/api/products/${encodeURIComponent(productId)}/preferred-offer`, { offerId, expectedSelectionVersion, reason }, { headers: API_HEADERS }); }
}
