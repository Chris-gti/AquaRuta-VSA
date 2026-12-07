package com.aquaruta.domain.model;

/**
 * Origen efectivo de la cartografía vial cargada en memoria o persistida.
 */
public enum GraphDataSource {
    OSM_LIVE,
    OSM_SNAPSHOT,
    FALLBACK_MINIMAL
}
