-- =============================================================================
-- SafeLocality Database Schema (MySQL 8+ / MySQL Workbench)
-- Zero Fake Data Architecture: Normalized tables for localities, deduplicated
-- incidents, multi-newspaper sources, local disputes, and public reviews.
-- =============================================================================

CREATE DATABASE IF NOT EXISTS safelocality_db
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE safelocality_db;

-- 1. Localities (exact coordinates, GeoJSON polygon, police jurisdiction & cache timestamp)
CREATE TABLE IF NOT EXISTS localities (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    parent_area VARCHAR(150) NULL,
    city VARCHAR(100) NOT NULL,
    state VARCHAR(100) NULL,
    latitude DECIMAL(10, 7) NOT NULL,
    longitude DECIMAL(10, 7) NOT NULL,
    boundary_geojson LONGTEXT NULL,
    police_station VARCHAR(150) NULL,
    last_fetched_at TIMESTAMP NULL,
    UNIQUE KEY uk_locality_name_city (name, city),
    INDEX idx_localities_city (city),
    INDEX idx_localities_parent_city (parent_area, city),
    INDEX idx_localities_lat_lng (latitude, longitude)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Deduplicated Real-World Incidents (with AI-extracted location & summary)
CREATE TABLE IF NOT EXISTS incidents (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    locality_id BIGINT NOT NULL,
    crime_type VARCHAR(50) NOT NULL,
    incident_date DATE NOT NULL,
    exact_location VARCHAR(200) NULL,
    summary VARCHAR(500) NULL,
    source_type VARCHAR(30) NOT NULL DEFAULT 'NEWS',
    primary_headline VARCHAR(500) NOT NULL,
    dedup_key VARCHAR(200) NOT NULL,
    corroboration_count INT NOT NULL DEFAULT 1,
    verification_status VARCHAR(30) NOT NULL DEFAULT 'SINGLE_SOURCE',
    UNIQUE KEY uk_incidents_dedup_key (dedup_key),
    INDEX idx_incidents_locality_date (locality_id, incident_date DESC),
    INDEX idx_incidents_status (verification_status),
    CONSTRAINT fk_incidents_locality
        FOREIGN KEY (locality_id) REFERENCES localities(id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Multi-Newspaper Coverage per Incident (preserves every article URL)
CREATE TABLE IF NOT EXISTS incident_sources (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    incident_id BIGINT NOT NULL,
    publisher VARCHAR(150) NOT NULL,
    headline VARCHAR(500) NOT NULL,
    source_url VARCHAR(1000) NOT NULL,
    published_date DATE NULL,
    UNIQUE KEY uk_incident_source_url (incident_id, source_url(255)),
    INDEX idx_sources_incident (incident_id),
    CONSTRAINT fk_sources_incident
        FOREIGN KEY (incident_id) REFERENCES incidents(id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Layer-3 Local Resident Disputes & Fact-Check Flags
CREATE TABLE IF NOT EXISTS news_disputes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    incident_id BIGINT NOT NULL,
    reason VARCHAR(100) NOT NULL,
    details VARCHAR(500) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_disputes_incident (incident_id),
    CONSTRAINT fk_disputes_incident
        FOREIGN KEY (incident_id) REFERENCES incidents(id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. Public Resident Reviews (Strictly Separate Track from Official/News Counts)
CREATE TABLE IF NOT EXISTS public_reviews (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    locality_id BIGINT NOT NULL,
    issue_type VARCHAR(100) NOT NULL,
    time_window VARCHAR(80) NOT NULL,
    comment_text VARCHAR(600) NOT NULL,
    helpful_votes INT NOT NULL DEFAULT 0,
    improved_flags INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_reviews_locality_created (locality_id, created_at DESC),
    CONSTRAINT fk_reviews_locality
        FOREIGN KEY (locality_id) REFERENCES localities(id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
