package headlink.app

import headlink.app.VoiceCommand.MediaAction
import org.junit.Test
import kotlin.test.assertEquals

class VoiceCommandTest {

    private fun parse(s: String) = VoiceCommand.parse(s)

    @Test
    fun casaYTrabajo() {
        assertEquals(VoiceCommand.GoPlace(Places.HOME), parse("Llévame a casa"))
        assertEquals(VoiceCommand.GoPlace(Places.HOME), parse("navega a mi casa"))
        assertEquals(VoiceCommand.GoPlace(Places.HOME), parse("casa"))
        assertEquals(VoiceCommand.GoPlace(Places.WORK), parse("vamos al trabajo"))
        assertEquals(VoiceCommand.GoPlace(Places.WORK), parse("Cómo llego a la oficina"))
        assertEquals(VoiceCommand.GoPlace(Places.HOME), parse("Ok, por favor llévame a casa"))
    }

    @Test
    fun destinoLibreConservaTildesYMayusculas() {
        assertEquals(VoiceCommand.Navigate("Larcomar"), parse("Llévame a Larcomar"))
        assertEquals(VoiceCommand.Navigate("Jesús María"), parse("navega a Jesús María"))
        assertEquals(VoiceCommand.Navigate("aeropuerto"), parse("llévame al aeropuerto"))
        assertEquals(VoiceCommand.Navigate("Av. Javier Prado 123"), parse("ruta a Av. Javier Prado 123"))
    }

    @Test
    fun abrirApps() {
        assertEquals(VoiceCommand.OpenApp("youtube"), parse("Abre YouTube"))
        assertEquals(VoiceCommand.OpenApp("google maps"), parse("abrir Google Maps"))
    }

    @Test
    fun musica() {
        assertEquals(VoiceCommand.Play("Soda Stereo", "spotify"), parse("Pon Soda Stereo en Spotify"))
        assertEquals(VoiceCommand.Play("música para manejar", null), parse("pon música para manejar"))
        assertEquals(VoiceCommand.Media(MediaAction.PAUSE), parse("Pausa"))
        assertEquals(VoiceCommand.Media(MediaAction.PLAY), parse("continúa"))
        assertEquals(VoiceCommand.Media(MediaAction.NEXT), parse("siguiente canción"))
        assertEquals(VoiceCommand.Media(MediaAction.PREVIOUS), parse("la anterior"))
    }

    @Test
    fun buscarSoloMuestraResultados() {
        assertEquals(VoiceCommand.Search("el rey león", "youtube"), parse("Busca el rey león en YouTube"))
        assertEquals(VoiceCommand.Search("Soda Stereo", null), parse("búscame Soda Stereo"))
        assertEquals(VoiceCommand.Play("el rey león", "youtube"), parse("reproduce el rey león en YouTube"))
    }

    @Test
    fun pantallas() {
        assertEquals(VoiceCommand.Home, parse("volver al inicio"))
        assertEquals(VoiceCommand.Split, parse("pantalla dividida"))
    }

    @Test
    fun desconocido() {
        assertEquals(VoiceCommand.Unknown("qué hora es"), parse("qué hora es"))
    }

    @Test
    fun destinoDelBotonIrA() {
        assertEquals(VoiceCommand.Navigate("el aeropuerto"), VoiceCommand.destination("el aeropuerto"))
        assertEquals(VoiceCommand.Navigate("Miraflores"), VoiceCommand.destination("a Miraflores"))
        assertEquals(VoiceCommand.Navigate("Jockey Plaza"), VoiceCommand.destination("al Jockey Plaza"))
        assertEquals(VoiceCommand.GoPlace(Places.HOME), VoiceCommand.destination("a casa"))
        assertEquals(VoiceCommand.GoPlace(Places.WORK), VoiceCommand.destination("la oficina"))
        assertEquals(VoiceCommand.Navigate("Larcomar"), VoiceCommand.destination("llévame a Larcomar"))
    }

    @Test
    fun mensajes() {
        assertEquals(VoiceCommand.ReadMessages, parse("Lee mis mensajes"))
        assertEquals(VoiceCommand.ReadMessages, parse("léeme los mensajes nuevos"))
        assertEquals(VoiceCommand.ReadMessages, parse("¿Qué mensajes tengo?"))
        assertEquals(VoiceCommand.ReadMessages, parse("leer whatsapp"))
        assertEquals(VoiceCommand.Reply(null), parse("Responde"))
        assertEquals(VoiceCommand.Reply(null), parse("contesta el mensaje"))
        assertEquals(VoiceCommand.Reply("llego en diez minutos"), parse("Dile que llego en diez minutos"))
        assertEquals(VoiceCommand.Reply("ya salí de la Oficina"), parse("respóndele que ya salí de la Oficina"))
    }

    @Test
    fun respuestasSiNo() {
        assertEquals(VoiceCommand.Answer.YES, VoiceCommand.answer("Sí"))
        assertEquals(VoiceCommand.Answer.YES, VoiceCommand.answer("sí, envíalo"))
        assertEquals(VoiceCommand.Answer.YES, VoiceCommand.answer("Mándalo"))
        assertEquals(VoiceCommand.Answer.NO, VoiceCommand.answer("No"))
        assertEquals(VoiceCommand.Answer.NO, VoiceCommand.answer("no, cancela"))
        assertEquals(VoiceCommand.Answer.OTHER, VoiceCommand.answer("llego en diez"))
        assertEquals("llego tarde", VoiceCommand.replyThat("sí, dile que llego tarde"))
        assertEquals(null, VoiceCommand.replyThat("llego tarde"))
    }

    @Test
    fun lecturaAutomatica() {
        assertEquals(VoiceCommand.AutoRead(false), parse("No leas mis mensajes"))
        assertEquals(VoiceCommand.AutoRead(false), parse("deja de leer los mensajes"))
        assertEquals(VoiceCommand.AutoRead(false), parse("silencia los whatsapp"))
        assertEquals(VoiceCommand.AutoRead(true), parse("Lee mis mensajes automáticamente"))
        assertEquals(VoiceCommand.AutoRead(true), parse("activa la lectura de mensajes"))
        assertEquals(VoiceCommand.ReadMessages, parse("lee mis mensajes"))
    }
}
