package com.stockflow.warehouse;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface WarehouseRepository extends JpaRepository<Warehouse,UUID> { }
