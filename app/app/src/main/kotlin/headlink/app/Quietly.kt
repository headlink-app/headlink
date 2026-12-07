package headlink.app

/** Ejecuta una limpieza ignorando errores (cerrar recursos que pueden estar ya cerrados). */
internal inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
