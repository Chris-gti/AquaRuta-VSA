package com.aquaruta.infrastructure.external.overpass;

import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.infrastructure.config.OverpassProperties;
import com.aquaruta.infrastructure.external.elevation.ElevationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cliente para ingesta de datos viales desde OpenStreetMap mediante Overpass API
 * con soporte de múltiples mirrors, snapshot local en classpath y fallback mínimo.
 */
@Component
public class OverpassApiClient {

    private static final Logger log = LoggerFactory.getLogger(OverpassApiClient.class);
    private static final int MIN_VALID_OSM_NODES = 50;
    private static final Pattern SPEED_PATTERN = Pattern.compile("(\\d+)");
    private static final String OVERPASS_QUERY_TEMPLATE =
            "[out:json][timeout:25];(way[\"highway\"~\"motorway|motorway_link|trunk|trunk_link|primary|primary_link|secondary|secondary_link|tertiary|tertiary_link|residential|unclassified\"](%.4f,%.4f,%.4f,%.4f););out body;>;out skel qt;";

    private final RestTemplate restTemplate;
    private final ElevationService elevationService;
    private final OverpassProperties properties;
    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;

    @Autowired
    public OverpassApiClient(RestTemplate restTemplate,
                             ElevationService elevationService,
                             OverpassProperties properties,
                             ObjectMapper objectMapper,
                             ResourceLoader resourceLoader) {
        this.restTemplate = restTemplate;
        this.elevationService = elevationService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.resourceLoader = resourceLoader;
    }

    public record IngestedGraphData(List<RoadNode> nodes, List<RoadEdge> edges, GraphDataSource source) {}

    /**
     * Descarga la red vial dentro del Bounding Box de Villahermosa Centro:
     * 1) Overpass en vivo intentando mirrors configurados,
     * 2) Snapshot local de OpenStreetMap en classpath,
     * 3) Red arterial mínima calibrada de 12 nodos como último recurso.
     */
    public IngestedGraphData fetchRoadNetwork(double minLat, double minLon, double maxLat, double maxLon) {
        String query = String.format(Locale.US, OVERPASS_QUERY_TEMPLATE, minLat, minLon, maxLat, maxLon);

        for (String mirrorUrl : properties.getOverpassUrls()) {
            try {
                log.info("Consultando Overpass API mirror: {}", mirrorUrl);
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                headers.set(HttpHeaders.USER_AGENT, properties.getOverpassUserAgent());
                headers.setAccept(List.of(MediaType.APPLICATION_JSON));

                MultiValueMap<String, String> formBody = new LinkedMultiValueMap<>();
                formBody.add("data", query);

                HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(formBody, headers);
                JsonNode root = restTemplate.postForObject(mirrorUrl, request, JsonNode.class);

                if (root != null && root.has("elements")) {
                    IngestedGraphData liveData = parseOverpassElements(root.get("elements"), GraphDataSource.OSM_LIVE);
                    if (liveData.nodes().size() >= MIN_VALID_OSM_NODES && liveData.edges().size() >= MIN_VALID_OSM_NODES) {
                        log.info("Ingesta en vivo exitosa desde {}: {} nodos, {} tramos.",
                                mirrorUrl, liveData.nodes().size(), liveData.edges().size());
                        return liveData;
                    }
                    log.warn("Mirror {} devolvió grafo insuficiente ({} nodos).", mirrorUrl, liveData.nodes().size());
                }
            } catch (Exception e) {
                log.warn("Mirror Overpass {} no disponible ({}). Probando siguiente respaldo...", mirrorUrl, e.getMessage());
            }
        }

        IngestedGraphData snapshotData = loadFromSnapshot();
        if (snapshotData != null
                && snapshotData.nodes().size() >= MIN_VALID_OSM_NODES
                && snapshotData.edges().size() >= MIN_VALID_OSM_NODES) {
            return snapshotData;
        }

        log.warn("Mirrors Overpass y snapshot local no disponibles. Activando red arterial mínima de respaldo (12 nodos).");
        return generateCalibratedVillahermosaNetwork();
    }

    /**
     * Carga y parsea la cartografía real de Villahermosa desde el snapshot JSON en classpath.
     */
    public IngestedGraphData loadFromSnapshot() {
        String path = properties.getOsmSnapshotPath();
        try {
            Resource resource = resourceLoader.getResource(path);
            if (!resource.exists()) {
                log.warn("Snapshot OSM local no encontrado en {}", path);
                return null;
            }
            try (InputStream is = resource.getInputStream()) {
                JsonNode root = objectMapper.readTree(is);
                if (root != null && root.has("elements")) {
                    IngestedGraphData data = parseOverpassElements(root.get("elements"), GraphDataSource.OSM_SNAPSHOT);
                    log.info("Snapshot OSM cargado desde {}: {} nodos, {} tramos.",
                            path, data.nodes().size(), data.edges().size());
                    return data;
                }
            }
        } catch (Exception e) {
            log.warn("No se pudo cargar el snapshot OSM {}: {}", path, e.getMessage());
        }
        return null;
    }

