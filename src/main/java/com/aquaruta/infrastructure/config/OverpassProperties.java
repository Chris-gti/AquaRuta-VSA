package com.aquaruta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Propiedades configurables de ingesta OpenStreetMap / Overpass API y snapshot local.
 */
@Component
@ConfigurationProperties(prefix = "aquaruta.apis")
public class OverpassProperties {

    private List<String> overpassUrls = new ArrayList<>(List.of(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    ));

    private String overpassUserAgent = "AquaRuta-VSA/1.0 (Villahermosa Flood-Resilient Routing)";
    private String osmSnapshotPath = "classpath:data/villahermosa-osm.json";

    public List<String> getOverpassUrls() {
        return overpassUrls;
    }

    public void setOverpassUrls(List<String> overpassUrls) {
        if (overpassUrls != null && !overpassUrls.isEmpty()) {
            this.overpassUrls = new ArrayList<>(overpassUrls);
        }
    }

    public String getOverpassUserAgent() {
        return overpassUserAgent;
    }

    public void setOverpassUserAgent(String overpassUserAgent) {
        if (overpassUserAgent != null && !overpassUserAgent.isBlank()) {
            this.overpassUserAgent = overpassUserAgent;
        }
    }

    public String getOsmSnapshotPath() {
        return osmSnapshotPath;
    }

    public void setOsmSnapshotPath(String osmSnapshotPath) {
        if (osmSnapshotPath != null && !osmSnapshotPath.isBlank()) {
            this.osmSnapshotPath = osmSnapshotPath;
        }
    }
}
