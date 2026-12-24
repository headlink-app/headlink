package headlink.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * El mapa con los colores del tema de Headlink (ADR 0022): un estilo de MapLibre hecho aquí, con los datos de
 * OpenStreetMap que sirve OpenFreeMap (esquema OpenMapTiles). Pocas capas a propósito: se mira de reojo y va por video.
 */
object MapStyle {
    const val TILES = "https://tiles.openfreemap.org/planet"
    private const val GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"
    const val SOURCE = "osm"
    const val POI = "poi"
    /** Capas de calles, para saber por cuál va el auto. */
    val ROADS = listOf("road-minor", "road-middle", "road-major", "road-motorway")
    const val ROAD_NAMES = "road-name-line"
    /** Las flechas del sentido van justo encima de esta capa: sobre las calles, bajo los edificios y los nombres. */
    const val ARROWS_ABOVE = "road-motorway"
    /** De más lejos serían puntos. */
    const val ARROWS_ZOOM = 15.0
    /** Pasajes y patios: sus flechas solo estorbarían. */
    val YARDS = listOf("service", "track")
    const val FUEL = "fuel"
    const val PARKING = "parking"

    /** Colores del mapa, sin transparencia (los del tema pueden tenerla). */
    data class Palette(
        val land: Int, val block: Int, val green: Int, val water: Int,
        val minor: Int, val major: Int, val motorway: Int, val label: Int, val accent: Int, val onAccent: Int,
    )

    fun palette(t: HomeTheme) = palette(t.dark, t.bgTop, t.bgBottom, t.fg, t.accent, t.onAccent, t.monochrome != null)

    fun palette(dark: Boolean, bgTop: Int, bgBottom: Int, textColor: Int, accent: Int, onAccent: Int, mono: Boolean): Palette {
        val bg = mix(bgTop, bgBottom, 0.5f)
        val land = if (dark) mix(bg, 0xFF000000.toInt(), 0.6f) else mix(bg, 0xFFFFFFFF.toInt(), 0.3f)
        val fg = over(textColor, land)
        // Un acento casi igual al fondo no dibujaría las calles: entonces, el color del texto.
        val ink = over(accent, land).takeIf { contrast(it, land) >= 2.0 } ?: fg
        return Palette(
            land = land,
            block = mix(land, fg, 0.05f),
            green = if (mono) mix(land, fg, 0.09f) else mix(land, if (dark) 0xFF2E7D4F.toInt() else 0xFF8FD19E.toInt(), if (dark) 0.3f else 0.45f),
            water = if (mono) mix(land, fg, 0.18f) else mix(land, if (dark) 0xFF1F5FA8.toInt() else 0xFF8CC4F0.toInt(), if (dark) 0.45f else 0.75f),
            minor = if (dark) mix(land, ink, 0.28f) else mix(land, fg, 0.14f),
            major = mix(land, ink, if (dark) 0.6f else 0.45f),
            motorway = mix(land, ink, if (dark) 0.85f else 0.7f),
            label = fg,
            accent = ink,
            onAccent = if (contrast(over(onAccent, ink), ink) >= 2.0) over(onAccent, ink) else land,
        )
    }

