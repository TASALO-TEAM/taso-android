package com.tasalo.android.data.parse

import com.tasalo.android.domain.AppMessage
import com.tasalo.android.domain.Change
import com.tasalo.android.domain.Currencies
import com.tasalo.android.domain.QvaPay
import com.tasalo.android.domain.Rate
import com.tasalo.android.domain.RateGroups
import com.tasalo.android.domain.Source
import com.tasalo.android.domain.YearApi
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Parseo tolerante (plan §2.5). Trabaja sobre JsonElement en lugar de DTOs rígidos:
 * cualquier campo raro se ignora y un JSON corrupto devuelve null, nunca lanza.
 */
object Parsers {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private fun root(text: String): JsonObject? =
        try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        }

    private fun isOk(o: JsonObject): Boolean = (o["ok"] as? JsonPrimitive)?.booleanOrNull == true

    /** Acepta número, o string con coma decimal ("365,5") y miles ("1.234,5"). */
    fun number(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        val raw = p.contentOrNull?.trim()?.replace(" ", "") ?: return null
        if (raw.isEmpty() || raw.equals("null", true)) return null
        val normalized = when {
            raw.contains('.') && raw.contains(',') -> raw.replace(".", "").replace(',', '.')
            raw.contains(',') -> raw.replace(',', '.')
            else -> raw
        }
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun change(e: JsonElement?): Change =
        when ((e as? JsonPrimitive)?.contentOrNull?.lowercase()) {
            "up" -> Change.UP
            "down" -> Change.DOWN
            else -> Change.NEUTRAL
        }

    /** Una fuente puede no traer `rate`: rate = sell ?: buy; sin ninguno de los tres se descarta. */
    fun rate(code: String, e: JsonElement?): Rate? {
        val o = e as? JsonObject ?: return null
        val buy = number(o["buy"])
        val sell = number(o["sell"])
        val rate = number(o["rate"]) ?: sell ?: buy ?: return null
        return Rate(
            code, rate, buy, sell, change(o["change"]), number(o["prev_rate"]),
            name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
            group = (o["group"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in RateGroups.ORDER },
            tier = (o["tier"] as? JsonPrimitive)?.contentOrNull?.takeIf { it == "market" || it == "reference" },
            offers = number(o["offers"])?.toInt(),
            order = number(o["order"])?.toInt(),
        )
    }

    /** Con catálogo de la API (group/order) manda el catálogo; sin él, el orden de respaldo de cada fuente. */
    fun sortRates(list: List<Rate>, source: Source? = null): List<Rate> {
        val index: (String) -> Int = if (source == Source.QVAPAY) QvaPay::orderIndex else Currencies::orderIndex
        return list.sortedWith(
            compareBy<Rate>(
                { RateGroups.ORDER.indexOf(it.group).let { i -> if (i < 0) RateGroups.ORDER.size else i } },
                { if (it.group != null) it.order ?: Int.MAX_VALUE else index(it.currency) },
                { it.currency },
            ),
        )
    }

    /** Fuente vacía, ausente o `null` = lista vacía, no error. */
    fun source(e: JsonElement?, which: Source? = null): List<Rate> {
        val o = e as? JsonObject ?: return emptyList()
        // En QvaPay "CUP" es un metodo de pago (Banco CUP), no la moneda base: se conserva.
        val parsed = o.entries.mapNotNull { (code, value) ->
            if (which != Source.QVAPAY && code.uppercase() in Currencies.IGNORED) null else rate(code, value)
        }
        return sortRates(parsed, which)
    }

    /** `/tasas/latest` -> ok == true && data != null; si no, null. */
    fun latest(text: String): Map<Source, List<Rate>>? {
        val r = root(text) ?: return null
        if (!isOk(r)) return null
        val data = r["data"] as? JsonObject ?: return null
        return Source.entries.associateWith { source(data[it.id], it) }
    }

    /** Endpoints por fuente (`{source, rates, updated_at}` sin `ok`): devuelve el objeto `rates`. */
    fun ratesObject(text: String): JsonObject? = root(text)?.get("rates") as? JsonObject

    fun data(text: String): JsonObject? = root(text)?.get("data") as? JsonObject

    /** `/year/state` -> exige ok == true. Solo se usan progress.* y quote.quote. */
    fun year(text: String): YearApi? {
        val r = root(text) ?: return null
        if (!isOk(r)) return null
        val progress = r["progress"] as? JsonObject
        val quote = (r["quote"] as? JsonObject)?.get("quote")
            ?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return YearApi(
            year = number(progress?.get("year"))?.toInt(),
            percent = number(progress?.get("percent")),
            daysLeft = number(progress?.get("days_left"))?.toInt(),
            quote = quote,
        )
    }

    /** Fecha ISO de FastAPI: con zona ("...+00:00" o "Z") o sin ella (se toma como UTC). */
    fun instant(text: String?): Instant? {
        if (text.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }.getOrNull()
    }

    /**
     * `/app/messages` -> exige ok == true y `data` como lista. Los mensajes sin id, título o cuerpo
     * se descartan; devuelve los más nuevos primero.
     */
    fun messages(text: String): List<AppMessage>? {
        val r = root(text) ?: return null
        if (!isOk(r)) return null
        val data = r["data"] as? JsonArray ?: return null
        return data.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val id = number(o["id"])?.toLong() ?: return@mapNotNull null
            val title = (o["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val body = (o["body"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (title.isEmpty() || body.isEmpty()) return@mapNotNull null
            val format = (o["format"] as? JsonPrimitive)?.contentOrNull?.lowercase()
            AppMessage(
                id = id,
                title = title,
                body = body,
                format = if (format == "markdown") "markdown" else "telegram",
                createdAt = instant((o["created_at"] as? JsonPrimitive)?.contentOrNull),
            )
        }.sortedByDescending { it.id }
    }
}
