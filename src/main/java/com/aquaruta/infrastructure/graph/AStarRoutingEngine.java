package com.aquaruta.infrastructure.graph;

import com.aquaruta.domain.model.CitizenReport;
import com.aquaruta.domain.model.GeoPoint;
import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.domain.model.RoutePath;
import com.aquaruta.domain.model.WeatherCell;
import com.aquaruta.domain.strategy.FloodResilientRiskStrategy;
import com.aquaruta.domain.strategy.NormalWeatherRiskStrategy;
import com.aquaruta.domain.strategy.RiskCalculationStrategy;
import org.jgrapht.Graph;
import org.jgrapht.GraphPath;
import org.jgrapht.alg.shortestpath.AStarShortestPath;
import org.jgrapht.graph.AsWeightedGraph;
import org.jgrapht.graph.DefaultWeightedEdge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Motor de enrutamiento resiliente a inundaciones basado en el algoritmo A* de JGraphT.
 * <p>
 * Emplea una vista ponderada por petición ({@link AsWeightedGraph}) sobre el grafo
 * topológico inmutable, evitando condiciones de carrera entre solicitudes concurrentes.
 * </p>
 *
 * @author AquaRuta VSA Engineering Team
 */
@Service
public class AStarRoutingEngine {

    private static final Logger log = LoggerFactory.getLogger(AStarRoutingEngine.class);
    private static final double REPORT_PROXIMITY_METERS = 120.0;
    private static final double HIGH_RISK_FACTOR_THRESHOLD = 2.5;
    private static final double SATURATED_WEIGHT_THRESHOLD = 500_000.0;

    private final RoadNetworkGraph roadNetwork;

    public AStarRoutingEngine(RoadNetworkGraph roadNetwork) {
        this.roadNetwork = roadNetwork;
    }