    /** [inclined]: con edificios en volumen. [language]: el de la app; los lugares con nombre en ese idioma lo usan (las calles, siempre el de su letrero). */
    fun json(p: Palette, language: String, inclined: Boolean = false): String {
        val layers = JSONArray()
        fun layer(id: String, type: String, source: String?, minzoom: Int? = null, filter: JSONArray? = null, layout: JSONObject? = null, paint: JSONObject) {
            layers.put(JSONObject().put("id", id).put("type", type).put("paint", paint).apply {
                if (source != null) put("source", SOURCE).put("source-layer", source)
                minzoom?.let { put("minzoom", it) }
                filter?.let { put("filter", it) }
                layout?.let { put("layout", it) }
            })
        }
        fun fill(id: String, source: String, color: Int, minzoom: Int? = null, filter: JSONArray? = null) =
            layer(id, "fill", source, minzoom, filter, paint = JSONObject().put("fill-color", hex(color)))
        fun road(id: String, color: Int, minzoom: Int, classes: List<String>, vararg width: Number) =
            layer(id, "line", "transportation", minzoom, isOneOf(classes),
                JSONObject().put("line-cap", "round").put("line-join", "round"),
                JSONObject().put("line-color", hex(color)).put("line-width", grow(*width)))

        layer("land", "background", null, paint = JSONObject().put("background-color", hex(p.land)))
        fill("green", "landcover", p.green, filter = isOneOf(listOf("grass", "wood")))
        // La capa `park` no va: son zonas protegidas, como todo el Centro Histórico de Lima, no jardines (esos están en landcover).
        fill("water", "water", p.water)
        layer("waterway", "line", "waterway", 11, paint = JSONObject().put("line-color", hex(p.water)).put("line-width", grow(11, 1, 17, 5)))
        if (!inclined) fill("building", "building", p.block, 15)
        road("road-minor", p.minor, 12, listOf("minor", "service", "track"), 12, 0.5, 15, 3, 17, 11, 19, 26)
        road("road-middle", mix(p.minor, p.major, 0.45f), 10, listOf("tertiary", "secondary"), 10, 0.8, 14, 4, 17, 17, 19, 34)
        road("road-major", p.major, 7, listOf("primary", "trunk"), 7, 0.8, 14, 6, 17, 22, 19, 42)
        road("road-motorway", p.motorway, 5, listOf("motorway"), 5, 0.8, 14, 7, 17, 25, 19, 46)

        // Sobre las calles y bajo los nombres; algo transparentes, para no perder la calle que tapan.
        if (inclined) layer("building", "fill-extrusion", "building", 14, JSONArray().put("!").put(JSONArray().put("has").put("hide_3d")),
            paint = JSONObject().put("fill-extrusion-color", hex(mix(p.land, p.label, 0.2f))).put("fill-extrusion-opacity", 0.75)
                .put("fill-extrusion-height", get("render_height")).put("fill-extrusion-base", get("render_min_height")))

        fun text(size: JSONArray, field: Any, line: Boolean) = JSONObject()
            .put("text-field", field).put("text-size", size).put("text-font", JSONArray().put(if (line) "Noto Sans Regular" else "Noto Sans Bold"))
            .apply { if (line) put("symbol-placement", "line").put("symbol-spacing", 320) else put("text-max-width", 8) }
        val halo = JSONObject().put("text-color", hex(p.label)).put("text-halo-color", hex(p.land)).put("text-halo-width", 1.8)
        // Casi invisible: solo para preguntarle al mapa cómo se llama la calle por la que va el auto.
        layer(ROAD_NAMES, "line", "transportation_name", 12, paint = JSONObject().put("line-color", hex(p.land)).put("line-opacity", 0.01).put("line-width", 6))
        layer("road-name", "symbol", "transportation_name", 13, layout = text(grow(13, 12, 17, 19), get("name"), line = true), paint = halo)
        layer("place-name", "symbol", "place", null, isOneOf(listOf("city", "town", "village", "suburb", "neighbourhood")),
            text(grow(8, 14, 15, 17), JSONArray().put("coalesce").put(get("name:$language")).put(get("name")), line = false), halo)
        return JSONObject().put("version", 8).put("glyphs", GLYPHS)
            .put("sources", JSONObject().put(SOURCE, JSONObject().put("type", "vector").put("url", TILES)))
            .put("layers", layers).toString()
    }

    private fun get(field: String) = JSONArray().put("get").put(field)

    private fun isOneOf(classes: List<String>) =
        JSONArray().put("match").put(get("class")).put(JSONArray(classes)).put(true).put(false)

    /** Pares nivel de acercamiento → grosor o tamaño. */
    private fun grow(vararg stops: Number) = JSONArray().put("interpolate").put(JSONArray().put("exponential").put(1.4)).put(JSONArray().put("zoom"))
        .apply { stops.forEach { put(it) } }

    fun hex(c: Int) = String.format(java.util.Locale.ROOT, "#%06X", c and 0xFFFFFF)

    /** [a] con [t] de [b], opaco. */
    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * t).toInt().coerceIn(0, 255) shl s
        return 0xFF000000.toInt() or ch(16) or ch(8) or ch(0)
    }

    /** Un color con transparencia sobre otro opaco. */
    fun over(top: Int, below: Int) = mix(below, top, (top ushr 24) / 255f)

    fun contrast(a: Int, b: Int): Double {
        fun lum(c: Int): Double {
            fun ch(s: Int) = (((c shr s) and 0xFF) / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
        }
        val (hi, lo) = listOf(lum(a), lum(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
}