    private IngestedGraphData parseOverpassElements(JsonNode elements, GraphDataSource source) {
        Map<Long, RoadNode> allNodes = new HashMap<>();
        List<RoadEdge> edges = new ArrayList<>();
        Set<Long> usedNodeIds = new HashSet<>();

        for (JsonNode elem : elements) {
            if ("node".equals(elem.path("type").asText())) {
                long id = elem.path("id").asLong();
                double lat = elem.path("lat").asDouble();
                double lon = elem.path("lon").asDouble();
                double elev = elevationService.getElevationForCoordinate(lat, lon);
                allNodes.put(id, new RoadNode(id, lat, lon, elev));
            }
        }

        for (JsonNode elem : elements) {
            if ("way".equals(elem.path("type").asText())) {
                long wayId = elem.path("id").asLong();
                JsonNode nodesArray = elem.path("nodes");
                JsonNode tags = elem.path("tags");
                String name = tags.path("name").asText("Sin Nombre");
                String highway = tags.path("highway").asText("unclassified");
                String onewayTag = tags.path("oneway").asText("").trim().toLowerCase(Locale.ROOT);
                String junctionTag = tags.path("junction").asText("").trim().toLowerCase(Locale.ROOT);

                boolean reverseOneway = "-1".equals(onewayTag) || "reverse".equals(onewayTag);
                boolean oneway = reverseOneway
                        || "yes".equals(onewayTag)
                        || "true".equals(onewayTag)
                        || "1".equals(onewayTag)
                        || "roundabout".equals(junctionTag)
                        || "motorway".equalsIgnoreCase(highway);
                int maxspeed = parseMaxSpeed(tags.path("maxspeed").asText(""), highway);

                for (int i = 0; i < nodesArray.size() - 1; i++) {
                    long rawU = nodesArray.get(i).asLong();
                    long rawV = nodesArray.get(i + 1).asLong();
                    long uId = reverseOneway ? rawV : rawU;
                    long vId = reverseOneway ? rawU : rawV;

                    RoadNode u = allNodes.get(uId);
                    RoadNode v = allNodes.get(vId);

                    if (u != null && v != null && uId != vId) {
                        double dist = u.toGeoPoint().distanceTo(v.toGeoPoint());
                        if (dist > 0.0) {
                            String edgeId = "W" + wayId + "_" + i;
                            edges.add(new RoadEdge(edgeId, uId, vId, name, highway, dist, oneway, maxspeed, 1.0));
                            usedNodeIds.add(uId);
                            usedNodeIds.add(vId);
                        }
                    }
                }
            }
        }

        List<RoadNode> connectedNodes = new ArrayList<>(usedNodeIds.size());
        for (Long nodeId : usedNodeIds) {
            RoadNode node = allNodes.get(nodeId);
            if (node != null) {
                connectedNodes.add(node);
            }
        }

        log.info("Procesados {} nodos conectados y {} tramos desde {}.",
                connectedNodes.size(), edges.size(), source);
        return new IngestedGraphData(connectedNodes, edges, source);
    }

    private int parseMaxSpeed(String rawMaxSpeed, String highway) {
        if (rawMaxSpeed != null && !rawMaxSpeed.isBlank()) {
            Matcher m = SPEED_PATTERN.matcher(rawMaxSpeed);
            if (m.find()) {
                int parsed = Integer.parseInt(m.group(1));
                if (parsed > 0 && parsed <= 130) {
                    return parsed;
                }
            }
        }
        return switch (highway) {
            case "motorway", "motorway_link" -> 80;
            case "trunk", "trunk_link" -> 60;
            case "primary", "primary_link" -> 50;
            case "secondary", "secondary_link" -> 45;
            case "tertiary", "tertiary_link" -> 40;
            default -> 30;
        };
    }

