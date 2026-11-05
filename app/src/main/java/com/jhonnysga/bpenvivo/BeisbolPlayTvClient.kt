package com.jhonnysga.bpenvivo

import java.io.IOException
import java.text.Normalizer

/**
 * Fuente principal de BéisbolPlay desde la 4.0.0: la página pública
 * beisbolplay.com/tv/ (HTML sin sesión). Cada tarjeta enlaza a
 * `bmPlayer.php?idc=<id>`, trae la imagen de la tarjeta y, en el `alt`
 * de la imagen (y en el texto del segundo enlace), la descripción:
 * "Equipo A vs Equipo B </br> 07:00 PM" en los juegos, o el nombre del
 * canal fijo ("Cardenales Network </br> ").
 *
 * La URL del stream sale del propio bmPlayer: su HTML trae en claro
 * `var source = { hls: 'https://rumble.com/live-hls-dvr/.../playlist.m3u8' }`,
 * que responde sin cabeceras especiales.
 *
 * Respaldo Dailymotion (decisión expresa de Jhon, 04/11/2026):
 *  - Si /tv/ falla o no trae tarjetas, quien llama carga la lista de
 *    Dailymotion como siempre.
 *  - Por canal: solo los canales FIJOS (alt sin hora y sin " vs ") se
 *    cruzan con la lista en vivo de Dailymotion, y solo por nombre
 *    seguro (el título normalizado de Dailymotion contiene el nombre
 *    normalizado del canal, o viceversa); el id encontrado queda en
 *    `StreamItem.dmId`. Los juegos NO se emparejan automáticamente:
 *    sus títulos en Dailymotion son genéricos ("CANAL 1"...) y
 *    adivinar el par sería peor que no tener respaldo. Si el cruce
 *    falla, se ignora sin romper la lista.
 *
 * Todas las funciones hacen red: llamar fuera del hilo principal.
 */
object BeisbolPlayTvClient {

    private const val TV_URL = "https://www.beisbolplay.com/tv/"
    private const val PLAYER_BASE = "https://www.beisbolplay.com/bmPlayer.php?idc="

