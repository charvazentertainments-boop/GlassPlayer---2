package com.glass.player

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

enum class Screen { NOW, LIST, SETTINGS }

/** All layout numbers are fractions of the screen width, measured from the reference mock-ups. */
class Metrics(val w: Dp, val h: Dp) {
    val margin = w * 0.143f          // side margin of cards, grid, dock
    val cardW = w * 0.29f            // base size of a carousel card (playing = x1.1, others = x0.9)
    val cardH = cardW * 1.27f
    val pageW = cardW * 0.80f        // distance between neighbouring cards
    val panelH = w * 0.096f          // control pill height
}

val LocalMetrics = compositionLocalOf { Metrics(390.dp, 800.dp) }
val DockH = 98.dp                    // panel + seek bar + volume bar

private const val LOOP_PAGES = 200_000
private const val LOOP_BASE = 100_000
private fun startPage(index: Int, n: Int) = LOOP_BASE - LOOP_BASE % n + index

private fun shiftOf(a: Float) = if (a <= 1f) 0.80f * a else 0.80f + 0.29f * (a - 1f)
private fun scaleOf(a: Float) = if (a <= 1f) 1f - 0.04f * a else max(0.96f - 0.11f * (a - 1f), 0.5f)

fun Modifier.fadeEdges(top: Dp, bottom: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val tf = (top.toPx() / size.height).coerceIn(0f, 0.45f)
        val bf = (bottom.toPx() / size.height).coerceIn(0f, 0.45f)
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent, tf to Color.Black, (1f - bf) to Color.Black, 1f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }

@Composable
fun GlassApp(vm: PlayerViewModel) {
    var screen by remember { mutableStateOf(Screen.NOW) }
    var search by remember { mutableStateOf<String?>(null) }
    var menuSong by remember { mutableStateOf<Song?>(null) }
    var coverTarget by remember { mutableStateOf<Song?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var minSplash by remember { mutableStateOf(false) }
    val showSplash = !(minSplash && vm.loaded)
    val small = remember(vm.cover) { vm.cover?.let { Bitmap.createScaledBitmap(it, 16, 16, true).asImageBitmap() } }
    val bd = remember(small, rootSize) { BackdropInfo(small, rootSize) }
    val perms = remember {
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadSongs() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = coverTarget
        if (uri != null && target != null) vm.setCover(target, uri)
        coverTarget = null
    }
    LaunchedEffect(Unit) { vm.loadSongs(); launcher.launch(perms) }
    LaunchedEffect(Unit) { delay(1500); minSplash = true }
    BackHandler(enabled = screen != Screen.NOW || search != null) {
        if (search != null) search = null else screen = Screen.NOW
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        CompositionLocalProvider(LocalBackdrop provides bd) {
            Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { rootSize = it }) {
                Backdrop(vm.cover)
                BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
                    val m = remember(maxWidth, maxHeight) { Metrics(maxWidth, maxHeight) }
                    CompositionLocalProvider(LocalMetrics provides m) {
                        AnimatedContent(
                            targetState = screen,
                            transitionSpec = {
                                (fadeIn(tween(420)) + scaleIn(tween(420), initialScale = 0.94f)) togetherWith fadeOut(tween(250))
                            },
                            label = "screen"
                        ) { s ->
                            when (s) {
                                Screen.NOW -> NowScreen(vm, { screen = Screen.LIST }, { launcher.launch(perms) }) { menuSong = it }
                                Screen.LIST -> ListScreen(vm, search, { search = it }, { menuSong = it }) { screen = Screen.NOW }
                                Screen.SETTINGS -> SettingsScreen(vm) { screen = Screen.NOW }
                            }
                        }
                        Dock(
                            vm, screen,
                            onBack = { search = null; screen = Screen.NOW },
                            onSearch = { search = if (search == null) "" else null }
                        )
                        AnimatedVisibility(
                            visible = screen == Screen.NOW && vm.queue.isNotEmpty(),
                            modifier = Modifier.align(Alignment.TopCenter).offset(y = m.h * 0.85f - 20.dp),
                            enter = fadeIn(), exit = fadeOut()
                        ) {
                            GlassHexButton { screen = Screen.SETTINGS }
                        }
                    }
                }
                menuSong?.let { s ->
                    SongMenu(vm, s, onPickCover = { coverTarget = s; picker.launch("image/*") }, onDismiss = { menuSong = null })
                }
                AnimatedVisibility(
                    visible = showSplash, enter = EnterTransition.None, exit = fadeOut(tween(600))
                ) { Splash() }
            }
        }
    }
}

