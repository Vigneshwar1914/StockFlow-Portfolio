package com.stockflow.sales;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Single-currency sales totals; prices are tax-exclusive snapshots. */
public final class SalesOrderCalculations {
    private SalesOrderCalculations() { }

    public static LineAmounts line(BigDecimal quantity, BigDecimal unitPrice, BigDecimal discountPercent, BigDecimal gstRate) {
        if (quantity == null || unitPrice == null || discountPercent == null || gstRate == null
                || quantity.signum() <= 0 || unitPrice.signum() < 0 || discountPercent.signum() < 0
                || discountPercent.compareTo(new BigDecimal("100")) > 0 || gstRate.signum() < 0
                || gstRate.compareTo(new BigDecimal("100")) > 0) throw new IllegalArgumentException("Invalid sales line values.");
        BigDecimal gross = quantity.multiply(unitPrice);
        BigDecimal net = gross.multiply(BigDecimal.ONE.subtract(discountPercent.movePointLeft(2))).setScale(2, RoundingMode.HALF_UP);
        BigDecimal tax = net.multiply(gstRate.movePointLeft(2)).setScale(2, RoundingMode.HALF_UP);
        return new LineAmounts(net, tax, net.add(tax));
    }

    public static Totals total(List<LineAmounts> lines) {
        BigDecimal net=BigDecimal.ZERO, tax=BigDecimal.ZERO;
        for (LineAmounts line:lines) { net=net.add(line.netAmount()); tax=tax.add(line.taxAmount()); }
        return new Totals(net.setScale(2,RoundingMode.HALF_UP),tax.setScale(2,RoundingMode.HALF_UP));
    }
    public record LineAmounts(BigDecimal netAmount,BigDecimal taxAmount,BigDecimal totalAmount) { }
    public record Totals(BigDecimal netAmount,BigDecimal taxAmount) { public BigDecimal totalAmount(){return netAmount.add(taxAmount);} }
}
