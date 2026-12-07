package com.aquaruta.infrastructure.graph;

import com.aquaruta.domain.model.RoadNode;
import org.jgrapht.alg.interfaces.AStarAdmissibleHeuristic;

import java.util.Map;

/**
 * Heurística admisible y consistente para el algoritmo A* sobre la red vial de Villahermosa.
 * <p>
 * Calcula la distancia ortodrómica (Haversine) entre el nodo actual y el nodo objetivo,
 * dividiéndola por la velocidad efectiva máxima del grafo (considerando velocidad máxima
 * reglamentaria y factores de jerarquía vial como 0.9 en vías primarias/trunk).
 * Al subestimar consistentemente el costo real de viaje, garantiza la admisibilidad
 * matemática de A* y la obtención de la ruta óptima.
 * </p>
 *
 * @author AquaRuta VSA Engineering Team
 */
public class GeoDistanceHeuristic implements AStarAdmissibleHeuristic<Long> {

    private static final double DEFAULT_MAX_EFFECTIVE_SPEED_MPS = ((120.0 * 1000.0) / 3600.0) / 0.9;
    private final Map<Long, RoadNode> nodeRegistry;
    private final double maxEffectiveSpeedMps;

    public GeoDistanceHeuristic(Map<Long, RoadNode> nodeRegistry) {
        this(nodeRegistry, DEFAULT_MAX_EFFECTIVE_SPEED_MPS);
    }

    public GeoDistanceHeuristic(Map<Long, RoadNode> nodeRegistry, double maxEffectiveSpeedMps) {
        this.nodeRegistry = nodeRegistry;
        this.maxEffectiveSpeedMps = maxEffectiveSpeedMps > 0.0 ? maxEffectiveSpeedMps : DEFAULT_MAX_EFFECTIVE_SPEED_MPS;
    }

    @Override
    public double getCostEstimate(Long sourceNodeId, Long targetNodeId) {
        RoadNode source = nodeRegistry.get(sourceNodeId);
        RoadNode target = nodeRegistry.get(targetNodeId);

        if (source == null || target == null) {
            return 0.0;
        }

        double distanceMeters = source.toGeoPoint().distanceTo(target.toGeoPoint());
        // Tiempo mínimo teórico en segundos
        return distanceMeters / maxEffectiveSpeedMps;
    }
}