/** Controls + seek bar + volume bar. Under the carousel (NOW) and slides to the bottom (LIST). */
@Composable
fun BoxScope.Dock(vm: PlayerViewModel, screen: Screen, onBack: () -> Unit, onSearch: () -> Unit) {
    val m = LocalMetrics.current
    val t by animateFloatAsState(if (screen == Screen.LIST) 1f else 0f, tween(600, easing = FastOutSlowInEasing), label = "dock")
    val vis by animateFloatAsState(if (screen == Screen.SETTINGS || vm.queue.isEmpty()) 0f else 1f, tween(300), label = "vis")
    var volShown by remember { mutableStateOf(false) }
    LaunchedEffect(vm.volumeTick) {
        if (vm.volumeTick > 0) { volShown = true; delay(2200); volShown = false }
    }
    val volAlpha by animateFloatAsState(if (volShown) 1f else 0f, tween(if (volShown) 150 else 600), label = "vol")
    if (vis <= 0.01f) return
    val yNow = m.h * 0.47f + m.cardH * 0.55f + m.w * 0.066f
    val yList = m.h - DockH - 12.dp
    Box(
        Modifier.align(Alignment.TopStart).offset(y = lerp(yNow, yList, t))
            .fillMaxWidth().padding(horizontal = m.margin).height(DockH).alpha(vis)
    ) {
        Column {
            Row(Modifier.fillMaxWidth().height(m.panelH), verticalAlignment = Alignment.CenterVertically) {
                // back + search are shifted left so their glyphs line up with the card edge above
                Box(Modifier.offset(x = (-13).dp).width(34.dp * t).fillMaxHeight().clipToBounds().alpha(t), Alignment.Center) {
                    GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 17.dp, alpha = 0.85f) { onBack() }
                }
                Box(Modifier.offset(x = (-13).dp).width(34.dp * t).fillMaxHeight().clipToBounds().alpha(t), Alignment.Center) {
                    GlassIcon(Icons.Rounded.Search, "Search", size = 18.dp, alpha = 0.85f) { onSearch() }
                }
                ControlPanel(vm, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            SeekBar(vm)
            if (volAlpha > 0.02f) VolumeBar(vm, Modifier.alpha(volAlpha))
        }
    }
}

@Composable
fun NowScreen(vm: PlayerViewModel, openList: () -> Unit, onRetry: () -> Unit, onMenu: (Song) -> Unit) {
    if (vm.queue.isEmpty()) {
        Box(Modifier.fillMaxSize().clickable { onRetry() }, Alignment.Center) {
            Text(if (vm.loaded) "No music found\nTap to allow access / retry" else "",
                color = Color.White.copy(0.8f), fontSize = 13.sp)
        }
        return
    }
    key(vm.queueVersion) { Carousel(vm, openList, onMenu) }
}

@OptIn(FlowPreview::class)
@Composable
private fun Carousel(vm: PlayerViewModel, openList: () -> Unit, onMenu: (Song) -> Unit) {
    val m = LocalMetrics.current
    val queue = vm.queue
    val n = queue.size
    val cardW = m.cardW
    val cardH = m.cardH
    val padH = (m.w - m.pageW) / 2
    val boxH = cardH + 36.dp
    // endless loop: a huge virtual page range, song = page mod n
    val pager = rememberPagerState(initialPage = startPage(vm.index.coerceIn(0, n - 1), n)) { LOOP_PAGES }
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf(false) }
    val dens = LocalDensity.current
    val cardWpx = with(dens) { cardW.toPx() }
    val cardHpx = with(dens) { cardH.toPx() }
    var boxPos by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // player -> carousel (auto-next, shuffle, tap in list...) by the shortest way round the loop.
    // Shuffle = very fast sweep + soft landing.
    LaunchedEffect(vm.index) {
        val target = vm.index.coerceIn(0, n - 1)
        val cur = pager.currentPage
        val curIdx = cur % n
        if (curIdx != target) {
            var diff = target - curIdx
            if (diff > n / 2) diff -= n else if (diff < -n / 2) diff += n
            auto = true
            try {
                val spec: AnimationSpec<Float> =
                    if (vm.shuffle && abs(diff) > 3) tween(700, easing = CubicBezierEasing(0.05f, 0.9f, 0.15f, 1f))
                    else tween(480, easing = FastOutSlowInEasing)
                pager.animateScrollToPage(cur + diff, animationSpec = spec)
            } finally { auto = false }
        }
    }
    // carousel -> player: only once the scroll has fully settled
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.debounce(180).collect {
            val idx = it % n
            if (!auto && idx != vm.index) vm.select(idx)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.align(Alignment.TopStart).offset(y = m.h * 0.47f - boxH / 2)
                .fillMaxWidth().height(boxH)
        ) {
            Box(
                Modifier.fillMaxSize().onGloballyPositioned { boxPos = it.positionInRoot(); boxSize = it.size },
                Alignment.Center
            ) {
                val c = pager.currentPage
                val dPlay = ((vm.index - c % n) % n + n) % n
                val playingPage = c + if (dPlay <= n / 2) dPlay else dPlay - n
                for (page in (c - 3)..(c + 3)) {
                    val song = queue.getOrNull(page % n) ?: continue
                    key(page) {
                        val a0 = min(abs((page - c) - pager.currentPageOffsetFraction), 2f)
                        val t by animateFloatAsState(if (page == playingPage) 1f else 0f, tween(450), label = "t")
                        SongCard(
                            song, t,
                            Modifier.zIndex(-a0).size(cardW, cardH).graphicsLayer {
                                val d = (page - pager.currentPage) - pager.currentPageOffsetFraction
                                val ad = abs(d)
                                translationX = sign(d) * shiftOf(ad) * cardWpx
                                // left cards turn counter-clockwise, right cards clockwise (facing the centre)
                                rotationY = -d.coerceIn(-1f, 1f) * 65f
                                cameraDistance = 16f * this.density
                                // playing card x1.1, all others x0.9
                                val s = scaleOf(ad) * (0.9f + 0.2f * t)
                                scaleX = s; scaleY = s
                                this.alpha = if (ad <= 2f) 1f else (3f - ad).coerceIn(0f, 1f)
                            },
                            origin = {
                                val d = (page - pager.currentPage) - pager.currentPageOffsetFraction
                                Offset(
                                    boxPos.x + (boxSize.width - cardWpx) / 2f + sign(d) * shiftOf(abs(d)) * cardWpx,
                                    boxPos.y + (boxSize.height - cardHpx) / 2f
                                )
                            }
                        )
                    }
                }
            }
            // invisible pager on top: owns the swipe gesture, taps and long-press
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onLongPress = { off ->
                            if (abs(off.x - size.width / 2f) < cardW.toPx() / 2f)
                                vm.queue.getOrNull(vm.index)?.let { onMenu(it) }
                        },
                        onTap = { off ->
                            val mid = size.width / 2f
                            if (abs(off.x - mid) < cardW.toPx() / 2f) openList()
                            else scope.launch {
                                pager.animateScrollToPage(pager.currentPage + if (off.x > mid) 1 else -1)
                            }
                        }
                    )
                },
                contentPadding = PaddingValues(horizontal = padH),
                pageSize = PageSize.Fixed(m.pageW),
                beyondViewportPageCount = 0
            ) { Box(Modifier.fillMaxSize()) }
        }
    }
}

