package headlink.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager

/**
 * Contactos con teléfono y llamadas para «llama a Ana». La elección por nombre está en [ContactMatch]. Sin Shizuku:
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
                val rank = when {
                    c.getInt(3) != 0 -> 0
                    c.getInt(2) == Phone.TYPE_MOBILE -> 1
                    else -> 2
                }
                rows.add(Triple(name, number, rank))
            }
        }
        return rows.groupBy { it.first }.map { (name, list) -> Contact(name, list.minBy { it.third }.second) }
    }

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
