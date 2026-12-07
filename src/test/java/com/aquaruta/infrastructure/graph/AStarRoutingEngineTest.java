package com.aquaruta.infrastructure.graph;

import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.domain.model.RoutePath;
import com.aquaruta.domain.model.WeatherCell;
import com.aquaruta.domain.strategy.FloodResilientRiskStrategy;
import com.aquaruta.domain.strategy.NormalWeatherRiskStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class AStarRoutingEngineTest {

    private RoadNetworkGraph roadNetwork;
    private AStarRoutingEngine routingEngine;

    @BeforeEach
    void setUp() {
        roadNetwork = new RoadNetworkGraph();
        routingEngine = new AStarRoutingEngine(roadNetwork);

        // Nodos: Origen (1) -> Destino (4)
        // Camino A (Bajo, directo): 1 -> 2 -> 4 (Cota 4.0m - inundable)
        // Camino B (Elevado, rodeo seguro): 1 -> 3 -> 4 (Cota 12.0m - seguro)
        RoadNode n1 = new RoadNode(1L, 17.9900, -92.9300, 10.0);
        RoadNode n2 = new RoadNode(2L, 17.9890, -92.9250, 4.0);  // Cota baja en Villahermosa
        RoadNode n3 = new RoadNode(3L, 17.9950, -92.9250, 12.0); // Cota alta
        RoadNode n4 = new RoadNode(4L, 17.9900, -92.9200, 9.0);

        roadNetwork.addNode(n1);
        roadNetwork.addNode(n2);
        roadNetwork.addNode(n3);
        roadNetwork.addNode(n4);

        // Aristas Camino A (Corto y directo: 350m + 350m = 700m)
        roadNetwork.addEdge(new RoadEdge("E1_2", 1L, 2L, "Calle Baja 1", "residential", 350.0, true, 40, 1.0));
        roadNetwork.addEdge(new RoadEdge("E2_4", 2L, 4L, "Calle Baja 2", "residential", 350.0, true, 40, 1.0));

        // Aristas Camino B (Largo: 900m + 900m = 1800m)
        roadNetwork.addEdge(new RoadEdge("E1_3", 1L, 3L, "Av. Alta 1", "primary", 900.0, true, 50, 1.0));
        roadNetwork.addEdge(new RoadEdge("E3_4", 3L, 4L, "Av. Alta 2", "primary", 900.0, true, 50, 1.0));
    }

    @Test
    @DisplayName("En clima seco, A* debe elegir el camino directo más corto (1 -> 2 -> 4) con penalización >= 0")
    void testRoutingInDryWeather() {
        Optional<RoutePath> pathOpt = routingEngine.findShortestPath(
                17.9900, -92.9300, 17.9900, -92.9200,
                new NormalWeatherRiskStrategy(), Collections.emptyList(), Collections.emptyList());

        assertTrue(pathOpt.isPresent(), "Debe encontrar una ruta");
        RoutePath path = pathOpt.get();

        assertEquals(List.of(1L, 2L, 4L), path.nodeIds(),
                "En seco debe tomar la ruta corta a través del nodo 2");
        assertEquals(700.0, path.totalDistanceMeters(), 1.0);
        assertTrue(path.totalRiskPenaltyScore() >= 0.0, "La penalización de riesgo nunca debe ser negativa");
        assertEquals(0, path.blockedStreetsAvoided(), "En modo normal no se reportan tramos evitados");
    }

    @Test
    @DisplayName("Bajo tormenta severa (80 mm/h) en cuadrante destino desde origen seco, A* debe esquivar la zona inundada")
    void testDynamicReroutingFromDryOriginIntoFloodedZone() {
        // Origen (1) está en cuadrante seco (0 mm/h), mientras nodo 2 (zona baja) cae en cuadrante con 80 mm/h
        WeatherCell dryOriginCell = new WeatherCell(
                "QUAD_SECO", "Origen Seco", 17.9900, -92.9300, 0.0, Instant.now(),
                17.9800, -92.9350, 18.0000, -92.9270);
        WeatherCell floodedZoneCell = new WeatherCell(
                "QUAD_INUNDADO", "Zona Baja Inundada", 17.9890, -92.9250, 80.0, Instant.now(),
                17.9850, -92.9270, 17.9920, -92.9180);
        WeatherCell highSafeCell = new WeatherCell(
                "QUAD_ALTO", "Zona Alta", 17.9950, -92.9250, 10.0, Instant.now(),
                17.9920, -92.9270, 18.0000, -92.9180);

        Optional<RoutePath> pathOpt = routingEngine.findShortestPath(
                17.9900, -92.9300, 17.9900, -92.9200,
                new FloodResilientRiskStrategy(),
                List.of(dryOriginCell, floodedZoneCell, highSafeCell),
                Collections.emptyList());

        assertTrue(pathOpt.isPresent(), "Debe encontrar una ruta alternativa");
        RoutePath path = pathOpt.get();

        assertEquals(List.of(1L, 3L, 4L), path.nodeIds(),
                "Incluso partiendo de cuadrante seco, A* debe esquivar el nodo 2 que atraviesa zona inundada");
        assertEquals(1800.0, path.totalDistanceMeters(), 1.0);
        assertTrue(path.averageElevationMsnm() > 10.0, "La elevación promedio de la ruta segura debe ser superior a 10 msnm");
        assertTrue(path.totalRiskPenaltyScore() >= 0.0, "La penalización de riesgo debe ser >= 0");
        assertTrue(path.blockedStreetsAvoided() > 0, "Debe reportar tramos de alto riesgo evitados");
    }

    @Test
    @DisplayName("Ejecución concurrente en modo normal y resiliente no debe corromper pesos ni rutas")
    void testConcurrentRoutingIsolation() throws Exception {
        WeatherCell stormCell = new WeatherCell(
                "QUAD_STORM", "Tormenta", 17.9890, -92.9250, 80.0, Instant.now(),
                17.9800, -92.9350, 18.0000, -92.9150);

        NormalWeatherRiskStrategy normalStrategy = new NormalWeatherRiskStrategy();
        FloodResilientRiskStrategy floodStrategy = new FloodResilientRiskStrategy();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                final boolean resilient = (i % 2 == 0);
                tasks.add(() -> {
                    Optional<RoutePath> res = routingEngine.findShortestPath(
                            17.9900, -92.9300, 17.9900, -92.9200,
                            resilient ? floodStrategy : normalStrategy,
                            List.of(stormCell),
                            Collections.emptyList());
                    assertTrue(res.isPresent());
                    RoutePath path = res.get();
                    if (resilient) {
                        assertEquals(List.of(1L, 3L, 4L), path.nodeIds());
                        assertTrue(path.blockedStreetsAvoided() > 0);
                    } else {
                        assertEquals(List.of(1L, 2L, 4L), path.nodeIds());
                        assertEquals(0, path.blockedStreetsAvoided());
                    }
                    assertTrue(path.totalRiskPenaltyScore() >= 0.0);
                    return null;
                });
            }

            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
