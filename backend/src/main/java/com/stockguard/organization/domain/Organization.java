package com.stockguard.organization.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Tenant boundary organization entity mapping the {@code organizations} table.
 */
@Entity
@Table(name = "organizations")
public class Organization {

    public static final String DEFAULT_CURRENCY = "INR";
    public static final String DEFAULT_TIMEZONE = "Asia/Kolkata";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "default_currency", nullable = false, length = 3)
    private String defaultCurrency = DEFAULT_CURRENCY;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone = DEFAULT_TIMEZONE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Organization() {
        // JPA requirement
    }

    public Organization(UUID id, String name, Instant createdAt, Instant updatedAt) {
        this(id, name, DEFAULT_CURRENCY, DEFAULT_TIMEZONE, createdAt, updatedAt);
    }

    public Organization(
            UUID id,
            String name,
            String defaultCurrency,
            String timezone,
            Instant createdAt,
            Instant updatedAt
    ) {
        if (id == null) {
            throw new IllegalArgumentException("Organization ID must not be null");
        }
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Organization name must not be blank");
        }
        this.id = id;
        this.name = name.trim();
        this.defaultCurrency = defaultCurrency != null
                ? validateAndNormalizeCurrency(defaultCurrency)
                : DEFAULT_CURRENCY;
        this.timezone = timezone != null
                ? validateAndNormalizeTimezone(timezone)
                : DEFAULT_TIMEZONE;
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : Instant.now();
    }

    public static String validateAndNormalizeCurrency(String currency) {
        if (currency == null || currency.trim().isEmpty()) {
            throw new IllegalArgumentException("defaultCurrency must not be blank");
        }
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("^[A-Z]{3}$")) {
            throw new IllegalArgumentException("defaultCurrency must be a 3-letter ISO-4217 code: " + currency);
        }
        try {
            Currency.getInstance(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported ISO-4217 currency code: " + normalized);
        }
        return normalized;
    }

    public static String validateAndNormalizeTimezone(String timezone) {
        if (timezone == null || timezone.trim().isEmpty()) {
            throw new IllegalArgumentException("timezone must not be blank");
        }
        String trimmed = timezone.trim();
        if (!ZoneId.getAvailableZoneIds().contains(trimmed)) {
            throw new IllegalArgumentException("Invalid IANA timezone identifier: " + timezone);
        }
        ZoneId.of(trimmed);
        return trimmed;
    }

    public static Organization create(String name) {
        Instant now = Instant.now();
        return new Organization(UUID.randomUUID(), name, now, now);
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Organization name must not be blank");
        }
        this.name = name.trim();
        this.updatedAt = Instant.now();
    }

    public String getDefaultCurrency() {
        return defaultCurrency;
    }

    public String getTimezone() {
        return timezone;
    }

    public void updateSettings(String defaultCurrency, String timezone) {
        this.defaultCurrency = validateAndNormalizeCurrency(defaultCurrency);
        this.timezone = validateAndNormalizeTimezone(timezone);
        this.updatedAt = Instant.now();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Organization that)) return false;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return "Organization{" +
                "id=" + id +
                ", name='" + name + '\'' +
                ", createdAt=" + createdAt +
                ", updatedAt=" + updatedAt +
                '}';
    }
}
