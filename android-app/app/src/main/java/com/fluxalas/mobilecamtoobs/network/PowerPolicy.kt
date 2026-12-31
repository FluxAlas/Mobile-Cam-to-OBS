package com.fluxalas.mobilecamtoobs.network

/**
 * Pure power-management and hysteretic thermal governor policy.
 */
object PowerPolicy {

    enum class ThermalTier {
        NONE,
        MODERATE,
        SEVERE
    }

    data class ThermalDecision(
        val tier: ThermalTier,
        val bitrateFactor: Float,
        val forceBlackout: Boolean,
        val maxFps: Int
    )

    fun shouldEncode(
        serverRunning: Boolean,
        clientConnected: Boolean,
        standby: Boolean
    ): Boolean = serverRunning && clientConnected && !standby

    fun needsWifiLowLatencyLock(
        clientConnected: Boolean,
        isLoopback: Boolean
    ): Boolean = clientConnected && !isLoopback

    /**
     * Hysteretic thermal state machine combining BatteryManager temperature (°C)
     * and Android PowerManager thermal status (0=NONE, 1=LIGHT, 2=MODERATE, >=3=SEVERE).
     */
    fun computeThermalState(
        tempC: Double,
        androidThermalStatus: Int,
        currentTier: ThermalTier
    ): ThermalDecision {
        val nextTier = when {
            androidThermalStatus >= 3 || tempC >= 43.0 -> ThermalTier.SEVERE
            androidThermalStatus >= 2 || tempC >= 40.0 -> {
                if (currentTier == ThermalTier.SEVERE && tempC > 39.5) ThermalTier.SEVERE else ThermalTier.MODERATE
            }
            currentTier == ThermalTier.SEVERE -> {
                when {
                    tempC <= 36.0 && androidThermalStatus <= 1 -> ThermalTier.NONE
                    tempC <= 39.5 && androidThermalStatus <= 2 -> ThermalTier.MODERATE
                    else -> ThermalTier.SEVERE
                }
            }
            currentTier == ThermalTier.MODERATE -> {
                if (tempC <= 36.0 && androidThermalStatus <= 1) ThermalTier.NONE else ThermalTier.MODERATE
            }
            else -> ThermalTier.NONE
        }

        return when (nextTier) {
            ThermalTier.NONE -> ThermalDecision(ThermalTier.NONE, 1.0f, false, 60)
            ThermalTier.MODERATE -> ThermalDecision(ThermalTier.MODERATE, 0.70f, true, 30)
            ThermalTier.SEVERE -> ThermalDecision(ThermalTier.SEVERE, 0.55f, true, 25)
        }
    }
}