    /**
     * Calcula la ruta óptima entre coordenadas de origen y destino evaluando los pesos
     * dinámicamente por petición sobre un snapshot inmutable del clima y reportes activos.
     */
    public Optional<RoutePath> findShortestPath(double startLat,
                                              double startLon,
                                              double endLat,
                                              double endLon,
                                              RiskCalculationStrategy strategy,
                                              List<WeatherCell> weatherCells,
                                              List<CitizenReport> activeFloodReports) {
        Objects.requireNonNull(strategy, "La estrategia de riesgo no puede ser nula");
        List<WeatherCell> weatherSnapshot = weatherCells != null ? List.copyOf(weatherCells) : Collections.emptyList();
        List<CitizenReport> reportsSnapshot = activeFloodReports != null ? List.copyOf(activeFloodReports) : Collections.emptyList();

        roadNetwork.readLock().lock();
        try {
            Optional<RoadNode> startNodeOpt = roadNetwork.findNearestNode(startLat, startLon);
            Optional<RoadNode> endNodeOpt = roadNetwork.findNearestNode(endLat, endLon);

            if (startNodeOpt.isEmpty() || endNodeOpt.isEmpty()) {
                log.warn("No se encontraron nodos viales cercanos para las coordenadas proporcionadas.");
                return Optional.empty();
            }

            RoadNode startNode = startNodeOpt.get();
            RoadNode endNode = endNodeOpt.get();

            if (startNode.getId().equals(endNode.getId())) {
                List<GeoPoint> singlePt = List.of(startNode.toGeoPoint());
                return Optional.of(new RoutePath(
                        singlePt,
                        List.of(startNode.getId()),
                        0.0,
                        0.0,
                        0.0,
                        0,
                        startNode.getElevationMsnm()
                ));
            }

            Function<DefaultWeightedEdge, Double> weightFn =
                    edge -> calculateEdgeWeight(edge, strategy, weatherSnapshot, reportsSnapshot);
            Graph<Long, DefaultWeightedEdge> weightedView =
                    new AsWeightedGraph<>(roadNetwork.getRawGraph(), weightFn, true, false);

            GeoDistanceHeuristic heuristic = new GeoDistanceHeuristic(
                    roadNetwork.getNodeRegistry(),
                    roadNetwork.getMaxEffectiveSpeedMps()
            );

            GraphPath<Long, DefaultWeightedEdge> path =
                    new AStarShortestPath<>(weightedView, heuristic).getPath(startNode.getId(), endNode.getId());
            if (path == null) {
                log.warn("No existe ruta transitable entre el nodo {} y {}", startNode.getId(), endNode.getId());
                return Optional.empty();
            }

            List<Long> vertexList = path.getVertexList();
            List<GeoPoint> coordinates = new ArrayList<>(vertexList.size());
            double totalElevation = 0.0;
            int nodeCount = 0;

            for (Long vertexId : vertexList) {
                RoadNode node = roadNetwork.getNode(vertexId);
                if (node != null) {
                    coordinates.add(node.toGeoPoint());
                    totalElevation += node.getElevationMsnm();
                    nodeCount++;
                }
            }

            double totalDistance = 0.0;
            double estimatedTimeSeconds = 0.0;
            double totalRiskPenaltySeconds = 0.0;

            for (DefaultWeightedEdge edge : path.getEdgeList()) {
                RoadEdge roadEdge = roadNetwork.getRoadEdge(edge);
                if (roadEdge != null) {
                    totalDistance += roadEdge.getLengthMeters();
                    double baseTimeSeconds = computeBaseTimeSeconds(roadEdge);
                    estimatedTimeSeconds += baseTimeSeconds;

                    double edgeWeight = weightedView.getEdgeWeight(edge);
                    totalRiskPenaltySeconds += Math.max(0.0, edgeWeight - baseTimeSeconds);
                }
            }

            int avoidedRiskStreets = countAvoidedRiskStreets(
                    strategy, startNode.getId(), endNode.getId(), path, weightedView, heuristic);

            double avgElevation = nodeCount > 0 ? (totalElevation / nodeCount) : 8.0;
            double estimatedMinutes = Math.max(1.0, Math.round((estimatedTimeSeconds / 60.0) * 10.0) / 10.0);

            RoutePath routePath = new RoutePath(
                    coordinates,
                    vertexList,
                    Math.round(totalDistance * 10.0) / 10.0,
                    estimatedMinutes,
                    Math.round(totalRiskPenaltySeconds * 10.0) / 10.0,
                    avoidedRiskStreets,
                    Math.round(avgElevation * 10.0) / 10.0
            );

            log.info("Ruta A* calculada ({}): {} nodos, {} m, {} min, penalización={} s, evitados={}, elevación prom={} msnm",
                    strategy.getStrategyName(), vertexList.size(), routePath.totalDistanceMeters(),
                    routePath.estimatedTimeMinutes(), routePath.totalRiskPenaltyScore(),
                    routePath.blockedStreetsAvoided(), routePath.averageElevationMsnm());

            return Optional.of(routePath);
        } finally {
            roadNetwork.readLock().unlock();
        }
    }

    private double calculateEdgeWeight(DefaultWeightedEdge jgEdge,
                                       RiskCalculationStrategy strategy,
                                       List<WeatherCell> weatherSnapshot,
                                       List<CitizenReport> reportsSnapshot) {
        RoadEdge roadEdge = roadNetwork.getRoadEdge(jgEdge);
        if (roadEdge == null) {
            return 1.0;
        }
        RoadNode sourceNode = roadNetwork.getNode(roadEdge.getSourceNodeId());
        RoadNode targetNode = roadNetwork.getNode(roadEdge.getTargetNodeId());

        double localPrecipitation = resolveEdgePrecipitation(sourceNode, targetNode, weatherSnapshot);
        int reportsNearby = countNearbyFloodReports(sourceNode, targetNode, reportsSnapshot);

        return strategy.calculateWeight(roadEdge, targetNode, localPrecipitation, reportsNearby);
    }

    private double resolveEdgePrecipitation(RoadNode sourceNode,
                                            RoadNode targetNode,
                                            List<WeatherCell> weatherSnapshot) {
        if (weatherSnapshot.isEmpty() || targetNode == null) {
            return 0.0;
        }
        double targetRain = resolvePointPrecipitation(targetNode.getLatitude(), targetNode.getLongitude(), weatherSnapshot);
        if (sourceNode == null) {
            return targetRain;
        }
        double midLat = (sourceNode.getLatitude() + targetNode.getLatitude()) / 2.0;
        double midLon = (sourceNode.getLongitude() + targetNode.getLongitude()) / 2.0;
        double midRain = resolvePointPrecipitation(midLat, midLon, weatherSnapshot);
        return Math.max(targetRain, midRain);
    }

