package com.aquaruta.application.service;

import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.domain.repository.RoadEdgeRepositoryPort;
import com.aquaruta.domain.repository.RoadNodeRepositoryPort;
import com.aquaruta.infrastructure.external.overpass.OverpassApiClient;
import com.aquaruta.infrastructure.graph.RoadNetworkGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Servicio de ingesta ETL y carga de la red vial en memoria RAM.
 */
@Service
public class MapIngestionService {

    private static final Logger log = LoggerFactory.getLogger(MapIngestionService.class);
    public static final int MIN_VALID_OSM_NODES = 50;

    private final OverpassApiClient overpassClient;
    private final RoadNodeRepositoryPort nodeRepository;
    private final RoadEdgeRepositoryPort edgeRepository;
    private final RoadNetworkGraph roadNetworkGraph;
    private final TransactionTemplate transactionTemplate;

    @Value("${aquaruta.geo.bbox.min-lat:17.9650}")
    private double minLat;

    @Value("${aquaruta.geo.bbox.min-lon:-92.9650}")
    private double minLon;

    @Value("${aquaruta.geo.bbox.max-lat:18.0150}")
    private double maxLat;

    @Value("${aquaruta.geo.bbox.max-lon:-92.9050}")
    private double maxLon;

    public MapIngestionService(OverpassApiClient overpassClient,
                               RoadNodeRepositoryPort nodeRepository,
                               RoadEdgeRepositoryPort edgeRepository,
                               RoadNetworkGraph roadNetworkGraph,
                               TransactionTemplate transactionTemplate) {
        this.overpassClient = overpassClient;
        this.nodeRepository = nodeRepository;
        this.edgeRepository = edgeRepository;
        this.roadNetworkGraph = roadNetworkGraph;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Inicializa el grafo vial al arrancar la aplicación.
     * Si PostGIS está vacío o contiene un residuo del fallback mínimo (< 50 nodos),
     * dispara automáticamente la ingesta completa desde Overpass/snapshot.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void initializeOnStartup() {
        log.info("Inicializando red vial de Villahermosa en AquaRuta VSA...");
        long startTime = System.currentTimeMillis();

        long nodeCount = nodeRepository.count();
        long edgeCount = edgeRepository.count();

        if (nodeCount < MIN_VALID_OSM_NODES || edgeCount < MIN_VALID_OSM_NODES) {
            log.info("Base de datos sin cartografía OSM completa (nodos={}, tramos={}). Ejecutando ingesta...",
                    nodeCount, edgeCount);
            ingestAndPersist();
        } else {
            log.info("Cargando red vial desde PostGIS a memoria RAM ({} nodos, {} tramos)...", nodeCount, edgeCount);
            loadGraphFromDatabase();
        }

        long elapsed = System.currentTimeMillis() - startTime;
        log.info("Grafo vial listo en memoria en {} ms. (Nodos: {}, Aristas: {}, Fuente: {})",
                elapsed, roadNetworkGraph.getVertexCount(), roadNetworkGraph.getEdgeCount(),
                roadNetworkGraph.getDataSource());
    }

    /**
     * Descarga datos de OpenStreetMap (o snapshot local) fuera de la transacción de BD.
     * Si el resultado proviene del fallback mínimo (< 50 nodos), lo carga solo en RAM sin envenenar PostGIS.
     */
    public synchronized GraphDataSource ingestAndPersist() {
        OverpassApiClient.IngestedGraphData data = overpassClient.fetchRoadNetwork(minLat, minLon, maxLat, maxLon);

        if (data.source() == GraphDataSource.FALLBACK_MINIMAL || data.nodes().size() < MIN_VALID_OSM_NODES) {
            log.warn("Resultado de ingesta en modo respaldo mínimo ({} nodos). Se carga solo en RAM para proteger PostGIS.",
                    data.nodes().size());
            loadIntoMemory(data.nodes(), data.edges(), GraphDataSource.FALLBACK_MINIMAL);
            return GraphDataSource.FALLBACK_MINIMAL;
        }

        transactionTemplate.executeWithoutResult(status -> {
            edgeRepository.deleteAll();
            nodeRepository.deleteAll();
            nodeRepository.saveAll(data.nodes());
            edgeRepository.saveAll(data.edges());
        });

        loadIntoMemory(data.nodes(), data.edges(), data.source());
        return data.source();
    }

    /**
     * Carga el grafo a memoria RAM desde PostgreSQL en menos de 2 segundos.
     */
    public synchronized GraphDataSource loadGraphFromDatabase() {
        List<RoadNode> nodes = nodeRepository.findAll();
        List<RoadEdge> edges = edgeRepository.findAll();
        GraphDataSource source = nodes.size() >= MIN_VALID_OSM_NODES
                ? GraphDataSource.OSM_SNAPSHOT
                : GraphDataSource.FALLBACK_MINIMAL;
        loadIntoMemory(nodes, edges, source);
        return source;
    }

    private void loadIntoMemory(List<RoadNode> nodes, List<RoadEdge> edges, GraphDataSource source) {
        roadNetworkGraph.replaceGraph(nodes, edges, source);
    }
}
