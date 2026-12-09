package com.safelocality.repository;

import com.safelocality.entity.Locality;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface LocalityRepository extends JpaRepository<Locality, Long> {

    Optional<Locality> findByNameIgnoreCaseAndCityIgnoreCase(String name, String city);

    List<Locality> findByCityIgnoreCase(String city);

    List<Locality> findByParentAreaIgnoreCaseAndCityIgnoreCase(String parentArea, String city);

    @Query("""
            SELECT l FROM Locality l
            WHERE LOWER(l.city) = LOWER(:city)
              AND (LOWER(l.name) = LOWER(:name)
                   OR LOWER(l.parentArea) = LOWER(:name)
                   OR LOWER(l.name) = LOWER(:parentArea))
            """)
    List<Locality> findRelatedByHierarchy(
            @Param("name") String name,
            @Param("parentArea") String parentArea,
            @Param("city") String city
    );
}
