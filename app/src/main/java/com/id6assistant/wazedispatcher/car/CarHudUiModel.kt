package com.id6assistant.wazedispatcher.car

import com.id6assistant.wazedispatcher.data.AlertCategory
import com.id6assistant.wazedispatcher.data.ProhibitionSignFilter
import com.id6assistant.wazedispatcher.data.WazeAlertCatalog
import com.id6assistant.wazedispatcher.data.WazeSourceStatus
import com.id6assistant.wazedispatcher.service.DispatcherUiState
import com.id6assistant.wazedispatcher.service.TelemetrySourceMode

enum class CarHudMode {
    IDLE_DISCONNECTED,
    PERMISSION_REQUIRED,
    WAZE_NOT_RUNNING,
    ACTIVE_HUD,
}

data class CarHudAlertItem(
    val badge: String,
    val category: AlertCategory,
    val detail: String,
)

data class CarHudUiModel(
    val mode: CarHudMode,
    val sourceStatus: WazeSourceStatus,
    val targetLabel: String,
    val compactStatusLabel: String,
    val warningTitle: String? = null,
    val warningSubtitle: String? = null,
    val speedLimit: Int,
    val speedMin: Int,
    val prohibitionTypes: List<Int>,
    val speed: Int,
    val overspeed: Boolean,
    val avgZone: Boolean,
    val avgPercent: Int,
    val avgRemainingM: Int,
    val avgRecommendedSpeed: Int,
    val totalAlertsCount: Int,
    val alerts: List<CarHudAlertItem>,
) {
    companion object {
        fun from(state: DispatcherUiState): CarHudUiModel {
            var warningTitle: String? = null
            var warningSubtitle: String? = null

            val missingLiveData = state.sourceMode == TelemetrySourceMode.LIVE_AIDL &&
                state.lastSnapshotAtMs <= 0L

            val mode = when {
                state.sourceStatus == WazeSourceStatus.PERMISSION_REQUIRED ||
                    state.sourceStatus == WazeSourceStatus.REVOKED -> {
                    warningTitle = "Cần cấp quyền WazeMod V14+"
                    warningSubtitle = "Vui lòng mở RoadCast ID6 trên điện thoại để xác nhận quyền."
                    CarHudMode.PERMISSION_REQUIRED
                }
                !state.running -> {
                    warningTitle = "Chưa kết nối WazeMod"
                    warningSubtitle = "Mở toàn màn hình và bấm \"Connect WazeMod\" ở góc trên phải."
                    CarHudMode.IDLE_DISCONNECTED
                }
                state.sourceStatus == WazeSourceStatus.NOT_INSTALLED ||
                    state.sourceStatus == WazeSourceStatus.UNSUPPORTED_VERSION -> {
                    warningTitle = "Chưa cài WazeMod V14+"
                    warningSubtitle = "Không tìm thấy dịch vụ WazeMod V14+ trên điện thoại."
                    CarHudMode.WAZE_NOT_RUNNING
                }
                state.sourceStatus == WazeSourceStatus.DISCONNECTED ||
                    state.sourceStatus == WazeSourceStatus.CONNECTING ||
                    missingLiveData -> {
                    warningTitle = "WazeMod chưa chạy nền"
                    warningSubtitle = "Chưa có dữ liệu biển báo. Hãy mở WazeMod trên điện thoại."
                    CarHudMode.WAZE_NOT_RUNNING
                }
                else -> CarHudMode.ACTIVE_HUD
            }

            val snap = state.snapshot
            val prohibitions = ProhibitionSignFilter
                .extractProhibitionAlerts(snap.alerts)
                .map { it.type }
            val topAlerts = snap.alerts.take(3).map { alert ->
                val desc = WazeAlertCatalog.describe(alert.type)
                CarHudAlertItem(
                    badge = desc.badge,
                    category = desc.category,
                    detail = WazeAlertCatalog.formatDetail(alert),
                )
            }
            val compactStatus = when (mode) {
                CarHudMode.ACTIVE_HUD -> "WazeMod · LIVE"
                CarHudMode.WAZE_NOT_RUNNING -> "WazeMod · CHƯA CHẠY"
                CarHudMode.PERMISSION_REQUIRED -> "WazeMod · THIẾU QUYỀN"
                CarHudMode.IDLE_DISCONNECTED -> "WazeMod · OFF"
            }
            return CarHudUiModel(
                mode = mode,
                sourceStatus = state.sourceStatus,
                targetLabel = "WazeMod · ${state.sourceStatus.name} · ${state.targetHost}:${state.targetPort}",
                compactStatusLabel = compactStatus,
                warningTitle = warningTitle,
                warningSubtitle = warningSubtitle,
                speedLimit = snap.speedLimit,
                speedMin = snap.speedMin,
                prohibitionTypes = prohibitions,
                speed = snap.speed,
                overspeed = snap.overspeed,
                avgZone = snap.avgZone,
                avgPercent = snap.avgPercent.coerceIn(0, 100),
                avgRemainingM = snap.avgRemainingM,
                avgRecommendedSpeed = snap.avgRecommendedSpeed,
                totalAlertsCount = snap.alerts.size,
                alerts = topAlerts,
            )
        }
    }
}
