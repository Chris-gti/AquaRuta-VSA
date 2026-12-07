package com.aquaruta.infrastructure.graph;

import com.aquaruta.domain.model.GeoPoint;
import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultWeightedEdge;
import org.jgrapht.graph.DirectedWeightedMultigraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Gestor del grafo vial en memoria RAM para Villahermosa utilizando JGraphT.
 * <p>
 * Mantiene la topología vial dirigida y ponderada en memoria de forma inmutable
 * entre cargas ETL para permitir cálculos concurrentes de rutas en submilisegundos
 * mediante vistas ponderadas por petición.
 * </p>
 *
 * @author AquaRuta VSA Engineering Team
 */
@Component
public class RoadNetworkGraph {

    private static final Logger log = LoggerFactory.getLogger(RoadNetworkGraph.class);
    private static final double DEFAULT_MAX_SPEED_KMH = 80.0;
    private static final double MIN_HIERARCHY_MULTIPLIER = 0.9;

    private final DirectedWeightedMultigraph<Long, DefaultWeightedEdge> graph;
    private final Map<Long, RoadNode> nodeRegistry;
    private final Map<DefaultWeightedEdge, RoadEdge> edgeRegistry;
    private final ReentrantReadWriteLock lock;
    private double maxSpeedKmh = DEFAULT_MAX_SPEED_KMH;
    private double minBaseRiskFactor = 1.0;
    private volatile GraphDataSource dataSource = GraphDataSource.FALLBACK_MINIMAL;

    public RoadNetworkGraph() {
        this.graph = new DirectedWeightedMultigraph<>(DefaultWeightedEdge.class);
        this.nodeRegistry = new ConcurrentHashMap<>();
        this.edgeRegistry = new ConcurrentHashMap<>();
        this.lock = new ReentrantReadWriteLock();
    }

