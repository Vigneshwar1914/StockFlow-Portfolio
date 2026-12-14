package com.stockflow.supplier;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class SupplierOfferController {
    private final SupplierOfferService offers;
    SupplierOfferController(SupplierOfferService offers) { this.offers=offers; }

    @PostMapping("/supplier-offers")
    ResponseEntity<SupplierOfferService.OfferResponse> create(@AuthenticationPrincipal Jwt actor,@Valid @RequestBody CreateOfferRequest body) {
        var result=offers.create(actor,body.command());
        return ResponseEntity.created(URI.create("/api/supplier-offers/"+result.id())).body(result);
    }

    @GetMapping("/supplier-offers")
    SupplierOfferService.OfferPage search(@AuthenticationPrincipal Jwt actor,@RequestParam(required=false) String query,@RequestParam(required=false) UUID supplierId,
                                          @RequestParam(required=false) UUID productId,@RequestParam(required=false) String status,
                                          @RequestParam(defaultValue="0") Integer page,@RequestParam(defaultValue="25") Integer size) {
        return offers.search(actor,query,supplierId,productId,status,page,size);
    }

    @GetMapping("/supplier-offers/{id}") SupplierOfferService.OfferResponse get(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return offers.get(actor,id); }

    @PutMapping("/supplier-offers/{id}") SupplierOfferService.OfferResponse update(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody UpdateOfferRequest body) {
        return offers.update(actor,id,body.command());
    }

    @PostMapping("/supplier-offers/{id}/activate") SupplierOfferService.OfferResponse activate(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionRequest body) {
        return offers.activate(actor,id,new SupplierOfferService.VersionedReason(body.expectedVersion(),body.reason()));
    }

    @PostMapping("/supplier-offers/{id}/deactivate") SupplierOfferService.OfferResponse deactivate(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionRequest body) {
        return offers.deactivate(actor,id,new SupplierOfferService.VersionedReason(body.expectedVersion(),body.reason()));
    }

    @PutMapping("/supplier-offers/{id}/quotation") SupplierOfferService.QuotationResponse replaceQuotation(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody QuotationRequest body) {
        return offers.replaceQuotation(actor,id,new SupplierOfferService.QuotationInput(body.supplierReference(),body.pricePerPurchaseUnit(),body.priceBasis(),body.expiresAt(),body.commercialNotes(),body.expectedOfferVersion(),body.reason()));
    }

    @PostMapping("/supplier-offers/{id}/quotation/withdraw") SupplierOfferService.QuotationResponse withdrawQuotation(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionRequest body) {
        return offers.withdrawQuotation(actor,id,new SupplierOfferService.VersionedReason(body.expectedVersion(),body.reason()));
    }

    @GetMapping("/supplier-offers/{id}/quotation") SupplierOfferService.QuotationResponse currentQuotation(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return offers.currentQuotation(actor,id); }
    @GetMapping("/supplier-offers/{id}/quotation-history") java.util.List<SupplierOfferService.QuotationResponse> quotationHistory(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return offers.quotationHistory(actor,id); }

    @PutMapping("/products/{productId}/preferred-offer") SupplierOfferService.PreferredOfferResponse setPreferred(@AuthenticationPrincipal Jwt actor,@PathVariable UUID productId,@Valid @RequestBody PreferredRequest body) {
        return offers.setPreferred(actor,productId,new SupplierOfferService.PreferredInput(body.offerId(),body.expectedSelectionVersion(),body.reason()));
    }

    @PostMapping("/products/{productId}/preferred-offer/remove") SupplierOfferService.PreferredOfferResponse removePreferred(@AuthenticationPrincipal Jwt actor,@PathVariable UUID productId,@Valid @RequestBody VersionRequest body) {
        return offers.removePreferred(actor,productId,new SupplierOfferService.VersionedReason(body.expectedVersion(),body.reason()));
    }

    @GetMapping("/products/{productId}/preferred-offer") SupplierOfferService.PreferredOfferResponse preferred(@AuthenticationPrincipal Jwt actor,@PathVariable UUID productId) { return offers.preferred(actor,productId); }

    @PostMapping("/supplier-offers/{id}/purchase-quantity") SupplierOfferService.PurchaseRecommendation recommend(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody QuantityRequest body) {
        return offers.recommend(actor,id,body.requiredBaseQuantity());
    }

    @PostMapping("/supplier-offers/{id}/eligibility") SupplierOfferService.OfferEligibility eligibility(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody QuantityRequest body) {
        return offers.evaluate(actor,id,body.requiredBaseQuantity());
    }

    record CreateOfferRequest(@NotNull UUID supplierId,@NotNull UUID productId,@NotBlank @Size(max=3) String purchaseUnitCode,
                              @Size(max=100) String supplierProductCode,@Size(max=1000) String supplierProductDescription,
                              @NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal minimumOrderQuantity,
                              @NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal orderIncrement,@PositiveOrZero Integer leadTimeDays) {
        SupplierOfferService.CreateOfferInput command() { return new SupplierOfferService.CreateOfferInput(supplierId,productId,purchaseUnitCode,supplierProductCode,supplierProductDescription,minimumOrderQuantity,orderIncrement,leadTimeDays); }
    }
    record UpdateOfferRequest(@NotBlank @Size(max=3) String purchaseUnitCode,@Size(max=100) String supplierProductCode,
                              @Size(max=1000) String supplierProductDescription,@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal minimumOrderQuantity,
                              @NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal orderIncrement,@PositiveOrZero Integer leadTimeDays,
                              @NotNull Long expectedVersion,@NotBlank @Size(max=1000) String reason) {
        SupplierOfferService.UpdateOfferInput command() { return new SupplierOfferService.UpdateOfferInput(purchaseUnitCode,supplierProductCode,supplierProductDescription,minimumOrderQuantity,orderIncrement,leadTimeDays,expectedVersion,reason); }
    }
    record VersionRequest(@NotNull Long expectedVersion,@NotBlank @Size(max=1000) String reason) { }
    record QuotationRequest(@Size(max=120) String supplierReference,@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal pricePerPurchaseUnit,
                            @NotBlank String priceBasis,Instant expiresAt,@Size(max=2000) String commercialNotes,
                            @NotNull Long expectedOfferVersion,@NotBlank @Size(max=1000) String reason) { }
    record PreferredRequest(@NotNull UUID offerId,@NotNull @PositiveOrZero Long expectedSelectionVersion,@NotBlank @Size(max=1000) String reason) { }
    record QuantityRequest(@NotNull @Positive @Digits(integer=13,fraction=6) BigDecimal requiredBaseQuantity) { }
}
