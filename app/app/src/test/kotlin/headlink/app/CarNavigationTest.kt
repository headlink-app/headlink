package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CarNavigationTest {
    @Test fun separaDistanciaDeManiobra() {
        // Formato real de Google Maps (2026-12-05): título con la distancia delante y shortCriticalText aparte.
        assertEquals("80 m" to "Gira a la derecha con dirección a Av. A",
            CarNavigation.split("80 m · Gira a la derecha con dirección a Av. A", "", "80 m"))
        assertEquals("" to "Dirígete hacia Av. A.", CarNavigation.split("Dirígete hacia Av. A.", "", ""))
        assertEquals("" to "a Pradera", CarNavigation.split("", "a Pradera", ""))
    }

    @Test fun enVozAlta() {
        assertEquals("En 80 metros, gira a la derecha con dirección a Av. A. Llegada: 10:22 p.m.",
            CarNavigation.spokenOf("80 m", "Gira a la derecha con dirección a Av. A", "Llegada: 10:22 p.m."))
        assertEquals("En 1,2 kilómetros, toma la salida", CarNavigation.spokenOf("1,2 km", "Toma la salida", ""))
        assertEquals("Dirígete hacia Av. A", CarNavigation.spokenOf("", "Dirígete hacia Av. A.", ""))
    }

    @Test fun notificacionFijaDeWazeNoTraeIndicaciones() {
        assertEquals(false, CarNavigation.hasNumbers("Waze En ejecución. Toca para abrir."))
        assertEquals(true, CarNavigation.hasNumbers("300 m Gira a la derecha"))
    }
}
