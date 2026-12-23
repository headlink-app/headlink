package headlink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager

/**
 * Contactos con teléfono y llamadas para «llama a Ana» y el widget «Contactos favoritos». La elección por nombre está en [ContactMatch]. Sin Shizuku:
 * permisos normales (contactos y llamadas) que se dan una vez en el teléfono. El audio de la llamada va por el
 * Bluetooth del auto, como cualquier llamada.
 */
object Contacts {

    data class Contact(val name: String, val number: String)

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)

    fun allowed(context: Context): Boolean =
        PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Un número por contacto: el predeterminado, si no el móvil, si no el primero. */
    fun withPhone(context: Context): List<Contact> {
        val rows = ArrayList<Triple<String, String, Int>>() // nombre, número, prioridad (menor = mejor)
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)?.trim().orEmpty()
                val number = c.getString(1)?.trim().orEmpty()
                if (name.isEmpty() || number.isEmpty()) continue
                rows.add(Triple(name, number, rank(c.getInt(3) != 0, c.getInt(2))))
            }
        }
        return rows.groupBy { it.first }.map { (name, list) -> Contact(name, list.minBy { it.third }.second) }
    }

    /** Qué número usar de un contacto (menor = mejor): el predeterminado, el móvil, cualquier otro. */
    private fun rank(primary: Boolean, type: Int) = when {
        primary -> 0
        type == Phone.TYPE_MOBILE -> 1
        else -> 2
    }

    /** Contacto marcado con estrella en el teléfono; `photo` = URI de su foto o `null`. */
    data class Favorite(val id: Long, val name: String, val number: String, val photo: String?)

    /** Pruebas de la versión debug: favoritos inventados en lugar de los del teléfono. */
    @Volatile var fakeFavorites: List<Favorite>? = null

    /** Hasta [max] favoritos con teléfono, por nombre (un número por contacto, como [withPhone]); vacío sin permiso. */
    fun favorites(context: Context, max: Int): List<Favorite> {
        fakeFavorites?.let { return it.take(max) }
        if (!allowed(context)) return emptyList()
        val rows = ArrayList<Pair<Favorite, Int>>()
        runCatching {
            context.contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY, Phone.PHOTO_URI),
                "${Phone.STARRED} = 1", null, "${Phone.SORT_KEY_PRIMARY} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)?.trim().orEmpty()
                    val number = c.getString(2)?.trim().orEmpty()
                    if (name.isEmpty() || number.isEmpty()) continue
                    rows += Favorite(c.getLong(0), name, number, c.getString(5)) to rank(c.getInt(4) != 0, c.getInt(3))
                }
            }
        }.onFailure { SessionLog.log("Contactos: no se pudieron leer los favoritos (${it.javaClass.simpleName})") }
        return rows.groupBy { it.first.id }.values.map { same -> same.minBy { it.second }.first }.take(max)
    }

    /** Foto de un contacto reducida a unos [sizePx]; `null` si no se puede leer. */
    fun photo(context: Context, uri: String, sizePx: Int): Bitmap? = runCatching {
        val resolver = context.contentResolver
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it, null, options) }
        options.inSampleSize = (minOf(options.outWidth, options.outHeight) / sizePx).coerceAtLeast(1)
        options.inJustDecodeBounds = false
        resolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull()

    /** Pruebas de la versión debug: anota la llamada en el registro en vez de hacerla. */
    @Volatile var dryRun = false

    /** Llama sin abrir nada en el teléfono (Telecom); `false` si Android no lo permitió. */
    fun call(context: Context, number: String): Boolean = if (dryRun) {
        SessionLog.log("Llamada (prueba, no se llamó)")
        true
    } else try {
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), Bundle())
        true
    } catch (e: SecurityException) {
        SessionLog.log("Llamada: sin permiso ($e)")
        false
    }
}
