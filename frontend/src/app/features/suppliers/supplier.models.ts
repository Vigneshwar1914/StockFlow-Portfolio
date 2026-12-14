export const SUPPLIER_STATUSES = ['DRAFT', 'PENDING_APPROVAL', 'ACTIVE', 'SUSPENDED', 'ARCHIVED'] as const;
export type SupplierLifecycleStatus = (typeof SUPPLIER_STATUSES)[number];

export interface SupplierSummary {
  id: string;
  supplierCode: string;
  legalName: string | null;
  tradingName: string | null;
  supplierType: string | null;
  gstRegistrationStatus: string;
  gstin: string | null;
  description: string | null;
  paymentTermType: string | null;
  creditDays: number | null;
  leadTimeDays: number | null;
  minimumOrderValue: string | number | null;
  internalNotes: string | null;
  lifecycleStatus: SupplierLifecycleStatus;
  version: number;
  duplicateWarnings: string[];
}

export interface SupplierContact {
  id: string;
  name: string;
  designation: string | null;
  email: string | null;
  phone: string | null;
  primary: boolean;
  active: boolean;
}

export interface SupplierAddress {
  id: string;
  type: string;
  line1: string;
  line2: string | null;
  city: string;
  state: string;
  postalCode: string;
  countryCode: string;
  defaultAddress: boolean;
  active: boolean;
}

export interface SupplierDetails extends SupplierSummary {
  createdAt: string;
  updatedAt: string;
  addresses: SupplierAddress[];
  contacts: SupplierContact[];
}

export interface SupplierPage {
  content: SupplierSummary[];
  page: number;
  size: number;
  totalElements: number;
}

export interface SupplierQuery {
  search?: string;
  lifecycleStatus?: SupplierLifecycleStatus | '';
  gstin?: string;
  page?: number;
  size?: number;
}

export interface SupplierWrite {
  legalName: string | null; tradingName: string | null; supplierType: string | null;
  gstRegistrationStatus: string; gstin: string | null; description: string | null;
  paymentTermType: string | null; creditDays: number | null; leadTimeDays: number | null;
  minimumOrderValue: string | null; internalNotes: string | null; expectedVersion?: number;
}
export interface VersionCommand { expectedVersion: number; reason: string }
export interface ContactWrite { name: string; designation: string | null; email: string | null; phone: string | null; primary: boolean }
export interface AddressWrite { type: string; line1: string; line2: string | null; city: string; state: string; postalCode: string; defaultAddress: boolean }
export interface SupplierHistory { id: string; status?: string; decision?: string; reason: string; createdAt: string; actorId?: string }
export interface SupplierAmendmentHistory { id: string; amendmentId: string; actorId: string; action: string; reason: string; occurredAt: string; beforeValues: string | null; afterValues: string | null }
export interface SupplierApprovalHistory { id: string; submittedVersion: number; makerId: string; reviewerId: string | null; decision: string; reason: string | null; occurredAt: string }
export interface SupplierOffer {
  id: string; supplierId: string; supplierCode: string; supplierName: string; productId: string;
  productSku: string; productName: string; purchaseUnit: string; conversionFactor: string;
  supplierProductCode?: string | null; supplierProductDescription?: string | null;
  minimumOrderQuantity: string; orderIncrement: string; leadTimeDays: number | null;
  effectiveLeadTimeDays: number | null; lifecycleStatus: string; currentQuotationId: string | null; version: number;
}
export interface OfferPage { content: SupplierOffer[]; page: number; size: number; totalElements: number }
export interface Quotation {
  id: string; offerId: string; quotationVersion: number; supplierReference: string | null;
  pricePerPurchaseUnit: string; currency: string; priceBasis: string; purchaseUnit: string;
  conversionFactor: string; effectiveFrom: string; expiresAt: string | null; effectiveTo: string | null;
  status: string; expired: boolean; commercialNotes: string | null; reason: string;
}
export interface Eligibility { offerId: string; eligible: boolean; blockers: { code: string; message: string }[]; purchaseUnit: string; conversionFactor: string; minimumOrderQuantity: string; orderIncrement: string; effectiveLeadTimeDays: number | null }
export interface Recommendation { requiredBaseQuantity: string; recommendedPurchaseQuantity: string; purchaseUnit: string; conversionFactor: string; resultingBaseQuantity: string; additionalBaseQuantity: string }
export interface PreferredOffer { productId: string; selectedOfferId: string | null; persistedSelection: boolean; selectionActive: boolean; effective: boolean; blocker: string | null; selectionVersion: number; offer: SupplierOffer | null }