    /**
     * Genera la red arterial principal calibrada para Villahermosa Centro (BBox 17.9650 a 18.0150).
     */
    public IngestedGraphData generateCalibratedVillahermosaNetwork() {
        Map<Long, RoadNode> nodeMap = new HashMap<>();
        List<RoadEdge> edges = new ArrayList<>();

        // Hitos y vértices principales de Villahermosa
        addNode(nodeMap, 1001L, 17.9985, -92.9372); // Tabasco 2000 (Pirámide Pemex)
        addNode(nodeMap, 1002L, 17.9945, -92.9335); // Paseo Tabasco esq. Ruiz Cortines
        addNode(nodeMap, 1003L, 17.9922, -92.9305); // Catedral del Señor de Tabasco
        addNode(nodeMap, 1004L, 17.9890, -92.9250); // Parque Juárez / Zona Luz (Centro)
        addNode(nodeMap, 1005L, 17.9870, -92.9205); // Malecón Carlos A. Madrazo (Bajo - vulnerable)
        addNode(nodeMap, 1006L, 17.9850, -92.9120); // Puente Grijalva 1 (Cruce a Gaviotas)
        addNode(nodeMap, 1007L, 17.9835, -92.9090); // Sector Gaviotas Norte (Cota crítica baja 3.8m)
        addNode(nodeMap, 1008L, 17.9780, -92.9350); // Tamulté de las Barrancas
        addNode(nodeMap, 1009L, 17.9720, -92.9420); // Circuito Interior Carlos Pellicer Cámara Sur
        addNode(nodeMap, 1010L, 18.0050, -92.9450); // Carrizal Norte (Río Carrizal)
        addNode(nodeMap, 1011L, 17.9950, -92.9220); // Av. Gregorio Méndez esq. Mina
        addNode(nodeMap, 1012L, 17.9895, -92.9340); // Av. 27 de Febrero esq. Paseo Tabasco

        // Conexiones arteriales
        addEdge(edges, nodeMap, "E_TABASCO_1", 1001L, 1002L, "Paseo Tabasco (Norte)", "primary", 50, false);
        addEdge(edges, nodeMap, "E_TABASCO_2", 1002L, 1003L, "Paseo Tabasco (Catedral)", "primary", 50, false);
        addEdge(edges, nodeMap, "E_TABASCO_3", 1003L, 1012L, "Paseo Tabasco esq. 27 de Feb", "primary", 50, false);
        addEdge(edges, nodeMap, "E_27FEB_1", 1012L, 1004L, "Av. 27 de Febrero (Hacia Centro)", "secondary", 40, false);
        addEdge(edges, nodeMap, "E_CENTRO_MALECON", 1004L, 1005L, "Calle Juárez hacia Malecón", "residential", 30, false);
        addEdge(edges, nodeMap, "E_PUENTE_GAV", 1005L, 1006L, "Puente Grijalva 1", "primary", 50, false);
        addEdge(edges, nodeMap, "E_GAVIOTAS_1", 1006L, 1007L, "Paseo de la Choca (Gaviotas)", "secondary", 40, false);
        addEdge(edges, nodeMap, "E_MENDEZ_1", 1011L, 1004L, "Av. Gregorio Méndez (Centro)", "primary", 45, false);
        addEdge(edges, nodeMap, "E_MENDEZ_2", 1002L, 1011L, "Av. Gregorio Méndez (Oeste)", "primary", 45, false);
        addEdge(edges, nodeMap, "E_RUIZCORTINES_1", 1010L, 1002L, "Blvd. Adolfo Ruiz Cortines (Carrizal a Tabasco)", "trunk", 60, false);
        addEdge(edges, nodeMap, "E_RUIZCORTINES_2", 1002L, 1011L, "Blvd. Adolfo Ruiz Cortines (Centro)", "trunk", 60, false);
        addEdge(edges, nodeMap, "E_TAMULTE_1", 1012L, 1008L, "Av. Gregorio Méndez hacia Tamulté", "secondary", 40, false);
        addEdge(edges, nodeMap, "E_PELLICER_1", 1008L, 1009L, "Prol. 27 de Febrero a Circuito Pellicer", "primary", 50, false);
        addEdge(edges, nodeMap, "E_PELLICER_2", 1009L, 1010L, "Circuito Interior Carlos Pellicer Cámara Oeste", "trunk", 70, false);

        List<RoadNode> nodes = new ArrayList<>(nodeMap.values());
        log.info("Red arterial calibrada de Villahermosa generada: {} nodos, {} aristas.", nodes.size(), edges.size());
        return new IngestedGraphData(nodes, edges, GraphDataSource.FALLBACK_MINIMAL);
    }

    private void addNode(Map<Long, RoadNode> nodeMap, long id, double lat, double lon) {
        double elev = elevationService.getElevationForCoordinate(lat, lon);
        nodeMap.put(id, new RoadNode(id, lat, lon, elev));
    }

    private void addEdge(List<RoadEdge> list, Map<Long, RoadNode> nodeMap,
                         String id, long u, long v, String name, String type, int speed, boolean oneway) {
        RoadNode nodeU = nodeMap.get(u);
        RoadNode nodeV = nodeMap.get(v);
        if (nodeU == null || nodeV == null) {
            throw new IllegalStateException("Nodo faltante al construir red calibrada: " + u + " -> " + v);
        }
        double dist = Math.round(nodeU.toGeoPoint().distanceTo(nodeV.toGeoPoint()) * 10.0) / 10.0;
        list.add(new RoadEdge(id, u, v, name, type, Math.max(50.0, dist), oneway, speed, 1.0));
    }
}
