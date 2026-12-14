package com.stockflow.catalogue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/products")
class ProductCommercialController {
    private final ProductCommercialService commercial;
    ProductCommercialController(ProductCommercialService commercial) { this.commercial = commercial; }

    @GetMapping("/{id}/commercial")
    ProductCommercialService.CommercialResponse get(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
        return commercial.get(actor,id);
    }

    @PutMapping("/{id}/commercial/purchase-reference-cost")
    ProductCommercialService.CommercialResponse cost(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody PriceRequest body) {
        return commercial.setPrice(actor,id,new ProductCommercialService.PriceCommand(body.value(),body.expectedVersion(),body.reason()),"PURCHASE_REFERENCE_COST");
    }

    @PutMapping("/{id}/commercial/standard-selling-price")
    ProductCommercialService.CommercialResponse selling(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody PriceRequest body) {
        return commercial.setPrice(actor,id,new ProductCommercialService.PriceCommand(body.value(),body.expectedVersion(),body.reason()),"STANDARD_SELLING_PRICE");
    }

    @GetMapping("/{id}/commercial/price-history")
    List<ProductCommercialService.PriceHistory> priceHistory(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return commercial.priceHistory(actor,id); }

    @PutMapping("/{id}/barcode")
    ProductCommercialService.CommercialResponse barcode(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody BarcodeRequest body) {
        return commercial.setBarcode(actor,id,new ProductCommercialService.BarcodeCommand(body.type(),body.value(),body.expectedVersion(),body.reason()));
    }

    @DeleteMapping("/{id}/barcode")
    ProductCommercialService.CommercialResponse removeBarcode(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody VersionReasonRequest body) {
        return commercial.setBarcode(actor,id,new ProductCommercialService.BarcodeCommand(null,null,body.expectedVersion(),body.reason()));
    }

    @GetMapping("/barcode-lookup")
    ProductCommercialService.BarcodeLookup lookup(@AuthenticationPrincipal Jwt actor,@RequestParam String type,@RequestParam String value) { return commercial.lookupBarcode(actor,type,value); }

    @GetMapping("/{id}/conversions")
    List<ProductCommercialService.ConversionResponse> conversions(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return commercial.conversions(actor,id); }

    @PostMapping("/{id}/conversions")
    @ResponseStatus(HttpStatus.CREATED)
    ProductCommercialService.ConversionResponse createConversion(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody ConversionRequest body) {
        return commercial.createConversion(actor,id,new ProductCommercialService.ConversionCommand(body.alternativeUnit(),body.factor(),true,body.expectedProductVersion(),null,body.reason()));
    }

    @PutMapping("/{id}/conversions/{conversionId}")
    ProductCommercialService.ConversionResponse reviseConversion(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@PathVariable UUID conversionId,@Valid @RequestBody ConversionRequest body) {
        return commercial.updateConversion(actor,id,conversionId,new ProductCommercialService.ConversionCommand(body.alternativeUnit(),body.factor(),true,body.expectedProductVersion(),body.expectedConversionVersion(),body.reason()),false);
    }

    @PatchMapping("/{id}/conversions/{conversionId}/enabled")
    ProductCommercialService.ConversionResponse enableConversion(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@PathVariable UUID conversionId,@Valid @RequestBody ConversionEnabledRequest body) {
        return commercial.updateConversion(actor,id,conversionId,new ProductCommercialService.ConversionCommand(null,null,body.enabled(),body.expectedProductVersion(),body.expectedConversionVersion(),body.reason()),true);
    }

    @PutMapping("/{id}/tax-classification")
    ProductCommercialService.CommercialResponse tax(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id,@Valid @RequestBody TaxRequest body) {
        return commercial.setTax(actor,id,new ProductCommercialService.TaxCommand(body.treatment(),body.rate(),body.hsn(),body.expectedVersion(),body.reason()));
    }

    @GetMapping("/{id}/configuration-history")
    List<Map<String,Object>> configurationHistory(@AuthenticationPrincipal Jwt actor,@PathVariable UUID id) { return commercial.configurationHistory(actor,id); }

    record PriceRequest(String value,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=2000) String reason) { }
    record BarcodeRequest(String type,String value,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=2000) String reason) { }
    record VersionReasonRequest(@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=2000) String reason) { }
    record TaxRequest(@NotBlank String treatment,String rate,String hsn,@NotNull @PositiveOrZero Long expectedVersion,@NotBlank @Size(max=2000) String reason) { }
    record ConversionRequest(@NotBlank @Size(max=3) String alternativeUnit,@NotBlank String factor,
                             @NotNull @PositiveOrZero Long expectedProductVersion,Long expectedConversionVersion,
                             @NotBlank @Size(max=2000) String reason) { }
    record ConversionEnabledRequest(@NotNull Boolean enabled,@NotNull @PositiveOrZero Long expectedProductVersion,
                                    @NotNull @PositiveOrZero Long expectedConversionVersion,@NotBlank @Size(max=2000) String reason) { }
}