    /**
     * Limpia la estructura completa del grafo.
     */
    public void clear() {
        lock.writeLock().lock();
        try {
            clearInternal();
            log.info("Grafo vial reiniciado en memoria.");
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Reemplaza atómicamente toda la topología del grafo bajo un único bloqueo de escritura.
     */
    public void replaceGraph(List<RoadNode> nodes, List<RoadEdge> edges) {
        replaceGraph(nodes, edges, GraphDataSource.FALLBACK_MINIMAL);
    }

    /**
     * Reemplaza atómicamente toda la topología del grafo y registra el origen cartográfico.
     */
    public void replaceGraph(List<RoadNode> nodes, List<RoadEdge> edges, GraphDataSource source) {
        lock.writeLock().lock();
        try {
            clearInternal();
            if (nodes != null) {
                for (RoadNode node : nodes) {
                    addNodeInternal(node);
                }
            }
            if (edges != null) {
                for (RoadEdge edge : edges) {
                    addEdgeInternal(edge);
                }
            }
            this.dataSource = source != null ? source : GraphDataSource.FALLBACK_MINIMAL;
            log.info("Grafo vial reemplazado atómicamente en memoria ({} nodos, {} aristas, fuente={}).",
                    graph.vertexSet().size(), graph.edgeSet().size(), this.dataSource);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Agrega un nodo vial al grafo.
     */
    public void addNode(RoadNode node) {
        if (node == null) return;
        lock.writeLock().lock();
        try {
            addNodeInternal(node);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Agrega una arista al grafo con su peso base inicial.
     */
    public void addEdge(RoadEdge edge) {
        if (edge == null) return;
        lock.writeLock().lock();
        try {
            addEdgeInternal(edge);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void clearInternal() {
        edgeRegistry.clear();
        nodeRegistry.clear();
        maxSpeedKmh = DEFAULT_MAX_SPEED_KMH;
        minBaseRiskFactor = 1.0;
        List<DefaultWeightedEdge> edges = new ArrayList<>(graph.edgeSet());
        for (DefaultWeightedEdge e : edges) {
            graph.removeEdge(e);
        }
        List<Long> vertices = new ArrayList<>(graph.vertexSet());
        for (Long v : vertices) {
            graph.removeVertex(v);
        }
    }

    private void addNodeInternal(RoadNode node) {
        if (node == null) return;
        nodeRegistry.put(node.getId(), node);
        graph.addVertex(node.getId());
    }

    private void addEdgeInternal(RoadEdge edge) {
        if (edge == null) return;
        if (!graph.containsVertex(edge.getSourceNodeId()) || !graph.containsVertex(edge.getTargetNodeId())) {
            return;
        }

        registerDirectedEdge(edge);

        // Si la calle no es de sentido único (oneway=false), agregar arista en sentido inverso
        if (!edge.isOneway()) {
            RoadEdge reverseEdge = new RoadEdge(
                    edge.getId() + "_rev",
                    edge.getTargetNodeId(),
                    edge.getSourceNodeId(),
                    edge.getStreetName(),
                    edge.getHighwayType(),
                    edge.getLengthMeters(),
                    false,
                    edge.getMaxspeed(),
                    edge.getBaseRiskFactor()
            );
            registerDirectedEdge(reverseEdge);
        }
    }

    private void registerDirectedEdge(RoadEdge edge) {
        DefaultWeightedEdge jgEdge = graph.addEdge(edge.getSourceNodeId(), edge.getTargetNodeId());
        if (jgEdge != null) {
            graph.setEdgeWeight(jgEdge, edge.getCurrentDynamicWeight());
            edgeRegistry.put(jgEdge, edge);
            if (edge.getMaxspeed() > maxSpeedKmh) {
                maxSpeedKmh = edge.getMaxspeed();
            }
            if (edge.getBaseRiskFactor() > 0.0 && edge.getBaseRiskFactor() < minBaseRiskFactor) {
                minBaseRiskFactor = edge.getBaseRiskFactor();
            }
        }
    }

    /**
     * Velocidad efectiva máxima (m/s) considerando jerarquías viales y factores base,
     * utilizada para garantizar que la heurística A* sea siempre admisible.
     */
    public double getMaxEffectiveSpeedMps() {
        lock.readLock().lock();
        try {
            double maxSpeedMps = (Math.max(DEFAULT_MAX_SPEED_KMH, maxSpeedKmh) * 1000.0) / 3600.0;
            return maxSpeedMps / (MIN_HIERARCHY_MULTIPLIER * Math.min(1.0, minBaseRiskFactor));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Encuentra el nodo vial en memoria más cercano a una coordenada dada (Spatial Snapping).
     */
    public Optional<RoadNode> findNearestNode(double latitude, double longitude) {
        lock.readLock().lock();
        try {
            if (nodeRegistry.isEmpty()) {
                return Optional.empty();
            }
            GeoPoint targetPoint = new GeoPoint(latitude, longitude);
            RoadNode bestNode = null;
            double minDistance = Double.MAX_VALUE;

            for (RoadNode node : nodeRegistry.values()) {
                double dist = targetPoint.distanceTo(node.toGeoPoint());
                if (dist < minDistance) {
                    minDistance = dist;
                    bestNode = node;
                }
            }
            return Optional.ofNullable(bestNode);
        } finally {
            lock.readLock().unlock();
        }
    }

    public Graph<Long, DefaultWeightedEdge> getRawGraph() {
        return graph;
    }

    public Map<Long, RoadNode> getNodeRegistry() {
        return Collections.unmodifiableMap(nodeRegistry);
    }

    public Map<DefaultWeightedEdge, RoadEdge> getEdgeRegistry() {
        return Collections.unmodifiableMap(edgeRegistry);
    }

    public RoadNode getNode(Long id) {
        lock.readLock().lock();
        try {
            return nodeRegistry.get(id);
        } finally {
            lock.readLock().unlock();
        }
    }

    public RoadEdge getRoadEdge(DefaultWeightedEdge edge) {
        lock.readLock().lock();
        try {
            return edgeRegistry.get(edge);
        } finally {
            lock.readLock().unlock();
        }
    }

    public int getVertexCount() {
        lock.readLock().lock();
        try {
            return graph.vertexSet().size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public int getEdgeCount() {
        lock.readLock().lock();
        try {
            return graph.edgeSet().size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public GraphDataSource getDataSource() {
        return dataSource;
    }

    public ReentrantReadWriteLock.ReadLock readLock() {
        return lock.readLock();
    }
}
