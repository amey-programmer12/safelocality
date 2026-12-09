package com.safelocality.repository;

import com.safelocality.entity.PublicReview;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PublicReviewRepository extends JpaRepository<PublicReview, Long> {

    List<PublicReview> findByLocalityIdOrderByCreatedAtDesc(Long localityId);

    List<PublicReview> findByLocalityIdInOrderByCreatedAtDesc(List<Long> localityIds);
}