private data class Tile(val song: Song, val title: String, val sub: String, val songIndex: Int, val group: List<Song>?)

@Composable
fun ListScreen(
    vm: PlayerViewModel, search: String?, onSearch: (String?) -> Unit,
    onMenu: (Song) -> Unit, onBack: () -> Unit
) {
    val m = LocalMetrics.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val q = search?.trim()?.lowercase().orEmpty()
    val tiles = remember(tab, vm.queue, vm.allSongs, q) {
        val all: List<Tile> = when (tab) {
            0 -> vm.queue.mapIndexed { i, s -> Tile(s, s.title, s.artist, i, null) }
            1 -> vm.allSongs.groupBy { it.artist }.entries.sortedBy { it.key.lowercase() }
                .map { (n, l) -> Tile(l.first(), n, "${l.size} songs", -1, l) }
            else -> vm.allSongs.groupBy { it.album }.entries.sortedBy { it.key.lowercase() }
                .map { (n, l) -> Tile(l.first(), n, l.first().artist, -1, l) }
        }
        if (q.isEmpty()) all else all.filter { it.title.lowercase().contains(q) || it.sub.lowercase().contains(q) }
    }
    val activePos = if (tab == 0) tiles.indexOfFirst { it.songIndex == vm.index } else -1
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = max(0, (max(activePos, 0) / 3 - 1) * 3))
    var intro by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(900); intro = false }

    // keep the playing card in the middle of the grid, whatever changed the song
    LaunchedEffect(vm.index, tab, tiles.size) {
        if (tab != 0 || activePos < 0 || q.isNotEmpty()) return@LaunchedEffect
        val row = activePos / 3 * 3
        val vh = state.layoutInfo.viewportSize.height
        val ih = state.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.height ?: 300
        val from = state.firstVisibleItemIndex
        if (abs(from - row) > 30) {
            val pre = if (row > from) row - 18 else row + 18
            state.scrollToItem(pre.coerceIn(0, max(tiles.lastIndex, 0)))
        }
        state.animateScrollToItem(row, -(vh / 2 - ih / 2))
    }

    Column(Modifier.fillMaxSize()) {
        ListHeader(tab, { tab = it; if (it == 0) vm.showAll() }, search, onSearch)
        // the grid ends above the dock, so cards never slide under the player panel
        LazyVerticalGrid(
            columns = GridCells.Fixed(3), state = state,
            modifier = Modifier.weight(1f).fadeEdges(14.dp, 22.dp),
            contentPadding = PaddingValues(start = m.margin, end = m.margin, top = 14.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(m.w * 0.0635f),
            verticalArrangement = Arrangement.spacedBy(m.w * 0.035f)
        ) {
            itemsIndexed(tiles, key = { _, t -> if (t.songIndex >= 0) "s${t.song.id}" else "g$tab${t.title}" }) { pos, tile ->
                val animateIn = remember { intro }
                var shown by remember { mutableStateOf(!animateIn) }
                val activeRow = max(activePos, 0) / 3
                LaunchedEffect(Unit) {
                    if (animateIn) { delay((abs(pos / 3 - activeRow) * 45L).coerceAtMost(500L)); shown = true }
                }
                val e by animateFloatAsState(if (shown) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "e")
                val active = tab == 0 && tile.songIndex == vm.index
                var origin by remember { mutableStateOf(Offset.Zero) }
                // every card shows title + artist; the playing one gets a thin progress line on its outline
                SongCard(
                    tile.song, 1f,
                    Modifier.onGloballyPositioned { origin = it.positionInRoot() }
                        .fillMaxWidth().aspectRatio(0.835f).graphicsLayer {
                            alpha = e
                            val s = 0.85f + 0.15f * e
                            scaleX = s; scaleY = s
                            translationY = (1f - e) * 60f * (if (pos / 3 >= activeRow) 1f else -1f)
                        }.pointerInput(tile, active, tab) {
                            detectTapGestures(
                                onLongPress = { if (active) onMenu(tile.song) },
                                onTap = {
                                    when {
                                        tile.group != null -> { vm.playGroup(tile.group); tab = 0; onSearch(null) }
                                        tile.songIndex == vm.index -> onBack()
                                        else -> vm.select(tile.songIndex)
                                    }
                                }
                            )
                        },
                    tile.title, tile.sub, origin = { origin },
                    progress = if (active) ({ vm.position.toFloat() / vm.duration.coerceAtLeast(1L) }) else null
                )
            }
        }
        Spacer(Modifier.height(DockH + 12.dp + 12.dp))
    }
}

