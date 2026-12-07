package com.aquaruta.infrastructure.persistence.adapter;

import com.aquaruta.domain.model.RoadEdge;
import com.aquaruta.domain.repository.RoadEdgeRepositoryPort;
import com.aquaruta.infrastructure.config.SpatialConfig;
import com.aquaruta.infrastructure.persistence.entity.RoadEdgeEntity;
import com.aquaruta.infrastructure.persistence.entity.RoadNodeEntity;
import com.aquaruta.infrastructure.persistence.repository.SpringDataRoadEdgeRepository;
import com.aquaruta.infrastructure.persistence.repository.SpringDataRoadNodeRepository;
import org.locationtech.jts.geom.Coordinate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Adaptador de persistencia para tramos viales en PostgreSQL/PostGIS.
 */
@Component
public class RoadEdgePersistenceAdapter implements RoadEdgeRepositoryPort {

    private final SpringDataRoadEdgeRepository edgeRepository;
    private final SpringDataRoadNodeRepository nodeRepository;

    public RoadEdgePersistenceAdapter(SpringDataRoadEdgeRepository edgeRepository,
                                      SpringDataRoadNodeRepository nodeRepository) {
        this.edgeRepository = edgeRepository;
        this.nodeRepository = nodeRepository;
    }

    @Override
    public RoadEdge save(RoadEdge edge) {
        Map<Long, RoadNodeEntity> nodesById = loadNodesMap(List.of(edge));
        RoadEdgeEntity entity = toEntity(edge, nodesById);
        return toDomain(edgeRepository.save(entity));
    }

    @Override
    public List<RoadEdge> saveAll(List<RoadEdge> edges) {
        Map<Long, RoadNodeEntity> nodesById = loadNodesMap(edges);
        List<RoadEdgeEntity> entities = edges.stream()
                .map(edge -> toEntity(edge, nodesById))
                .toList();
        return edgeRepository.saveAll(entities).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<RoadEdge> findById(String id) {
        return edgeRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<RoadEdge> findAll() {
        return edgeRepository.findAll().stream().map(this::toDomain).toList();
    }

    @Override
    public List<RoadEdge> findBySourceNodeId(Long sourceNodeId) {
        return edgeRepository.findBySourceNodeId(sourceNodeId).stream().map(this::toDomain).toList();
    }

    @Override
    public void deleteAll() {
        edgeRepository.deleteAllInBatch();
    }

    @Override
    public long count() {
        return edgeRepository.count();
    }

    private Map<Long, RoadNodeEntity> loadNodesMap(List<RoadEdge> edges) {
        Set<Long> nodeIds = new HashSet<>();
        for (RoadEdge edge : edges) {
            nodeIds.add(edge.getSourceNodeId());
            nodeIds.add(edge.getTargetNodeId());
        }
        Map<Long, RoadNodeEntity> map = new HashMap<>();
        for (RoadNodeEntity node : nodeRepository.findAllById(nodeIds)) {
            map.put(node.getId(), node);
        }
        return map;
    }

    private RoadEdgeEntity toEntity(RoadEdge d, Map<Long, RoadNodeEntity> nodesById) {
        RoadNodeEntity source = nodesById.get(d.getSourceNodeId());
        RoadNodeEntity target = nodesById.get(d.getTargetNodeId());
        if (source == null || target == null) {
            throw new IllegalStateException("No se encontraron los nodos viales para construir la geometría de la arista "
                    + d.getId() + " (" + d.getSourceNodeId() + " -> " + d.getTargetNodeId() + ")");
        }
        List<Coordinate> coords = List.of(
                new Coordinate(source.getLongitude(), source.getLatitude()),
                new Coordinate(target.getLongitude(), target.getLatitude())
        );
        return new RoadEdgeEntity(
                d.getId(),
                d.getSourceNodeId(),
                d.getTargetNodeId(),
                d.getStreetName(),
                d.getHighwayType(),
                d.getLengthMeters(),
                d.isOneway(),
                d.getMaxspeed(),
                d.getBaseRiskFactor(),
                SpatialConfig.createLineString(coords)
        );
    }

    private RoadEdge toDomain(RoadEdgeEntity e) {
        return new RoadEdge(
                e.getId(),
                e.getSourceNodeId(),
                e.getTargetNodeId(),
                e.getStreetName(),
                e.getHighwayType(),
                e.getLengthMeters(),
                e.getOneway() != null ? e.getOneway() : false,
                e.getMaxspeed() != null ? e.getMaxspeed() : 40,
                e.getBaseRiskFactor() != null ? e.getBaseRiskFactor() : 1.0
        );
    }
}
