package com.stockflow.procurement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** INR purchase-line arithmetic; GST is calculated on the discounted taxable value. */
final class PurchaseOrderCalculations {
    private static final BigDecimal HUNDRED=new BigDecimal("100");
    private static final BigDecimal ONE=BigDecimal.ONE;
    private PurchaseOrderCalculations() { }

    static LineAmounts line(BigDecimal quantity,BigDecimal quotedUnitPrice,String priceBasis,BigDecimal discountPercent,
                            BigDecimal gstPercent,BigDecimal purchaseToBaseFactor) {
        requirePositive(quantity,"Quantity"); requireNonnegative(quotedUnitPrice,"Quoted price");
        requirePercent(discountPercent,"Discount"); requirePercent(gstPercent,"GST rate");
        requirePositive(purchaseToBaseFactor,"Conversion factor");
        BigDecimal rate=gstPercent.divide(HUNDRED,12,RoundingMode.HALF_UP);
        String basis=priceBasis==null?"":priceBasis.strip().toUpperCase(java.util.Locale.ROOT);
        BigDecimal netUnit=switch(basis) {
            case "TAX_EXCLUSIVE" -> quotedUnitPrice;
            case "TAX_INCLUSIVE" -> quotedUnitPrice.divide(ONE.add(rate),12,RoundingMode.HALF_UP);
            default -> throw new IllegalArgumentException("Quotation price basis must be TAX_INCLUSIVE or TAX_EXCLUSIVE.");
        };
        BigDecimal discount=discountPercent.divide(HUNDRED,12,RoundingMode.HALF_UP);
        BigDecimal taxable=quantity.multiply(netUnit).multiply(ONE.subtract(discount));
        BigDecimal tax=taxable.multiply(rate);
        BigDecimal netRounded=money(taxable),taxRounded=money(tax);
        BigDecimal total=money(netRounded.add(taxRounded));
        BigDecimal baseCost=netUnit.multiply(ONE.subtract(discount)).divide(purchaseToBaseFactor,6,RoundingMode.HALF_UP);
        return new LineAmounts(netRounded,taxRounded,total,baseCost);
    }

    static Totals total(List<LineAmounts> lines) {
        BigDecimal net=BigDecimal.ZERO,tax=BigDecimal.ZERO,total=BigDecimal.ZERO;
        for(LineAmounts line:lines){net=net.add(line.netAmount());tax=tax.add(line.taxAmount());total=total.add(line.totalAmount());}
        return new Totals(money(net),money(tax),money(total));
    }

    private static BigDecimal money(BigDecimal value){return value.setScale(2,RoundingMode.HALF_UP);}
    private static void requirePositive(BigDecimal value,String field){if(value==null||value.signum()<=0||value.scale()>6&&value.stripTrailingZeros().scale()>6)throw new IllegalArgumentException(field+" must be positive and fit six decimal places.");}
    private static void requireNonnegative(BigDecimal value,String field){if(value==null||value.signum()<0)throw new IllegalArgumentException(field+" cannot be negative.");}
    private static void requirePercent(BigDecimal value,String field){requireNonnegative(value,field);if(value.compareTo(HUNDRED)>0)throw new IllegalArgumentException(field+" cannot exceed 100 percent.");}
    record LineAmounts(BigDecimal netAmount,BigDecimal taxAmount,BigDecimal totalAmount,BigDecimal baseUnitCost) { }
    record Totals(BigDecimal netAmount,BigDecimal taxAmount,BigDecimal totalAmount) { }
}
