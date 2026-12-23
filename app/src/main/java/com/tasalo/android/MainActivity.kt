package com.tasalo.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableStateOf
import android.widget.Toast
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tasalo.android.ui.history.HistoryDetailScreen
import com.tasalo.android.ui.history.HistoryViewModel
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.mutableIntStateOf
import android.os.Build
import com.tasalo.android.ui.components.LocalBottomBarInset
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tasalo.android.diag.DiagnosticLog
import com.tasalo.android.diag.ReportSender
import com.tasalo.android.diag.ReportBuilder
import com.tasalo.android.domain.Source
import com.tasalo.android.ui.CrashReportDialog
import com.tasalo.android.ui.AlertPermissionPrompt
import com.tasalo.android.ui.UpdateDialog
import com.tasalo.android.ui.calculator.CalculatorScreen
import com.tasalo.android.ui.components.GlassIslandBar
import com.tasalo.android.ui.components.NavIcons
import com.tasalo.android.ui.components.IslandItem
import com.tasalo.android.ui.notifications.NotificationsScreen
import com.tasalo.android.ui.theme.quietGlassBackground
import com.tasalo.android.update.UpdatePhase
import com.tasalo.android.ui.MainViewModel
import com.tasalo.android.ui.blog.BlogScreen
import com.tasalo.android.ui.cash.CashScreen
import com.tasalo.android.ui.home.HomeScreen
import com.tasalo.android.ui.settings.SettingsScreen
import com.tasalo.android.ui.theme.LocalReduceMotion
import com.tasalo.android.ui.tienda.TiendaController
import com.tasalo.android.ui.tienda.TiendaNav
import com.tasalo.android.ui.tienda.TiendaScreen
import com.tasalo.android.ui.theme.TasaloTheme
import com.tasalo.android.ui.theme.isDarkTheme
import kotlin.math.abs
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent { TasaloRoot(viewModel) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Tap en un widget: abre la pestaña Tasas en la fuente que mostraba (plan §5). */
    private fun handleIntent(intent: Intent?) {
        // El extra se quita al leerlo: al rotar no debe pisar la fuente que la persona eligio despues.
        Source.fromId(intent?.getStringExtra(EXTRA_SOURCE))?.let {
            viewModel.selectSource(it)
            intent?.removeExtra(EXTRA_SOURCE)
        }
        // Tap en la notificacion de una alerta. El extra se quita al leerlo para no reabrir al rotar.
        if (intent?.getBooleanExtra(EXTRA_OPEN_ALERTS, false) == true) {
            viewModel.requestOpenAlerts()
            intent?.removeExtra(EXTRA_OPEN_ALERTS)
        }
        // Tap en la notificacion de un pedido de la tienda: abre la pestaña Tienda.
        if (intent?.getBooleanExtra(EXTRA_OPEN_TIENDA, false) == true) {
            viewModel.requestOpenTienda()
            intent?.removeExtra(EXTRA_OPEN_TIENDA)
        }
        // Vuelta del login con Google hecho en el navegador (tasalo://login?codigo=...). El enlace se limpia al leerlo:
        // si la actividad se recrea (rotar) no debe entregarse otra vez un código que ya se quemó.
        TiendaNav.googleCodeFromLink(intent?.dataString)?.let { code ->
            viewModel.onGoogleCode(code)
            intent?.data = null
        }
    }

    companion object {
        const val EXTRA_SOURCE = "com.tasalo.android.extra.SOURCE"

        /** Lo pone la notificacion de una alerta del bot: al tocarla se abre la pantalla de notificaciones. */
        const val EXTRA_OPEN_ALERTS = "com.tasalo.android.extra.OPEN_ALERTS"

        /** Lo pone la notificacion de un pedido de la tienda: al tocarla se abre la pestaña Tienda. */
        const val EXTRA_OPEN_TIENDA = "com.tasalo.android.extra.OPEN_TIENDA"
    }
}

/** Abre la descarga en el navegador: Android pide la confirmación de instalación habitual. */
fun openUrl(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        DiagnosticLog.w("Update", "no hay navegador para abrir $url", e)
    }
}

/** Orden de la barra: Tasas · Efectivo · Calculadora (centro) · Tienda · Ajustes. El Blog ya no es pestaña: se abre desde Tasas. */
private val TABS = listOf(
    IslandItem("Tasas", NavIcons.Rates),
    IslandItem("Efectivo", NavIcons.Cash),
    IslandItem("Calculadora", NavIcons.Calculator),
    IslandItem("Tienda", NavIcons.Cupcake),
    IslandItem("Ajustes", NavIcons.Settings),
)

