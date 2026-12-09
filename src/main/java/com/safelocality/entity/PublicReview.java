package com.safelocality.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "public_reviews")
public class PublicReview {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "locality_id", nullable = false, foreignKey = @ForeignKey(name = "fk_reviews_locality"))
    private Locality locality;

    @Column(name = "issue_type", nullable = false, length = 100)
    private String issueType;

    @Column(name = "time_window", nullable = false, length = 80)
    private String timeWindow;

    @Column(name = "comment_text", nullable = false, length = 600)
    private String commentText;

    @Column(name = "helpful_votes", nullable = false)
    private Integer helpfulVotes = 0;

    @Column(name = "improved_flags", nullable = false)
    private Integer improvedFlags = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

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

    public String getIssueType() {
        return issueType;
    }

    public void setIssueType(String issueType) {
        this.issueType = issueType;
    }

    public String getTimeWindow() {
        return timeWindow;
    }

    public void setTimeWindow(String timeWindow) {
        this.timeWindow = timeWindow;
    }

    public String getCommentText() {
        return commentText;
    }

    public void setCommentText(String commentText) {
        this.commentText = commentText;
    }

    public Integer getHelpfulVotes() {
        return helpfulVotes;
    }

    public void setHelpfulVotes(Integer helpfulVotes) {
        this.helpfulVotes = helpfulVotes;
    }

    public Integer getImprovedFlags() {
        return improvedFlags;
    }

    public void setImprovedFlags(Integer improvedFlags) {
        this.improvedFlags = improvedFlags;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
