package com.safelocality.repository;

import com.safelocality.entity.Incident;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface IncidentRepository extends JpaRepository<Incident, Long> {

    Optional<Incident> findByDedupKey(String dedupKey);

    @EntityGraph(attributePaths = {"sources", "locality"})
    List<Incident> findByLocalityIdOrderByIncidentDateDescIdDesc(Long localityId);

    @EntityGraph(attributePaths = {"sources", "locality"})
    List<Incident> findByLocalityIdInOrderByIncidentDateDescIdDesc(List<Long> localityIds);
}
