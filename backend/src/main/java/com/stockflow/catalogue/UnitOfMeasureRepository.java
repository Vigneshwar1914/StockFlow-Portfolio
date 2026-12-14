package com.stockflow.catalogue;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface UnitOfMeasureRepository extends JpaRepository<UnitOfMeasure, String> {
    Optional<UnitOfMeasure> findByCode(String code);
    java.util.List<UnitOfMeasure> findAllByOrderByCodeAsc();
}
