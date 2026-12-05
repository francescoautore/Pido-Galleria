package it.pidogalleria.app

import androidx.compose.foundation.gestures.scrollBy

/** Uno scaglione: numero fisso (da 1) e i suoi elementi rimasti. */
internal class Batch<T>(val number: Int, val items: List<T>)

/**
 * Scaglioni stabili: ogni elemento resta nello scaglione in cui è comparso la prima volta.
 * Dopo un'eliminazione lo scaglione si accorcia, ma gli elementi dello scaglione successivo non
 * scalano dentro quello appena verificato. Gli elementi nuovi vanno in scaglioni nuovi in fondo.
 */
internal class StableBatcher<K> {
    private val assignment = HashMap<K, Int>()
    private var lastNumber = 0
    private var filledInLast = 0

    fun <T> split(items: List<T>, size: Int, keyOf: (T) -> K): List<Batch<T>> {
        val byNumber = sortedMapOf<Int, MutableList<T>>()
        items.forEach { item ->
            val key = keyOf(item)
            val number = assignment.getOrPut(key) {
                if (lastNumber == 0 || filledInLast >= size) {
                    lastNumber++
                    filledInLast = 0
                }
                filledInLast++
                lastNumber
            }
            byNumber.getOrPut(number) { mutableListOf() } += item
        }
        return byNumber.map { (number, list) -> Batch(number, list) }
    }
}

/**
 * Porta in cima allo schermo l'elemento con la chiave data (di solito l'intestazione dello
 * scaglione successivo). Gli elementi fuori schermo non hanno indice noto: si scorre a passi
 * finché la chiave compare, prima in avanti e poi indietro.
 */
internal suspend fun androidx.compose.foundation.lazy.LazyListState.scrollToKey(key: Any, maxSteps: Int = 300): Boolean {
    fun find() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.index
    for (direction in listOf(1f, -1f)) {
        var steps = 0
        while (steps++ < maxSteps) {
            find()?.let { index ->
                animateScrollToItem(index)
                return true
            }
            if (scrollBy(layoutInfo.viewportSize.height * 0.8f * direction) == 0f) break
        }
    }
    return false
}

internal suspend fun androidx.compose.foundation.lazy.grid.LazyGridState.scrollToKey(key: Any, maxSteps: Int = 300): Boolean {
    fun find() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.index
    for (direction in listOf(1f, -1f)) {
        var steps = 0
        while (steps++ < maxSteps) {
            find()?.let { index ->
                animateScrollToItem(index)
                return true
            }
            if (scrollBy(layoutInfo.viewportSize.height * 0.8f * direction) == 0f) break
        }
    }
    return false
}