    /** <a href="...bmPlayer.php?idc=N"> ... </a> */
    private val ANCHOR_REGEX = Regex(
        """<a[^>]*href="https://www\.beisbolplay\.com/bmPlayer\.php\?idc=(\d+)"[^>]*>(.*?)</a>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    /**
     * <img ...> consciente de comillas: el `alt` contiene el texto
     * "</br>", cuyo '>' cerraría la etiqueta con un regex ingenuo.
     */
    private val IMG_REGEX = Regex(
        """<img\b(?:[^>"']|"[^"]*"|'[^']*')*>""",
        RegexOption.IGNORE_CASE
    )
    private val SRC_REGEX = Regex("""\bsrc\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
    private val ALT_REGEX = Regex("""\balt\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val BR_REGEX = Regex("""<\s*/?\s*br\s*/?\s*>""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val TIME_REGEX = Regex("""\d{1,2}:\d{2}\s*[AP]M""", RegexOption.IGNORE_CASE)
    private val HLS_REGEX = Regex("""hls\s*:\s*'([^']+)'""")

    private val HEADERS = mapOf(
        "User-Agent" to DailymotionClient.USER_AGENT,
        "Referer" to "https://www.beisbolplay.com/"
    )

    /** Tarjeta de /tv/ ya interpretada, antes de resolver su HLS. */
    private data class Card(
        val idc: String,
        val channel: String?,
        val title: String,
        val programa: String?,
        val cardImage: String?,
        /** Canal fijo: alt sin hora y sin " vs " (ej. Cardenales Network). */
        val isFixed: Boolean
    )

    /**
     * Canales de /tv/ con la URL HLS de Rumble ya resuelta en
     * `streamUrl`. Devuelve lista vacía si la página no trae tarjetas
     * (quien llama decide el respaldo); lanza IOException si la página
     * no se puede descargar.
     */
    @Throws(IOException::class)
    fun fetchChannels(): List<StreamItem> {
        val html = Net.get(TV_URL, HEADERS)
        val cards = parseCards(html)
        if (cards.isEmpty()) return emptyList()
        // Resolver el HLS de cada tarjeta (son pocas: 6-8 por jornada).
        val items = cards.map { card ->
            val hls = runCatching {
                val playerHtml = Net.get(PLAYER_BASE + card.idc, HEADERS)
                HLS_REGEX.find(playerHtml)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            }.getOrNull()
            StreamItem(
                id = card.idc,
                title = card.title,
                thumbnail = card.cardImage,
                channel = card.channel,
                logo = null,
                programa = card.programa,
                streamUrl = hls,
                cardImage = card.cardImage
            )
        }
        return attachDmFallback(items, cards)
    }

    /**
     * URL reproducible de un ítem de BéisbolPlay: la directa de Rumble
     * si existe; si no, el respaldo Dailymotion emparejado (dmId); y si
     * tampoco hay par, el flujo Dailymotion clásico por el id del ítem
     * (los ítems que vienen de Dailymotion traen su id de video ahí).
     */
    @Throws(IOException::class)
    fun resolveUrl(item: StreamItem): String {
        item.streamUrl?.takeIf { it.isNotBlank() }?.let { return it }
        item.dmId?.takeIf { it.isNotBlank() }
            ?.let { return DailymotionClient.extractStreamUrl(it) }
        return DailymotionClient.extractStreamUrl(item.id)
    }

    /**
     * Parsea las tarjetas de /tv/. Cada canal aparece dos veces (un
     * enlace con la imagen y otro con el texto); se deduplica por idc
     * prefiriendo la versión con imagen.
     */
    private fun parseCards(html: String): List<Card> {
        val byIdc = LinkedHashMap<String, Card>()
        for (m in ANCHOR_REGEX.findAll(html)) {
            val idc = m.groupValues[1]
            val body = m.groupValues[2]
            val imgTag = IMG_REGEX.find(body)?.value
            val imgSrc = imgTag?.let { SRC_REGEX.find(it)?.groupValues?.get(1) }
            val alt = imgTag?.let { ALT_REGEX.find(it)?.groupValues?.get(1) }
            // Descripción: el alt de la imagen; si falta, el texto del enlace.
            val rawDesc = alt?.takeIf { it.isNotBlank() } ?: body
            val card = buildCard(idc, rawDesc, imgSrc) ?: continue
            val prev = byIdc[idc]
            if (prev == null || (prev.cardImage == null && card.cardImage != null)) {
                byIdc[idc] = card
            }
        }
        return byIdc.values.toList()
    }

    /**
     * Interpreta la descripción cruda de una tarjeta:
     * "Descripción </br> 07:00 PM" → descripción + hora por separado.
     *  - Juego (descripción con " vs "): la descripción ES el programa;
     *    el canal se deriva con el nombrado clásico de DailymotionClient
     *    (normalmente null → la UI muestra el título).
     *  - Canal fijo (sin " vs " y sin hora): el canal es el propio
     *    nombre de la tarjeta.
     * El programa es el texto completo limpio, con la hora separada por
     * " • " cuando viene.
     */
    private fun buildCard(idc: String, rawDesc: String, imgSrc: String?): Card? {
        val parts = rawDesc.split(BR_REGEX)
            .map { cleanText(it) }
            .filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val desc = parts[0]
        val time = parts.drop(1)
            .firstNotNullOfOrNull { p -> TIME_REGEX.find(p)?.value }
        val programa = if (time != null) "$desc • $time" else desc
        val isGame = desc.contains(" vs ", ignoreCase = true)
        val isFixed = !isGame && time == null
        val channel = when {
            isFixed -> desc
            else -> DailymotionClient.channelName(desc)
        }
        return Card(
            idc = idc,
            channel = channel,
            title = desc,
            programa = programa,
            cardImage = imgSrc?.takeIf { it.isNotBlank() },
            isFixed = isFixed
        )
    }

    /** Quita etiquetas reales, entidades básicas y espacios sobrantes. */
    private fun cleanText(s: String): String = s
        .replace(TAG_REGEX, " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Cruce seguro con Dailymotion: solo canales fijos y solo por
     * nombre. Cualquier fallo del cruce se ignora (la lista de /tv/
     * queda intacta, sin respaldo en esos canales).
     */
    private fun attachDmFallback(items: List<StreamItem>, cards: List<Card>): List<StreamItem> {
        val fixedIds = cards.filter { it.isFixed }.map { it.idc }.toSet()
        if (fixedIds.isEmpty()) return items
        val dmLive = runCatching { DailymotionClient.fetchLive() }.getOrNull().orEmpty()
        if (dmLive.isEmpty()) return items
        return items.map { item ->
            if (item.id !in fixedIds) return@map item
            val chanNorm = normalize(item.channel ?: return@map item)
            if (chanNorm.length < 4) return@map item
            val match = dmLive.firstOrNull { dm ->
                val tNorm = normalize(dm.title).split(" ")
                    .filter { it != "PROTECTION" }
                    .joinToString(" ")
                tNorm.length >= 4 && (tNorm.contains(chanNorm) || chanNorm.contains(tNorm))
            }
            match?.let { item.copy(dmId = it.id) } ?: item
        }
    }

    /** Mayúsculas, sin acentos, solo [A-Z0-9] y espacios simples. */
    private fun normalize(s: String): String {
        val noAccents = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return noAccents.uppercase()
            .replace(Regex("[^A-Z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }
}
