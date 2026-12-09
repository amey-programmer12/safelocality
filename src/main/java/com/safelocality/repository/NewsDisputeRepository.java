package com.safelocality.repository;

import com.safelocality.entity.NewsDispute;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NewsDisputeRepository extends JpaRepository<NewsDispute, Long> {

    List<NewsDispute> findByIncidentIdOrderByCreatedAtDesc(Long incidentId);

    long countByIncidentId(Long incidentId);
}
