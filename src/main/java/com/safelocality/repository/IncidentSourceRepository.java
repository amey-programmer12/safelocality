package com.safelocality.repository;

import com.safelocality.entity.IncidentSource;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IncidentSourceRepository extends JpaRepository<IncidentSource, Long> {

    boolean existsByIncidentIdAndSourceUrl(Long incidentId, String sourceUrl);
}
