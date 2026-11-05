package com.jhonnysga.bpenvivo

/**
 * Una transmisión en vivo (canal BeisbolPlay o Thundernet).
 *
 * Fuentes de BéisbolPlay:
 *  - Principal (desde 4.0.0): beisbolplay.com/tv/ → bmPlayer → HLS
 *    directa de Rumble ya resuelta en [streamUrl]; el id es el idc del
 *    canal en beisbolplay.com.
 *  - Respaldo: Dailymotion (canal bpenvivo). En los ítems que vienen de
 *    Dailymotion el id ES el ID del video y la URL se extrae al
 *    reproducir; en los de /tv/, [dmId] guarda el ID de Dailymotion
 *    emparejado por nombre seguro (solo canales fijos), si lo hay.
 */
data class StreamItem(
    val id: String,
    val title: String,
    val thumbnail: String?,
    val channel: String?,
    val logo: String?,
    /** Lo que está transmitiendo ahora (ej: "Navegantes vs Cardenales"). */
    val programa: String? = null,
    /** URL HLS directa ya resuelta (Rumble), si la fuente la trae. */
    val streamUrl: String? = null,
    /** Imagen de la tarjeta del canal en beisbolplay.com/tv/. */
    val cardImage: String? = null,
    /** ID de Dailymotion emparejado de forma segura (respaldo). */
    val dmId: String? = null
)
