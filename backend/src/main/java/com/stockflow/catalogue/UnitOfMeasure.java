package com.stockflow.catalogue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "units_of_measure")
class UnitOfMeasure {
    @Id
    @Column(name = "unit_code", nullable = false, length = 3, updatable = false)
    private String code;

    @Column(name = "display_name", nullable = false, length = 32, updatable = false)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "quantity_classification", nullable = false, length = 8, updatable = false)
    private QuantityClassification classification;

    protected UnitOfMeasure() { }

    String code() { return code; }
    String displayName() { return displayName; }
    QuantityClassification classification() { return classification; }
}