@Composable
private fun ListHeader(tab: Int, onTab: (Int) -> Unit, search: String?, onSearch: (String?) -> Unit) {
    val m = LocalMetrics.current
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(30.dp), Alignment.Center) {
        if (search == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = m.w * 0.11f), verticalAlignment = Alignment.CenterVertically) {
                listOf("SONG", "ARTIST", "ALBUM").forEachIndexed { i, name ->
                    val sel = i == tab
                    Box(Modifier.weight(1f), Alignment.Center) {
                        Box(
                            Modifier.height(22.dp).clip(CircleShape)
                                .background(if (sel) Color.White.copy(0.26f) else Color.Transparent)
                                .clickable { onTab(i) }.padding(horizontal = 17.dp),
                            Alignment.Center
                        ) {
                            Text(
                                name, fontSize = 10.5.sp, letterSpacing = 0.6.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White.copy(if (sel) 1f else 0.68f)
                            )
                        }
                    }
                }
            }
        } else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            GlassSurface(Modifier.padding(horizontal = m.margin).fillMaxWidth().height(28.dp), CircleShape) {
                Row(Modifier.fillMaxSize().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), Alignment.CenterStart) {
                        if (search.isEmpty()) Text("Search music", color = Color.White.copy(0.5f), fontSize = 11.sp)
                        BasicTextField(
                            search, { onSearch(it) }, Modifier.fillMaxWidth().focusRequester(focus),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                            cursorBrush = SolidColor(Color.White)
                        )
                    }
                    GlassIcon(Icons.Rounded.Close, "Close search", Modifier.size(28.dp), size = 14.dp) { onSearch(null) }
                }
            }
        }
    }
}

