package com.aquaruta.infrastructure.event;

import com.aquaruta.domain.event.OutageClusterConfirmedEvent;
import com.aquaruta.domain.event.OutageEventPublisherPort;
import com.aquaruta.domain.event.OutageReportEvent;
import com.aquaruta.domain.model.CitizenReport;
import com.aquaruta.domain.model.GeoPoint;
import com.aquaruta.domain.model.ReportStatus;
import com.aquaruta.domain.model.ReportType;
import com.aquaruta.domain.model.ValidatedAlert;
import com.aquaruta.domain.repository.CitizenReportRepositoryPort;
import com.aquaruta.domain.repository.ValidatedAlertRepositoryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OutageConsensusHandlerTest {

    private List<CitizenReport> storedReports;
    private List<ValidatedAlert> storedAlerts;
    private AtomicInteger clusterEventCount;
    private OutageConsensusHandler consensusHandler;

    @BeforeEach
    void setUp() {
        storedReports = new ArrayList<>();
        storedAlerts = new ArrayList<>();
        clusterEventCount = new AtomicInteger(0);

        CitizenReportRepositoryPort fakeReportRepo = new CitizenReportRepositoryPort() {
            @Override
            public CitizenReport save(CitizenReport report) {
                storedReports.removeIf(r -> r.getId().equals(report.getId()));
                storedReports.add(report);
                return report;
            }

            @Override
            public Optional<CitizenReport> findById(String id) {
                return storedReports.stream().filter(r -> r.getId().equals(id)).findFirst();
            }

            @Override
            public List<CitizenReport> findAll() {
                return storedReports;
            }

            @Override
            public List<CitizenReport> findRecentActiveReports(ReportType type, Instant since) {
                return storedReports.stream()
                        .filter(r -> r.getReportType() == type
                                && r.getStatus() != ReportStatus.DESCARTADO
                                && !r.getCreatedAt().isBefore(since))
                        .toList();
            }

            @Override
            public List<CitizenReport> findNearbyReports(double latitude, double longitude, double radiusMeters, ReportType type, Instant since) {
                GeoPoint center = new GeoPoint(latitude, longitude);
                return storedReports.stream()
                        .filter(r -> r.getReportType() == type
                                && r.getStatus() != ReportStatus.DESCARTADO
                                && !r.getCreatedAt().isBefore(since)
                                && center.distanceTo(r.toGeoPoint()) <= radiusMeters)
                        .toList();
            }

            @Override
            public void updateStatus(String reportId, ReportStatus status, String clusterId) {
                for (CitizenReport r : storedReports) {
                    if (r.getId().equals(reportId)) {
                        r.setStatus(status);
                        r.setClusterId(clusterId);
                    }
                }
            }
        };

        ValidatedAlertRepositoryPort fakeAlertRepo = new ValidatedAlertRepositoryPort() {
            @Override
            public ValidatedAlert save(ValidatedAlert alert) {
                storedAlerts.removeIf(a -> a.getId().equals(alert.getId()));
                storedAlerts.add(alert);
                return alert;
            }

            @Override
            public Optional<ValidatedAlert> findById(String id) {
                return storedAlerts.stream().filter(a -> a.getId().equals(id)).findFirst();
            }

            @Override
            public List<ValidatedAlert> findAllActive() {
                return storedAlerts.stream().filter(a -> "ACTIVA".equals(a.getStatus())).toList();
            }

            @Override
            public List<ValidatedAlert> findActiveNearby(double latitude, double longitude, double radiusMeters, ReportType type) {
                GeoPoint center = new GeoPoint(latitude, longitude);
                return storedAlerts.stream()
                        .filter(a -> "ACTIVA".equals(a.getStatus())
                                && a.getAlertType() == type
                                && center.distanceTo(a.toCentroidGeoPoint()) <= radiusMeters)
                        .toList();
            }
        };

        OutageEventPublisherPort fakePublisher = new OutageEventPublisherPort() {
            @Override
            public void publishReportReceived(OutageReportEvent event) {}

            @Override
            public void publishClusterConfirmed(OutageClusterConfirmedEvent event) {
                clusterEventCount.incrementAndGet();
            }
        };

        // Radio: 200m, Quórum: 3 reportes, Ventana: 2 horas
        consensusHandler = new OutageConsensusHandler(fakeReportRepo, fakeAlertRepo, fakePublisher, 200.0, 3, 2);
    }

    @Test
    @DisplayName("Con 3, 4 y 5 reportes cercanos se mantiene una sola ValidatedAlert con contador actualizado")
    void testConsensusQuorumReachedWithoutDuplicates() {
        // Reporte 1: Parque Juárez (Centro)
        CitizenReport r1 = CitizenReport.createNew(ReportType.CORTE_AGUA, "Sin agua desde las 2pm", 17.9890, -92.9250);
        storedReports.add(r1);
        consensusHandler.handleNewReport(new OutageReportEvent(r1));
        assertEquals(0, clusterEventCount.get(), "Con 1 reporte no debe disparar alerta confirmada");

        // Reporte 2: A ~70 metros de distancia
        CitizenReport r2 = CitizenReport.createNew(ReportType.CORTE_AGUA, "Tampoco tenemos agua en la esquina", 17.9896, -92.9252);
        storedReports.add(r2);
        consensusHandler.handleNewReport(new OutageReportEvent(r2));
        assertEquals(0, clusterEventCount.get(), "Con 2 reportes no debe disparar alerta confirmada");

        // Reporte 3: A ~60 metros de distancia -> alcanza quórum
        CitizenReport r3 = CitizenReport.createNew(ReportType.CORTE_AGUA, "Se fue la presión por completo", 17.9885, -92.9248);
        storedReports.add(r3);
        consensusHandler.handleNewReport(new OutageReportEvent(r3));

        assertEquals(1, clusterEventCount.get(), "Con 3 reportes debe disparar alerta confirmada una sola vez");
        assertEquals(1, storedAlerts.size(), "Debe existir exactamente 1 alerta validada en BD");
        assertEquals(3, storedAlerts.get(0).getReportCount());
        assertEquals(ReportType.CORTE_AGUA, storedAlerts.get(0).getAlertType());

        String alertId = storedAlerts.get(0).getId();

        // Reporte 4 y Reporte 5 en el mismo radio -> actualizan la alerta existente sin duplicar
        CitizenReport r4 = CitizenReport.createNew(ReportType.CORTE_AGUA, "Cuarto reporte cercano", 17.9891, -92.9251);
        storedReports.add(r4);
        consensusHandler.handleNewReport(new OutageReportEvent(r4));

        assertEquals(1, storedAlerts.size(), "El 4o reporte no debe crear una alerta duplicada");
        assertEquals(4, storedAlerts.get(0).getReportCount());
        assertEquals(ReportStatus.CONFIRMADO, r4.getStatus());
        assertEquals(alertId, r4.getClusterId());

        CitizenReport r5 = CitizenReport.createNew(ReportType.CORTE_AGUA, "Quinto reporte cercano", 17.9888, -92.9249);
        storedReports.add(r5);
        consensusHandler.handleNewReport(new OutageReportEvent(r5));

        assertEquals(1, storedAlerts.size(), "El 5o reporte no debe crear una alerta duplicada");
        assertEquals(5, storedAlerts.get(0).getReportCount());
        assertEquals(1, clusterEventCount.get(), "El evento de confirmación inicial solo debe emitirse una vez");
        assertTrue(storedReports.stream().allMatch(r -> r.getStatus() == ReportStatus.CONFIRMADO && alertId.equals(r.getClusterId())));
    }
}
