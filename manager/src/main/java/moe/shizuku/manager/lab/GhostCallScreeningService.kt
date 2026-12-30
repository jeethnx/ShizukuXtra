package moe.shizuku.manager.lab

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Native Android Telecom CallScreeningService powering Shizuku Ghost Mode.
 * Intercepts incoming calls at the Telecom stack level and silently blocks/rejects them
 * while leaving 5G/LTE cellular data and Wi-Fi completely uninterrupted.
 */
class GhostCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        if (!GhostModeEngine.isGhostModeEnabled()) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }

        // Only block incoming calls (never interfere with outgoing calls if placed)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            callDetails.callDirection != Call.Details.DIRECTION_INCOMING
        ) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }

        val rawHandle = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
            ?: "Private / Unknown Number"
        val reject = GhostModeEngine.isRejectMode()

        val builder = CallResponse.Builder()
            .setDisallowCall(reject)
            .setRejectCall(reject)
            .setSkipNotification(true)
            .setSkipCallLog(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setSilenceCall(true)
        }
        val response = builder.build()

        GhostModeEngine.recordBlockedCall(
            handle = rawHandle,
            actionTaken = if (reject) "Silently Rejected (Ghost Mode)" else "Silenced Ringer (Ghost Mode)"
        )
        respondToCall(callDetails, response)
    }
}
