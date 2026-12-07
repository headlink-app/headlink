package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
    @Test fun coordenadasEscritas() {
        assertEquals("-12.0453,-77.0311", Places.coordinatesOf("-12.0453, -77.0311"))
        assertEquals("40.4168,-3.7038", Places.coordinatesOf(" 40.4168 , -3.7038 "))
    }

    @Test fun direccionNoSonCoordenadas() {
        assertNull(Places.coordinatesOf("Av. Ejemplo 123, Lima"))
        assertNull(Places.coordinatesOf("Calle 12, 345"))
    }

    @Test fun wazeConBusquedaNecesitaCoordenadas() {
        assertEquals(true, Places.needsCoordinates("waze://?q=Av%20A&navigate=yes"))
        assertEquals(false, Places.needsCoordinates("waze://?ll=-12.0,-77.0&navigate=yes"))
        assertEquals(false, Places.needsCoordinates("waze://?favorite=work"))
    }
}
