package com.tasalo.android.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tasalo.android.AppContainer
import com.tasalo.android.container
import com.tasalo.android.data.parse.Parsers
import com.tasalo.android.domain.AlertNotices
import com.tasalo.android.domain.OrderNotices
import com.tasalo.android.diag.DiagnosticLog
import com.tasalo.android.widget.WidgetUpdater
import java.util.concurrent.TimeUnit

/** Refresca el caché y actualiza los widgets. Es el único camino de red en segundo plano. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            val container = applicationContext.container
            // El fondo de grafico de los widgets sale del resumen de 30 dias guardado; va antes de las tasas para que
            // la relectura que dispara el cache ya lo vea (los widgets no usan la red).
            container.historyRepository.summary()
            val result = container.repository.refreshAll()
            if (result.allOk) {
                DiagnosticLog.i("Worker", "refresco en segundo plano correcto")
            } else {
                DiagnosticLog.w("Worker", "refresco parcial: tasas=${result.rates} año=${result.year}")
            }
            if (result.anyOk) container.settingsStore.setLastBackgroundRefresh(System.currentTimeMillis())
            // Se actualizan siempre: aunque falle la red, los widgets deben poder atenuarse por datos viejos.
            WidgetUpdater.updateAll(applicationContext)
            if (result.anyOk) notifyNewAlerts(container)
            // Los pedidos vienen de otro servidor (taso-inv): se consultan aunque las tasas hayan fallado.
            notifyOrders(container)
            if (result.anyOk || runAttemptCount >= 2) Result.success() else Result.retry()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // WorkManager cancela el trabajo al reprogramarlo o al abrir la app: es normal, no un fallo.
            DiagnosticLog.i("Worker", "refresco en segundo plano interrumpido (se reprograma)")
            throw e
        } catch (e: Exception) {
            DiagnosticLog.e("Worker", "el refresco en segundo plano falló", e)
            if (runAttemptCount >= 2) Result.failure() else Result.retry()
        }
    }
}

/** Aviso local de alertas nuevas del bot (solo si la persona lo activo). Un fallo aqui nunca debe tumbar el refresco. */
private suspend fun RefreshWorker.notifyNewAlerts(container: AppContainer) {
    runCatching {
        val settings = container.settingsStore.current()
        if (!settings.alertNotifications) return
        val json = container.cacheStore.current().messagesJson ?: return
        val messages = Parsers.messages(json) ?: return
        // Primer aviso de todos: lo que ya habia publicado no cuenta, solo lo que llegue despues.
        if (settings.lastNotifiedMessageId == 0L && settings.lastSeenMessageId == 0L && messages.isNotEmpty()) {
            container.settingsStore.setLastNotifiedMessageId(messages.maxOf { it.id })
            return
        }
        val pending = AlertNotices.pending(messages, settings.lastNotifiedMessageId, settings.lastSeenMessageId)
        val notice = AlertNotices.notice(pending) ?: return
        if (AlertNotifier.show(applicationContext, notice)) container.settingsStore.setLastNotifiedMessageId(notice.newestId)
    }.onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
        DiagnosticLog.w("Worker", "el aviso de alertas falló", it)
    }
}

/**
 * Aviso local de pedidos de la tienda (taso-inv): solo si la persona no lo apago y hay sesion abierta en la pestaña Tienda
 * (sin sesion `fetch()` devuelve null y no pasa nada). Un fallo aqui nunca debe tumbar el refresco.
 */
private suspend fun RefreshWorker.notifyOrders(container: AppContainer) {
    runCatching {
        val settings = container.settingsStore.current()
        if (!settings.orderNotifications) return
        val items = container.avisosClient.fetch() ?: return
        // Primera vez con sesion: lo que ya habia no cuenta, solo lo que llegue despues.
        if (settings.lastNotifiedOrder == 0L) {
            container.settingsStore.setLastNotifiedOrder(OrderNotices.baseline(items))
            return
        }
        val notice = OrderNotices.notice(OrderNotices.pending(items, settings.lastNotifiedOrder)) ?: return
        if (AlertNotifier.showOrder(applicationContext, notice)) container.settingsStore.setLastNotifiedOrder(notice.newestId)
    }.onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
        DiagnosticLog.w("Worker", "el aviso de pedidos falló", it)
    }
}

object RefreshScheduler {
    private const val PERIODIC = "tasalo_refresh_periodic"
    private const val NOW = "tasalo_refresh_now"

    private val needsNetwork: Constraints
        get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Programa el refresco cada `minutes` (WorkManager no baja de 15). 0 = solo manual: se cancela.
     * UPDATE aplica el nuevo intervalo sin duplicar el trabajo.
     */
    fun schedulePeriodic(context: Context, minutes: Int) {
        val manager = WorkManager.getInstance(context)
        if (minutes <= 0) {
            manager.cancelUniqueWork(PERIODIC)
            DiagnosticLog.i("Worker", "refresco en segundo plano desactivado (manual)")
            return
        }
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(needsNetwork)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun refreshNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setConstraints(needsNetwork)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }
}