// ------------------------------ Settings ------------------------------

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title.uppercase(), color = Color.White.copy(0.6f), fontSize = 9.sp, letterSpacing = 1.2.sp)
            content()
        }
    }
}

@Composable
private fun <T> ChipRow(options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (label, v) ->
            val sel = v == selected
            Box(
                Modifier.clip(CircleShape).background(Color.White.copy(if (sel) 0.30f else 0.10f))
                    .clickable { onSelect(v) }.padding(horizontal = 12.dp, vertical = 5.dp)
            ) { Text(label, color = Color.White, fontSize = 10.5.sp) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(28.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 12.sp)
        Switch(
            checked, onChange, Modifier.scale(0.7f),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Color.White.copy(0.45f),
                uncheckedThumbColor = Color.White.copy(0.7f), uncheckedTrackColor = Color.White.copy(0.15f),
                checkedBorderColor = Color.Transparent, uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String, onChange: (Float) -> Unit) {
    Row(Modifier.height(26.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(0.85f), fontSize = 10.sp, modifier = Modifier.width(40.dp))
        Slider(
            value, onChange, Modifier.weight(1f), valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(0.25f)
            )
        )
        Text(valueText, color = Color.White.copy(0.7f), fontSize = 9.sp, modifier = Modifier.width(36.dp))
    }
}

@Composable
fun SettingsScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val m = LocalMetrics.current
    val fx = vm.fx
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = m.w * 0.10f, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 17.dp, alpha = 0.85f) { onBack() }
            Spacer(Modifier.width(4.dp))
            Text("SETTINGS", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
        Section("Equalizer") {
            SwitchRow("Enabled", fx.enabled) { fx.toggleEq(it) }
            if (fx.bandCount > 0) {
                if (fx.presets.isNotEmpty())
                    ChipRow(fx.presets.mapIndexed { i, n -> n to i }, -1) { fx.applyPreset(it) }
                fx.levels.forEachIndexed { i, l ->
                    val f = fx.freqs.getOrElse(i) { 0 }
                    SliderRow(
                        if (f >= 1000) "${f / 1000}k" else "${f}Hz", l.toFloat(),
                        fx.minLevel.toFloat()..fx.maxLevel.toFloat(), "${l / 100} dB"
                    ) { fx.changeBand(i, it.roundToInt()) }
                }
            } else Text("Equalizer isn't available until playback starts.", color = Color.White.copy(0.6f), fontSize = 10.sp)
        }
        Section("Sound") {
            SliderRow("Bass", fx.bassLevel.toFloat(), 0f..1000f, "${fx.bassLevel / 10}%") { fx.changeBass(it.roundToInt()) }
            SliderRow("3D", fx.virtLevel.toFloat(), 0f..1000f, "${fx.virtLevel / 10}%") { fx.changeVirt(it.roundToInt()) }
        }
        Section("Playback") {
            Text("Speed", color = Color.White, fontSize = 12.sp)
            ChipRow(listOf(0.75f, 1f, 1.25f, 1.5f, 2f).map { "${it}x" to it }, vm.speed) { vm.changeSpeed(it) }
            SwitchRow("Skip silence", vm.skipSilence) { vm.changeSkipSilence(it) }
            Text("Sleep timer", color = Color.White, fontSize = 12.sp)
            ChipRow(listOf("Off" to 0, "15 min" to 15, "30 min" to 30, "60 min" to 60), vm.sleepMinutes) { vm.changeSleep(it) }
        }
        Section("Library") {
            Text("Hide tracks shorter than", color = Color.White, fontSize = 12.sp)
            ChipRow(listOf("Off" to 0, "30 s" to 30, "60 s" to 60), vm.minSeconds) { vm.changeMinSeconds(it) }
        }
        Text("$APP_NAME 1.0", color = Color.White.copy(0.4f), fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(16.dp))
    }
}
