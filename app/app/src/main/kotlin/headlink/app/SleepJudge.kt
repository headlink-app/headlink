package headlink.app

/**
 * Decide qué hacer cuando la pantalla del teléfono se apaga con el auto en uso: despertarla (la apagó el usuario y, si
 * el sistema se duerme, las apps del auto quedan en negro) o dejarla (la apaga el sistema aunque haya wake lock, visto
 * en Xiaomi/HyperOS: despertarla solo la hace parpadear).
 *
 * Dejar de pelear con el sistema vale solo para **sus** apagados: el botón y el doble toque se atienden siempre.
 */
class SleepJudge {
    private var selfOffs = 0

    /** El sistema ya apagó la pantalla por su cuenta en esta sesión. */
    var systemSleeps = false
        private set

    /**
     * [reason] es `PowerManager.GO_TO_SLEEP_REASON_*`, o null si no se pudo leer (sin Shizuku). [sinceWakeMs] es el
     * tiempo desde que la despertamos nosotros. Devuelve true si hay que despertarla.
     */
    fun shouldWake(reason: Int?, sinceWakeMs: Long): Boolean {
        if (reason in USER_REASONS) return true
        if (systemSleeps) return false
        // Un motivo desconocido no basta para culpar al sistema: solo si se repite poco después de despertarla.
        selfOffs = if (sinceWakeMs < SELF_OFF_WINDOW_MS) selfOffs + 1 else 0
        systemSleeps = reason == TIMEOUT || selfOffs >= SELF_OFFS_TO_STOP
        return !systemSleeps
    }

    companion object {
        const val TIMEOUT = 2
        const val POWER_BUTTON = 4
        const val SLEEP_BUTTON = 6
        /** Propio de Samsung (visto en el S25): doble toque en la pantalla. */
        const val DOUBLE_TAP = 23
        private val USER_REASONS = setOf(POWER_BUTTON, SLEEP_BUTTON, DOUBLE_TAP)
        const val SELF_OFF_WINDOW_MS = 60_000L
        const val SELF_OFFS_TO_STOP = 2
    }
}
