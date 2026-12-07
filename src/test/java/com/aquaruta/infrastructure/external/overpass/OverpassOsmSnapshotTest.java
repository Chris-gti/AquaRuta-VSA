package com.aquaruta.infrastructure.external.overpass;

import com.aquaruta.application.service.MapIngestionService;
import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.domain.model.RoutePath;
import com.aquaruta.domain.repository.RoadEdgeRepositoryPort;
import com.aquaruta.domain.repository.RoadNodeRepositoryPort;
import com.aquaruta.domain.strategy.FloodResilientRiskStrategy;
import com.aquaruta.infrastructure.config.OverpassProperties;
import com.aquaruta.infrastructure.external.elevation.ElevationService;
import com.aquaruta.infrastructure.graph.AStarRoutingEngine;
import com.aquaruta.infrastructure.graph.RoadNetworkGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class OverpassOsmSnapshotTest {

    @Test
    @DisplayName("Snapshot local villahermosa-osm.json debe parsear cientos/miles de nodos y conectar Centro con Gaviotas por el puente real")
    void testLocalOsmSnapshotParsesAndRoutesCentroToGaviotas() {
        OverpassProperties properties = new OverpassProperties();
        OverpassApiClient client = new OverpassApiClient(
                new RestTemplate(),
                new ElevationService(),
                properties,
                new ObjectMapper(),
                new DefaultResourceLoader()
        );

        OverpassApiClient.IngestedGraphData data = client.loadFromSnapshot();
        assertNotNull(data, "El snapshot local debe cargarse correctamente");
        assertEquals(GraphDataSource.OSM_SNAPSHOT, data.source());
        assertTrue(data.nodes().size() >= 1000, "Se esperaban >= 1000 nodos reales, obtenidos: " + data.nodes().size());
        assertTrue(data.edges().size() >= 1000, "Se esperaban >= 1000 aristas reales, obtenidas: " + data.edges().size());

        RoadNetworkGraph graph = new RoadNetworkGraph();
        graph.replaceGraph(data.nodes(), data.edges(), data.source());

        AStarRoutingEngine engine = new AStarRoutingEngine(graph);
        // Zona Luz / Centro (17.9890, -92.9250) -> Gaviotas Norte (17.9835, -92.9090)
        Optional<RoutePath> pathOpt = engine.findShortestPath(
                17.9890, -92.9250,
                17.9835, -92.9090,
                new FloodResilientRiskStrategy(),
                Collections.emptyList(),
                Collections.emptyList()
        );

        assertTrue(pathOpt.isPresent(), "Debe existir conectividad real entre Zona Luz/Centro y Gaviotas Norte");
        RoutePath path = pathOpt.get();
        assertTrue(path.nodeIds().size() >= 10,
                "La polilínea debe conservar nodos intermedios reales de calles y puente, nodos=" + path.nodeIds().size());
        assertTrue(path.totalDistanceMeters() > 1000.0,
                "La distancia real por calles y puente debe superar 1000 m, fue: " + path.totalDistanceMeters());
        assertEquals(0.0, path.totalRiskPenaltyScore(), 0.001,
                "En condiciones secas sin reportes no debe aplicarse penalización severa");
    }

    @Test
    @DisplayName("Fallback mínimo no debe sobrescribir PostGIS y startup con < 50 nodos debe disparar reingesta")
    void testMinimalFallbackDoesNotPoisonPostgis() {
        OverpassProperties properties = new OverpassProperties();
        properties.setOverpassUrls(List.of("http://127.0.0.1:1/unreachable"));
        properties.setOsmSnapshotPath("classpath:data/no-existe.json");

        OverpassApiClient failingClient = new OverpassApiClient(
                new RestTemplate(),
                new ElevationService(),
                properties,
                new ObjectMapper(),
                new DefaultResourceLoader()
        );

        AtomicBoolean dbMutated = new AtomicBoolean(false);
        RoadNodeRepositoryPort nodeRepo = new RoadNodeRepositoryPort() {
            @Override public RoadNode save(RoadNode node) { dbMutated.set(true); return node; }
            @Override public List<RoadNode> saveAll(List<RoadNode> nodes) { dbMutated.set(true); return nodes; }
            @Override public Optional<RoadNode> findById(Long id) { return Optional.empty(); }
            @Override public List<RoadNode> findAll() { return List.of(); }
            @Override public void deleteAll() { dbMutated.set(true); }
            @Override public long count() { return 12L; } // Simula residuo del fallback antiguo
            @Override public Optional<RoadNode> findNearestNode(double latitude, double longitude) { return Optional.empty(); }
        };

        RoadEdgeRepositoryPort edgeRepo = new RoadEdgeRepositoryPort() {
            @Override public RoadEdge save(RoadEdge edge) { dbMutated.set(true); return edge; }
            @Override public List<RoadEdge> saveAll(List<RoadEdge> edges) { dbMutated.set(true); return edges; }
            @Override public Optional<RoadEdge> findById(String id) { return Optional.empty(); }
            @Override public List<RoadEdge> findAll() { return List.of(); }
            @Override public List<RoadEdge> findBySourceNodeId(Long sourceNodeId) { return List.of(); }
            @Override public void deleteAll() { dbMutated.set(true); }
            @Override public long count() { return 14L; }
        };

        RoadNetworkGraph graph = new RoadNetworkGraph();
        MapIngestionService service = new MapIngestionService(
                failingClient, nodeRepo, edgeRepo, graph, new TransactionTemplate());

        service.initializeOnStartup();

        assertFalse(dbMutated.get(), "El fallback mínimo nunca debe eliminar ni sobrescribir PostGIS");
        assertEquals(GraphDataSource.FALLBACK_MINIMAL, graph.getDataSource());
        assertEquals(12, graph.getVertexCount());
    }
}
