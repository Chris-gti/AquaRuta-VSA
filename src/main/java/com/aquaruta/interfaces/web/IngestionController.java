package com.aquaruta.interfaces.web;

import com.aquaruta.application.service.MapIngestionService;
import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.infrastructure.graph.RoadNetworkGraph;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Controlador REST para administración del proceso ETL y recarga del grafo.
 */
@RestController
@RequestMapping("/api/v1/ingestion")
@Tag(name = "Administración ETL", description = "Control de ingesta de OpenStreetMap y carga de grafo a RAM")
public class IngestionController {

    private final MapIngestionService ingestionService;
    private final RoadNetworkGraph roadNetworkGraph;

    public IngestionController(MapIngestionService ingestionService, RoadNetworkGraph roadNetworkGraph) {
        this.ingestionService = ingestionService;
        this.roadNetworkGraph = roadNetworkGraph;
    }

    @GetMapping("/status")
    @Operation(summary = "Consultar estado y origen real del grafo vial en memoria RAM")
    public ResponseEntity<Map<String, Object>> getStatus() {
        GraphDataSource source = roadNetworkGraph.getDataSource();
        String status = source == GraphDataSource.FALLBACK_MINIMAL ? "DEGRADED" : "READY";
        return ResponseEntity.ok(Map.of(
                "status", status,
                "source", source.name(),
                "nodesInRam", roadNetworkGraph.getVertexCount(),
                "edgesInRam", roadNetworkGraph.getEdgeCount()
        ));
    }

    @PostMapping("/reload")
    @Operation(summary = "Recargar red vial desde la base de datos a memoria RAM")
    public ResponseEntity<Map<String, Object>> reloadGraph() {
        GraphDataSource source = ingestionService.loadGraphFromDatabase();
        String status = source == GraphDataSource.FALLBACK_MINIMAL ? "DEGRADED" : "SUCCESS";
        return ResponseEntity.ok(Map.of(
                "status", status,
                "source", source.name(),
                "nodesInRam", roadNetworkGraph.getVertexCount(),
                "edgesInRam", roadNetworkGraph.getEdgeCount()
        ));
    }

    @PostMapping("/reingest")
    @Operation(summary = "Reejecutar ingesta completa desde OpenStreetMap (Overpass API / Snapshot)")
    public ResponseEntity<Map<String, Object>> reingestFromOsm() {
        GraphDataSource source = ingestionService.ingestAndPersist();
        String status = source == GraphDataSource.FALLBACK_MINIMAL ? "DEGRADED" : "SUCCESS";
        return ResponseEntity.ok(Map.of(
                "status", status,
                "source", source.name(),
                "nodesInRam", roadNetworkGraph.getVertexCount(),
                "edgesInRam", roadNetworkGraph.getEdgeCount()
        ));
    }
}