private const val CALC_TAB = 2
private const val TIENDA_TAB = 3

@Composable
private fun TasaloRoot(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val blog by vm.blog.collectAsStateWithLifecycle()
    val historyVm: HistoryViewModel = viewModel()
    val summary by historyVm.summary.collectAsStateWithLifecycle()
    val detail by historyVm.detail.collectAsStateWithLifecycle()
    val settings = state.settings
    val activity = androidx.compose.ui.platform.LocalContext.current as ComponentActivity
    val dark = isDarkTheme(settings.theme)

    // El WebView de la pestaña Tienda vive aquí (no en la página del paginador) para conservar la sesión y el formulario
    // a medias al cambiar de pestaña. La URL se guarda solo para volver a la misma pantalla si la actividad se recrea.
    var tiendaUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val tienda = remember(activity) {
        TiendaController(activity, ReportBuilder.versionName(activity).substringBefore('-'), tiendaUrl) { tiendaUrl = it }
    }
    DisposableEffect(tienda) { onDispose { tienda.destroy() } }

    // Que los iconos de las barras del sistema respeten el tema elegido en Ajustes, no solo el del sistema.
    DisposableEffect(dark) {
        val style = if (dark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        // Android 10+ pinta un velo translúcido tras la barra de navegación de 3 botones: sería una franja
        // detrás de la cápsula flotante. Se quita (después de enableEdgeToEdge, que lo vuelve a fijar).
        if (Build.VERSION.SDK_INT >= 29) activity.window.isNavigationBarContrastEnforced = false
        onDispose { }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshIfStale() }

    TasaloTheme(settings.theme, settings.invertColors, settings.palette) {
        // Las secciones viven en un paginador: se cambia tocando la isla o deslizando con el dedo.
        val pagerState = rememberPagerState(pageCount = { TABS.size })
        val scope = rememberCoroutineScope()
        var showNotifications by rememberSaveable { mutableStateOf(false) }
        // El Blog es una pantalla superpuesta que se abre desde el encabezado de Tasas (ya no es pestaña).
        var showBlog by rememberSaveable { mutableStateOf(false) }
        // Detalle histórico abierto ("FUENTE:MONEDA") o null. Va encima de las secciones, como Notificaciones.
        var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
        val detailSource = detailKey?.substringBefore(':')?.let { Source.fromId(it) }
        val detailCurrency = detailKey?.substringAfter(':').orEmpty()
        BackHandler(enabled = showNotifications) { showNotifications = false }
        BackHandler(enabled = detailKey != null && !showNotifications) { detailKey = null }
        // Resumen de 30 días para el fondo de las tarjetas: una sola llamada liviana (el caché evita repetirla).
        LaunchedEffect(state.rates?.fetchedAt) { historyVm.loadSummary() }
        LaunchedEffect(detailKey) {
            val s = detailSource
            if (s != null && detailCurrency.isNotEmpty()) historyVm.openDetail(s, detailCurrency) else historyVm.closeDetail()
        }
        // Dentro de un post del blog, "atrás" vuelve a la lista (no cierra la app).
        BackHandler(enabled = showBlog && !showNotifications && detailKey == null) {
            if (blog.selected != null) vm.closePost() else showBlog = false
        }
        // Al quedarse en la sección Blog: muestra lo guardado y descarga si hace falta (más de 15 min).
        val settledTab = pagerState.settledPage
        LaunchedEffect(showBlog) { if (showBlog) vm.loadBlog() }

        // Vuelta del login con Google por el navegador (tasalo://login): se cierra lo que haya encima, se entrega el
        // código a la Tienda (la web lo canjea con su verificador) y se lleva al usuario a esa pestaña.
        val googleCode by vm.googleCode.collectAsStateWithLifecycle()
        LaunchedEffect(googleCode) {
            val code = googleCode ?: return@LaunchedEffect
            showNotifications = false
            showBlog = false
            detailKey = null
            tienda.deliverGoogleCode(code)
            vm.consumeGoogleCode()
            // En el scope del composable, no en este efecto: al consumir el código la clave cambia y este efecto se cancela.
            scope.launch { pagerState.animateScrollToPage(TIENDA_TAB) }
        }

        // Tap en la notificacion de una alerta del bot: se cierra lo que haya encima y se abre Notificaciones.
        val openAlerts by vm.openAlerts.collectAsStateWithLifecycle()
        LaunchedEffect(openAlerts) {
            if (!openAlerts) return@LaunchedEffect
            showBlog = false
            detailKey = null
            showNotifications = true
            vm.consumeOpenAlerts()
        }

        // Tap en la notificacion de un pedido de la tienda: se cierra lo que haya encima y se abre la pestaña Tienda.
        val openTienda by vm.openTienda.collectAsStateWithLifecycle()
        LaunchedEffect(openTienda) {
            if (!openTienda) return@LaunchedEffect
            showNotifications = false
            showBlog = false
            detailKey = null
            vm.consumeOpenTienda()
            // En el scope del composable, no en este efecto: al consumir la peticion la clave cambia y este efecto se cancela.
            scope.launch { pagerState.animateScrollToPage(TIENDA_TAB) }
        }

        // Un solo diálogo a la vez: primero el reporte de fallo, después la actualización.
        val update = state.update
        if (state.showCrash) {
            CrashReportDialog(
                onSend = {
                    val opened = ReportSender.send(activity)
                    if (!opened) {
                        Toast.makeText(
                            activity,
                            "No hay app de correo. El reporte se copió al portapapeles: envíalo a ${DiagnosticLog.REPORT_EMAIL}",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    vm.onCrashHandled()
                },
                onDismiss = vm::onCrashHandled,
            )
        } else if ((state.showUpdate || state.updatePhase != UpdatePhase.Idle) && update != null) {
            UpdateDialog(
                info = update,
                currentVersion = state.currentVersion,
                phase = state.updatePhase,
                onUpdate = vm::startUpdate,
                onLater = {
                    vm.resetUpdatePhase()
                    vm.dismissUpdate()
                },
                onSkip = vm::skipUpdate,
                onCancel = vm::cancelUpdate,
                onBrowser = {
                    openUrl(activity, update.apkUrl ?: update.pageUrl)
                    vm.resetUpdatePhase()
                    vm.dismissUpdate()
                },
                onOpenSettings = {
                    runCatching {
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                        )
                    }
                    vm.resetUpdatePhase()
                },
            )
        }
        AlertPermissionPrompt(state, vm, canShow = !state.showCrash && !(state.showUpdate || state.updatePhase != UpdatePhase.Idle))
        // La cápsula flota sobre todo: el paginador ocupa la pantalla entera y cada lista reserva el hueco de abajo.
        var barHeightPx by remember { mutableIntStateOf(0) }
        val reduceMotion = LocalReduceMotion.current
        val barInset = with(LocalDensity.current) { barHeightPx.toDp() }
        val layoutDirection = LocalLayoutDirection.current
        // La cápsula se encoge al bajar por una lista y vuelve a su tamaño al subir o cambiar de sección. Solo observa: no consume scroll.
        var barCompact by remember { mutableStateOf(false) }
        val barScroll = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y < 0f) barCompact = true else if (available.y > 0f) barCompact = false
                    return Offset.Zero
                }
            }
        }
        LaunchedEffect(pagerState.currentPage) { barCompact = false }
        Scaffold(
            modifier = Modifier.quietGlassBackground(),
            containerColor = Color.Transparent,
            // Con el fondo transparente Material ya no deduce el color del contenido: sin esto, todo texto o icono
            // sin color propio (Markdown del Blog, IconButton...) caía al negro por defecto y se perdía en modo oscuro.
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) { padding ->
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalBottomBarInset provides barInset) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .nestedScroll(barScroll)
                            // Solo se respeta el borde de arriba y los laterales: abajo manda la cápsula flotante.
                            .padding(
                                start = padding.calculateStartPadding(layoutDirection),
                                top = padding.calculateTopPadding(),
                                end = padding.calculateEndPadding(layoutDirection),
                            ),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            // Con algo encima (Notificaciones, Blog o Detalle) las secciones de abajo siguen en pantalla pero tapadas:
                            // se esconden del lector de pantalla para que TalkBack no las lea ni las enfoque.
                            modifier = Modifier.fillMaxSize()
                                .then(if (showNotifications || showBlog || detailKey != null) Modifier.clearAndSetSemantics {} else Modifier),
                            beyondViewportPageCount = 1,
                            // En la Tienda el deslizamiento horizontal se apaga: pelearía con las tablas con scroll lateral de la web.
                            userScrollEnabled = !showNotifications && detailKey == null && !showBlog && settledTab != TIENDA_TAB,
                            // Al soltar, la sección se asienta con un resorte en vez del frenado lineal por defecto.
                            flingBehavior = PagerDefaults.flingBehavior(
                                state = pagerState,
                                snapAnimationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                            ),
                        ) { page ->
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    // Profundidad suave: la sección que se va se aleja y se apaga con una curva
                                    // (no lineal) y se mueve un poco más despacio que el dedo (parallax).
                                    .graphicsLayer {
                                        if (reduceMotion) return@graphicsLayer
                                        val signed = (page - pagerState.currentPage - pagerState.currentPageOffsetFraction)
                                            .coerceIn(-1f, 1f)
                                        val d = abs(signed)
                                        val eased = d * d * (3f - 2f * d)
                                        alpha = 1f - 0.45f * eased
                                        val scale = 1f - 0.06f * eased
                                        scaleX = scale
                                        scaleY = scale
                                        // Parallax leve que vale 0 en reposo y a una página entera: nunca asoma una página vecina.
                                        translationX = -signed * size.width * 0.18f * (1f - d)
                                    },
                            ) {
                                when (page) {
                                    0 -> HomeScreen(
                                        state,
                                        vm::refresh,
                                        vm::selectSource,
                                        onOpenNotifications = { showNotifications = true },
                                        onOpenBlog = { showBlog = true },
                                        summary = summary,
                                        onOpenDetail = { source, currency -> detailKey = "${source.name}:$currency" },
                                        listView = state.settings.ratesListView,
                                    )
                                    1 -> CashScreen()
                                    CALC_TAB -> CalculatorScreen(state, vm::refresh)
                                    TIENDA_TAB -> TiendaScreen(tienda, active = pagerState.currentPage == TIENDA_TAB)
                                    else -> SettingsScreen(state, vm)
                                }
                            }
                        }
                        if (detailKey != null && detailSource != null && detailCurrency.isNotEmpty()) {
                            // Entra con un fundido y un leve deslizamiento con resorte; cubre las secciones y sus toques.
                            val enter = remember(detailKey) { MutableTransitionState(false).apply { targetState = true } }
                            AnimatedVisibility(
                                visibleState = enter,
                                enter = if (reduceMotion) EnterTransition.None
                                else fadeIn(tween(200)) + slideInVertically(spring(dampingRatio = 0.85f, stiffness = 380f)) { it / 14 },
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .quietGlassBackground()
                                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                                ) {
                                    HistoryDetailScreen(
                                        source = detailSource,
                                        currency = detailCurrency,
                                        rate = state.rates?.bySource?.get(detailSource)?.firstOrNull { it.currency == detailCurrency },
                                        state = detail,
                                        now = state.now,
                                        onRetry = { historyVm.openDetail(detailSource, detailCurrency, force = true) },
                                        onBack = { detailKey = null },
                                    )
                                }
                            }
                        }
                        // Igual que Notificaciones: encima del paginador y tapando los toques de lo que hay debajo.
                        AnimatedVisibility(
                            visible = showBlog,
                            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(200)),
                            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(200)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .quietGlassBackground()
                                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                            ) {
                                BlogScreen(
                                    state = blog,
                                    onRefresh = { vm.loadBlog(force = true) },
                                    onSelectAccount = vm::selectBlogAccount,
                                    onSetCustom = vm::setBlogCustom,
                                    onClearCustom = vm::clearBlogCustom,
                                    onOpen = vm::openPost,
                                    onClose = vm::closePost,
                                    onBack = { showBlog = false },
                                )
                            }
                        }
                        AnimatedVisibility(
                            visible = showNotifications,
                            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(200)),
                            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(200)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .quietGlassBackground()
                                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                            ) {
                                NotificationsScreen(
                                    state = state,
                                    vm = vm,
                                    onBack = { showNotifications = false },
                                    onUpdate = vm::showUpdateDialog,
                                )
                            }
                        }
                    }
                }
                GlassIslandBar(
                    items = TABS,
                    selected = pagerState.currentPage,
                    compact = barCompact,
                    position = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
                    onSelect = { index ->
                        showNotifications = false
                        showBlog = false
                        detailKey = null
                        scope.launch {
                            val from = pagerState.currentPage
                            // Un salto largo no recorre las secciones del medio: se salta junto al destino
                            // y solo el último tramo se anima.
                            if (abs(index - from) > 1) {
                                pagerState.scrollToPage(if (index > from) index - 1 else index + 1)
                            }
                            if (reduceMotion) {
                                pagerState.scrollToPage(index)
                            } else {
                                pagerState.animateScrollToPage(
                                    index,
                                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f),
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { barHeightPx = it.height },
                )
            }
        }
    }
}
