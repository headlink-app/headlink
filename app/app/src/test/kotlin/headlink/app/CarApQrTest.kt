package headlink.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarApQrTest {
    @Test
    fun standardWifiQr() {
        assertEquals(CarApLink.CarAp("Radio 5G", "clave;123"), CarApLink.parseQr("WIFI:T:WPA;S:Radio 5G;P:clave\\;123;H:false;;"))
    }

    @Test
    fun openWifiQr() {
        assertEquals(CarApLink.CarAp("CarAP", ""), CarApLink.parseQr("WIFI:S:CarAP;T:nopass;;"))
    }

    @Test
    fun linkWithQuery() {
        // Formato de los radios CarbitLink: ssid, pwd e ip en la consulta (otros campos se ignoran).
        assertEquals(
            CarApLink.CarAp("EC-AP-1234", "12345678", "192.168.43.1"),
            CarApLink.parseQr("http://example.com/d?action=512&ssid=EC-AP-1234&pwd=12345678&ip=192.168.43.1&sn=X"),
        )
        assertEquals(CarApLink.CarAp("Mi radio", "a&b=c1234"), CarApLink.parseQr("https://example.com/?ssid=Mi%20radio&pwd=a%26b%3Dc1234"))
    }

    @Test
    fun withoutNetworkName() {
        assertNull(CarApLink.parseQr("https://example.com/?name=EC-KY&ip=1.2.3.4"))
        assertNull(CarApLink.parseQr("hola"))
        assertNull(CarApLink.parseQr("WIFI:T:WPA;P:x;;"))
    }
}
