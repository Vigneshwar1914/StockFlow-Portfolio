package com.stockflow.warehouse;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

/** JPA mapping for the existing warehouse identity extended by the lifecycle module. */
@Entity
@Table(name="warehouses")
class Warehouse {
    @Id @UuidGenerator
    @Column(name="id",nullable=false,updatable=false,columnDefinition="BINARY(16)")
    private UUID id;
    @Column(name="warehouse_code",nullable=false,length=50,updatable=false)
    private String code;
    @Column(name="name",nullable=false,length=150)
    private String name;
    @Enumerated(EnumType.STRING)
    @Column(name="lifecycle_status",nullable=false,length=16)
    private WarehouseLifecycleStatus lifecycleStatus;
    @CreationTimestamp @Column(name="created_at",nullable=false,updatable=false)
    private Instant createdAt;
    @UpdateTimestamp @Column(name="updated_at",nullable=false)
    private Instant updatedAt;
    @Version @Column(name="version",nullable=false)
    private Long version;
    protected Warehouse() { }
}
