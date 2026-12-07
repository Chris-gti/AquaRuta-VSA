package com.aquaruta.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Entidad de dominio que representa una célula o cuadrante meteorológico
 * dentro de la malla urbana de Villahermosa Centro.
 *
 * @author AquaRuta VSA Engineering Team
 */
public class WeatherCell {

    private final String id;
    private final String name;
    private final double centerLat;
    private final double centerLon;
    private final Double minLat;
    private final Double minLon;
    private final Double maxLat;
    private final Double maxLon;
    private double precipitationMmH;
    private Instant lastUpdated;

    public WeatherCell(String id, String name, double centerLat, double centerLon, double precipitationMmH, Instant lastUpdated) {
        this(id, name, centerLat, centerLon, precipitationMmH, lastUpdated, null, null, null, null);
    }

    public WeatherCell(String id, String name, double centerLat, double centerLon, double precipitationMmH,
                       Instant lastUpdated, Double minLat, Double minLon, Double maxLat, Double maxLon) {
        this.id = Objects.requireNonNull(id, "El ID de la célula meteorológica no puede ser nulo");
        this.name = Objects.requireNonNull(name, "El nombre de la célula no puede ser nulo");
        this.centerLat = centerLat;
        this.centerLon = centerLon;
        this.precipitationMmH = Math.max(0.0, precipitationMmH);
        this.lastUpdated = lastUpdated != null ? lastUpdated : Instant.now();
        this.minLat = minLat;
        this.minLon = minLon;
        this.maxLat = maxLat;
        this.maxLon = maxLon;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public double getCenterLat() {
        return centerLat;
    }

    public double getCenterLon() {
        return centerLon;
    }

    public double getPrecipitationMmH() {
        return precipitationMmH;
    }

    public void setPrecipitationMmH(double precipitationMmH) {
        this.precipitationMmH = Math.max(0.0, precipitationMmH);
        this.lastUpdated = Instant.now();
    }

    public Instant getLastUpdated() {
        return lastUpdated;
    }

    public Double getMinLat() {
        return minLat;
    }

    public Double getMinLon() {
        return minLon;
    }

    public Double getMaxLat() {
        return maxLat;
    }

    public Double getMaxLon() {
        return maxLon;
    }

    /**
     * Indica si la coordenada dada cae dentro de los límites espaciales de la célula.
     */
    public boolean covers(double lat, double lon) {
        if (minLat == null || minLon == null || maxLat == null || maxLon == null) {
            return false;
        }
        return lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
    }

    public GeoPoint toCenterGeoPoint() {
        return new GeoPoint(centerLat, centerLon);
    }
}
