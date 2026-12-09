package com.safelocality.entity;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "incidents")
public class Incident {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "locality_id", nullable = false, foreignKey = @ForeignKey(name = "fk_incidents_locality"))
    private Locality locality;

    @Column(name = "crime_type", nullable = false, length = 50)
    private String crimeType;

    @Column(name = "incident_date", nullable = false)
    private LocalDate incidentDate;

    @Column(name = "exact_location", length = 200)
    private String exactLocation;

    @Column(name = "summary", length = 500)
    private String summary;

    @Column(name = "source_type", nullable = false, length = 30)
    private String sourceType = "NEWS";

    @Column(name = "primary_headline", nullable = false, length = 500)
    private String primaryHeadline;

    @Column(name = "dedup_key", nullable = false, unique = true, length = 200)
    private String dedupKey;

    @Column(name = "corroboration_count", nullable = false)
    private Integer corroborationCount = 1;

    @Column(name = "verification_status", nullable = false, length = 30)
    private String verificationStatus = "SINGLE_SOURCE";

    @OneToMany(mappedBy = "incident", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("publishedDate DESC, id ASC")
    private List<IncidentSource> sources = new ArrayList<>();

    @OneToMany(mappedBy = "incident", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("createdAt DESC")
    private List<NewsDispute> disputes = new ArrayList<>();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Locality getLocality() {
        return locality;
    }

    public void setLocality(Locality locality) {
        this.locality = locality;
    }

    public String getCrimeType() {
        return crimeType;
    }

    public void setCrimeType(String crimeType) {
        this.crimeType = crimeType;
    }

    public LocalDate getIncidentDate() {
        return incidentDate;
    }

    public void setIncidentDate(LocalDate incidentDate) {
        this.incidentDate = incidentDate;
    }

    public String getExactLocation() {
        return exactLocation;
    }

    public void setExactLocation(String exactLocation) {
        this.exactLocation = exactLocation;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getPrimaryHeadline() {
        return primaryHeadline;
    }

    public void setPrimaryHeadline(String primaryHeadline) {
        this.primaryHeadline = primaryHeadline;
    }

    public String getDedupKey() {
        return dedupKey;
    }

    public void setDedupKey(String dedupKey) {
        this.dedupKey = dedupKey;
    }

    public Integer getCorroborationCount() {
        return corroborationCount;
    }

    public void setCorroborationCount(Integer corroborationCount) {
        this.corroborationCount = corroborationCount;
    }

    public String getVerificationStatus() {
        return verificationStatus;
    }

    public void setVerificationStatus(String verificationStatus) {
        this.verificationStatus = verificationStatus;
    }

    public List<IncidentSource> getSources() {
        return sources;
    }

    public void setSources(List<IncidentSource> sources) {
        this.sources = sources;
    }

    public List<NewsDispute> getDisputes() {
        return disputes;
    }

    public void setDisputes(List<NewsDispute> disputes) {
        this.disputes = disputes;
    }
}
