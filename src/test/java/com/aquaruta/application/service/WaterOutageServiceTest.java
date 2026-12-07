package com.aquaruta.application.service;

import com.aquaruta.application.dto.ReportCreateDto;
import com.aquaruta.application.dto.ReportResponseDto;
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
import com.aquaruta.infrastructure.event.OutageConsensusHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class WaterOutageServiceTest {

    private List<CitizenReport> storedReports;
    private List<ValidatedAlert> storedAlerts;
    private WaterOutageService outageService;

    @BeforeEach
    void setUp() {
        storedReports = new ArrayList<>();
        storedAlerts = new ArrayList<>();

        CitizenReportRepositoryPort reportRepo = new CitizenReportRepositoryPort() {
            @Override
            public CitizenReport save(CitizenReport report) {
                storedReports.removeIf(r -> r.getId().equals(report.getId()));
                storedReports.add(new CitizenReport(
                        report.getId(), report.getReportType(), report.getDescription(),
                        report.getLatitude(), report.getLongitude(), report.getCreatedAt(),
                        report.getStatus(), report.getClusterId()));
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
                        .filter(r -> r.getReportType() == type && !r.getCreatedAt().isBefore(since))
                        .toList();
            }

            @Override
            public List<CitizenReport> findNearbyReports(double lat, double lon, double radiusMeters, ReportType type, Instant since) {
                GeoPoint center = new GeoPoint(lat, lon);
                return storedReports.stream()
                        .filter(r -> r.getReportType() == type
                                && r.getStatus() != ReportStatus.DESCARTADO
                                && !r.getCreatedAt().isBefore(since)
                                && center.distanceTo(r.toGeoPoint()) <= radiusMeters)
                        .toList();
            }

            @Override
            public void updateStatus(String reportId, ReportStatus status, String clusterId) {
                for (int i = 0; i < storedReports.size(); i++) {
                    CitizenReport r = storedReports.get(i);
                    if (r.getId().equals(reportId)) {
                        storedReports.set(i, new CitizenReport(
                                r.getId(), r.getReportType(), r.getDescription(),
                                r.getLatitude(), r.getLongitude(), r.getCreatedAt(),
                                status, clusterId));
                    }
                }
            }
        };

        ValidatedAlertRepositoryPort alertRepo = new ValidatedAlertRepositoryPort() {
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
                return storedAlerts;
            }

            @Override
            public List<ValidatedAlert> findActiveNearby(double lat, double lon, double radiusMeters, ReportType type) {
                GeoPoint center = new GeoPoint(lat, lon);
                return storedAlerts.stream()
                        .filter(a -> "ACTIVA".equals(a.getStatus())
                                && a.getAlertType() == type
                                && center.distanceTo(a.toCentroidGeoPoint()) <= radiusMeters)
                        .toList();
            }
        };

        final OutageConsensusHandler[] handlerHolder = new OutageConsensusHandler[1];
        OutageEventPublisherPort syncPublisher = new OutageEventPublisherPort() {
            @Override
            public void publishReportReceived(OutageReportEvent event) {
                handlerHolder[0].handleNewReport(event);
            }

            @Override
            public void publishClusterConfirmed(OutageClusterConfirmedEvent event) {
            }
        };

        handlerHolder[0] = new OutageConsensusHandler(reportRepo, alertRepo, syncPublisher, 200.0, 3, 2);
        outageService = new WaterOutageService(reportRepo, alertRepo, syncPublisher);
    }

    @Test
    @DisplayName("El 3er reporte cercano debe retornar estado CONFIRMADO y clusterId actualizado en su DTO")
    void testCreateReportReturnsConfirmedStatusOnQuorum() {
        ReportResponseDto res1 = outageService.createReport(
                new ReportCreateDto(ReportType.CALLE_INUNDADA, "Reporte 1", 17.9890, -92.9250));
        assertEquals(ReportStatus.PENDIENTE_VERIFICACION, res1.status());
        assertNull(res1.clusterId());

        ReportResponseDto res2 = outageService.createReport(
                new ReportCreateDto(ReportType.CALLE_INUNDADA, "Reporte 2", 17.9893, -92.9251));
        assertEquals(ReportStatus.PENDIENTE_VERIFICACION, res2.status());
        assertNull(res2.clusterId());

        ReportResponseDto res3 = outageService.createReport(
                new ReportCreateDto(ReportType.CALLE_INUNDADA, "Reporte 3", 17.9888, -92.9248));
        assertEquals(ReportStatus.CONFIRMADO, res3.status(), "El 3er reporte debe reflejar estado CONFIRMADO en el DTO");
        assertNotNull(res3.clusterId(), "El 3er reporte debe incluir el clusterId asignado");

        ReportResponseDto res4 = outageService.createReport(
                new ReportCreateDto(ReportType.CALLE_INUNDADA, "Reporte 4", 17.9891, -92.9249));
        assertEquals(ReportStatus.CONFIRMADO, res4.status());
        assertEquals(res3.clusterId(), res4.clusterId());
        assertEquals(1, storedAlerts.size());
        assertEquals(4, storedAlerts.get(0).getReportCount());
    }
}
