package dev.rustite

/**
 * In-process unlock grant shared by the launcher gateway and the two app modes.
 * It is intentionally not carried in an exported Activity Intent extra.
 */
internal object RustiteLaunchGate {
    @Volatile
    private var granted: Boolean = false

    fun isGranted(): Boolean = granted

    fun grant() {
        granted = true
    }

    fun revoke() {
        granted = false
    }
}
