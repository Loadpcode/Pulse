package com.xraypulse.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import com.xraypulse.app.data.local.ServerProfileEntity
import kotlin.math.abs

/**
 * Состояние перетаскивания строк вертикального списка (серверы внутри карточки
 * подписки, сами карточки подписок в главном списке).
 *
 * Ключевая инварианта: пока палец на экране, порядок в композиции не меняется.
 * Строки двигаются только через translationY, поэтому нет кадра, в котором
 * строка видна на новом месте до того, как её смещение приведено к нулю.
 */
class DragReorderState<T>(
    private val scope: CoroutineScope,
    private val spacingPx: Float,
    private val defaultRowHeightPx: Float,
    private val boundaryOvershootPx: Float = 0f,
    private val idOf: (T) -> Long,
    private val onDraggingChanged: (Boolean) -> Unit = {},
) {
    var order: List<T> by mutableStateOf(emptyList())
    var draggedId: Long? by mutableStateOf(null)
        private set
    var dragOffsetY: Float by mutableFloatStateOf(0f)
        private set
    var targetIndex: Int by mutableIntStateOf(-1)
        private set

    /** Высоты строк в пикселях; заполняются из composables через onSizeChanged. */
    val itemHeights = mutableStateMapOf<Long, Int>()

    val isDragging: Boolean get() = draggedId != null

    private val neighborOffsets = HashMap<Long, Animatable<Float, AnimationVector1D>>()
    private var neighborAnimJob: Job? = null
    private var dropJob: Job? = null

    // Гистерезис обмена: соседний слот занимаем после 60% шага, а не ровно на
    // границе, иначе строки мечутся при пограничном положении пальца.
    private val swapHysteresis = 0.6f

    private val neighborSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    private val dropSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 350f
    )

    fun heightOf(id: Long): Float = itemHeights[id]?.toFloat() ?: defaultRowHeightPx

    /** Верхняя граница слота [index] в текущем порядке, в пикселях. */
    fun slotTop(index: Int): Float {
        var y = 0f
        val last = index.coerceAtMost(order.size)
        for (i in 0 until last) {
            y += heightOf(idOf(order[i])) + spacingPx
        }
        return y
    }

    fun animatableFor(id: Long): Animatable<Float, AnimationVector1D> =
        neighborOffsets.getOrPut(id) { Animatable(0f) }

    private fun indexOf(id: Long?): Int =
        if (id == null) -1 else order.indexOfFirst { idOf(it) == id }

    /** Требуемое смещение строки-соседа при текущем целевом слоте перетаскиваемой строки. */
    fun requiredNeighborOffset(id: Long): Float {
        val from = indexOf(draggedId)
        val t = targetIndex
        if (from < 0 || t < 0) return 0f
        val idx = indexOf(id)
        if (idx < 0 || idx == from) return 0f
        return when {
            // Строки под перетаскиваемой уезжают вверх, освобождая слот.
            t > from && idx in (from + 1)..t -> -(slotTop(idx) - slotTop(idx - 1))
            t < from && idx in t until from -> slotTop(idx + 1) - slotTop(idx)
            else -> 0f
        }
    }

    fun onDragStart(id: Long) {
        dropJob?.cancel()
        dropJob = null
        neighborAnimJob?.cancel()
        neighborAnimJob = null
        draggedId = id
        dragOffsetY = 0f
        targetIndex = indexOf(id)
        onDraggingChanged(true)
    }

    fun onDrag(deltaY: Float) {
        if (indexOf(draggedId) < 0) return
        applyOffset(dragOffsetY + deltaY)
    }

    /** Компенсация автопрокрутки контейнера: контент уехал на delta — смещение догоняет. */
    fun onScrolled(scrollDeltaPx: Float) {
        if (!isDragging) return
        applyOffset(dragOffsetY + scrollDeltaPx)
    }

    private fun applyOffset(raw: Float) {
        val from = indexOf(draggedId)
        if (from < 0 || targetIndex < 0) return
        val lastIndex = order.lastIndex
        val minOffset = slotTop(0) - slotTop(from) - boundaryOvershootPx
        val maxOffset = slotTop(lastIndex) - slotTop(from) + boundaryOvershootPx
        dragOffsetY = raw.coerceIn(minOffset, maxOffset)
        updateTarget(from)
    }

    private fun updateTarget(from: Int) {
        if (order.isEmpty() || from !in order.indices) return
        val step = heightOf(idOf(order[from])) + spacingPx
        var t = targetIndex.coerceIn(0, order.lastIndex)
        var changed = false
        while (t < order.lastIndex &&
            dragOffsetY > (slotTop(t + 1) - slotTop(from)) - (1f - swapHysteresis) * step
        ) {
            t++
            changed = true
        }
        while (t > 0 &&
            dragOffsetY < (slotTop(t - 1) - slotTop(from)) + (1f - swapHysteresis) * step
        ) {
            t--
            changed = true
        }
        if (changed && t != targetIndex) {
            targetIndex = t
            animateNeighborsToTargets()
        }
    }

    private fun animateNeighborsToTargets() {
        neighborAnimJob?.cancel()
        neighborAnimJob = scope.launch {
            order.map { item ->
                async {
                    val target = requiredNeighborOffset(idOf(item))
                    animatableFor(idOf(item)).animateTo(target, neighborSpec)
                }
            }.awaitAll()
        }
    }

    /**
     * Итоговый порядок, который получится при отпускании в текущем целевом слоте.
     * Вызывается до начала доводки, чтобы отправить onReorderProfiles сразу.
     */
    fun pendingOrderIds(): List<Long>? {
        val from = indexOf(draggedId)
        val t = targetIndex
        if (from < 0 || t < 0 || order.size < 2) return null
        return order.toMutableList()
            .apply { add(t, removeAt(from)) }
            .map(idOf)
    }

    /**
     * Отпускание: доводим строку до слота, ждём соседей и только затем меняем
     * порядок в композиции. Сброс смещений и новый порядок попадают в один кадр.
     */
    fun beginDrop() {
        val from = indexOf(draggedId)
        val t = targetIndex
        if (from < 0 || t < 0) {
            resetDrag()
            return
        }
        dropJob?.cancel()
        dropJob = scope.launch {
            val finalOffset = slotTop(t) - slotTop(from)
            if (abs(dragOffsetY - finalOffset) > 0.5f) {
                animate(
                    initialValue = dragOffsetY,
                    targetValue = finalOffset,
                    animationSpec = dropSpec
                ) { value, _ -> dragOffsetY = value }
            }
            neighborAnimJob?.join()
            commit(from, t)
        }
    }

    private suspend fun commit(from: Int, t: Int) {
        val newOrder = order.toMutableList().apply { add(t, removeAt(from)) }
        // Все записи без промежуточной приостановки: рекомпозиция видит и нулевые
        // смещения, и новый порядок одновременно — кадра с прыжком нет.
        neighborOffsets.values.forEach { it.snapTo(0f) }
        targetIndex = -1
        draggedId = null
        dragOffsetY = 0f
        order = newOrder
        onDraggingChanged(false)
    }

    fun onDragCancel() {
        val id = draggedId ?: return
        dropJob?.cancel()
        dropJob = scope.launch {
            val from = indexOf(id)
            if (from >= 0 && abs(dragOffsetY) > 0.5f) {
                animate(
                    initialValue = dragOffsetY,
                    targetValue = 0f,
                    animationSpec = dropSpec
                ) { value, _ -> dragOffsetY = value }
            }
            neighborAnimJob?.cancel()
            neighborOffsets.values.forEach { it.snapTo(0f) }
            resetDrag()
        }
    }

    /** Строка ушла из композиции — сброс перетаскивания без перестановки. */
    fun onRowRemoved(id: Long) {
        neighborOffsets.remove(id)
        itemHeights.remove(id)
        if (draggedId == id) {
            dropJob?.cancel()
            neighborAnimJob?.cancel()
            resetDrag()
        }
    }

    /**
     * Обновление входного списка. Пока идёт перетаскивание, локальный порядок
     * сохраняется (обновления пинга подтягиваются по id), а изменение состава
     * серверов сбрасывает перетаскивание.
     */
    fun onSourceItemsChanged(source: List<T>) {
        if (!isDragging) {
            order = source
            return
        }
        if (order.map(idOf).toSet() != source.map(idOf).toSet()) {
            draggedId?.let { onRowRemoved(it) }
            order = source
            return
        }
        val byId = source.associateBy(idOf)
        order = order.map { byId[idOf(it)] ?: it }
    }

    private fun resetDrag() {
        targetIndex = -1
        draggedId = null
        dragOffsetY = 0f
        onDraggingChanged(false)
    }
}

/** Перетаскивание серверов внутри карточки подписки. */
typealias ServerDragReorderState = DragReorderState<ServerProfileEntity>