    private double resolvePointPrecipitation(double lat, double lon, List<WeatherCell> weatherSnapshot) {
        double maxCoveredRain = -1.0;
        for (WeatherCell cell : weatherSnapshot) {
            if (cell.covers(lat, lon)) {
                maxCoveredRain = Math.max(maxCoveredRain, cell.getPrecipitationMmH());
            }
        }
        if (maxCoveredRain >= 0.0) {
            return maxCoveredRain;
        }

        // Fallback por proximidad cuando no hay polígonos con límites o el punto queda fuera
        GeoPoint point = new GeoPoint(lat, lon);
        WeatherCell nearest = null;
        double minDistance = Double.MAX_VALUE;
        for (WeatherCell cell : weatherSnapshot) {
            double dist = point.distanceTo(cell.toCenterGeoPoint());
            if (dist < minDistance) {
                minDistance = dist;
                nearest = cell;
            }
        }
        return nearest != null ? nearest.getPrecipitationMmH() : 0.0;
    }

    private int countNearbyFloodReports(RoadNode sourceNode,
                                        RoadNode targetNode,
                                        List<CitizenReport> reportsSnapshot) {
        if (reportsSnapshot.isEmpty() || targetNode == null) {
            return 0;
        }
        GeoPoint targetPoint = targetNode.toGeoPoint();
        GeoPoint midPoint = sourceNode != null
                ? new GeoPoint((sourceNode.getLatitude() + targetNode.getLatitude()) / 2.0,
                               (sourceNode.getLongitude() + targetNode.getLongitude()) / 2.0)
                : null;

        int count = 0;
        for (CitizenReport report : reportsSnapshot) {
            GeoPoint reportPoint = report.toGeoPoint();
            if (targetPoint.distanceTo(reportPoint) <= REPORT_PROXIMITY_METERS
                    || (midPoint != null && midPoint.distanceTo(reportPoint) <= REPORT_PROXIMITY_METERS)) {
                count++;
            }
        }
        return count;
    }

    private int countAvoidedRiskStreets(RiskCalculationStrategy strategy,
                                        Long startNodeId,
                                        Long endNodeId,
                                        GraphPath<Long, DefaultWeightedEdge> resilientPath,
                                        Graph<Long, DefaultWeightedEdge> weightedView,
                                        GeoDistanceHeuristic heuristic) {
        if (!(strategy instanceof FloodResilientRiskStrategy)) {
            return 0;
        }

        NormalWeatherRiskStrategy baselineStrategy = new NormalWeatherRiskStrategy();
        Function<DefaultWeightedEdge, Double> baselineWeightFn =
                e -> calculateEdgeWeight(e, baselineStrategy, Collections.emptyList(), Collections.emptyList());
        Graph<Long, DefaultWeightedEdge> baselineView =
                new AsWeightedGraph<>(roadNetwork.getRawGraph(), baselineWeightFn, true, false);

        GraphPath<Long, DefaultWeightedEdge> baselinePath =
                new AStarShortestPath<>(baselineView, heuristic).getPath(startNodeId, endNodeId);
        if (baselinePath == null) {
            return 0;
        }

        Set<DefaultWeightedEdge> chosenEdges = new HashSet<>(resilientPath.getEdgeList());
        int avoided = 0;
        for (DefaultWeightedEdge baseEdge : baselinePath.getEdgeList()) {
            if (!chosenEdges.contains(baseEdge)) {
                RoadEdge roadEdge = roadNetwork.getRoadEdge(baseEdge);
                if (roadEdge != null) {
                    double baseTimeSeconds = computeBaseTimeSeconds(roadEdge);
                    double riskWeight = weightedView.getEdgeWeight(baseEdge);
                    if (riskWeight >= SATURATED_WEIGHT_THRESHOLD
                            || riskWeight >= baseTimeSeconds * HIGH_RISK_FACTOR_THRESHOLD) {
                        avoided++;
                    }
                }
            }
        }
        return avoided;
    }

    private double computeBaseTimeSeconds(RoadEdge roadEdge) {
        double speedMps = (roadEdge.getMaxspeed() * 1000.0) / 3600.0;
        return roadEdge.getLengthMeters() / Math.max(5.0, speedMps);
    }
}
