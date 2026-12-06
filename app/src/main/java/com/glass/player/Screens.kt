package com.glass.player

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Screen { NOW, LIST, SETTINGS }

@Composable
fun GlassApp(vm: PlayerViewModel) {
    var screen by remember { mutableStateOf(Screen.NOW) }
    var search by remember { mutableStateOf<String?>(null) }
    val perms = remember {
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadSongs() }
    LaunchedEffect(Unit) { vm.loadSongs(); launcher.launch(perms) }
    BackHandler(enabled = screen != Screen.NOW || search != null) {
        if (search != null) search = null else screen = Screen.NOW
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Backdrop(vm.cover)
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        (fadeIn(tween(420)) + scaleIn(tween(420), initialScale = 0.94f)) togetherWith fadeOut(tween(250))
                    },
                    label = "screen"
                ) { s ->
                    when (s) {
                        Screen.NOW -> NowScreen(vm, { screen = Screen.LIST }, { launcher.launch(perms) })
                        Screen.LIST -> ListScreen(vm, search, { search = it }) { screen = Screen.NOW }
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
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp),
                    enter = fadeIn(), exit = fadeOut()
                ) { GlassIcon(Icons.Rounded.Settings, "Settings", alpha = 0.6f) { screen = Screen.SETTINGS } }
            }
        }
    }
}

/** Controls + seek bar. Slides from under the carousel (NOW) down to the bottom (LIST). */
@Composable
fun BoxScope.Dock(vm: PlayerViewModel, screen: Screen, onBack: () -> Unit, onSearch: () -> Unit) {
    val t by animateFloatAsState(if (screen == Screen.LIST) 1f else 0f, tween(600, easing = FastOutSlowInEasing), label = "dock")
    val vis by animateFloatAsState(if (screen == Screen.SETTINGS || vm.queue.isEmpty()) 0f else 1f, tween(300), label = "vis")
    if (vis > 0.01f) {
        Row(
            Modifier.align(BiasAlignment(0f, lerp(0.30f, 1f, t)))
                .fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp * t).alpha(vis),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.width(52.dp * t).clipToBounds().alpha(t)) {
                Box(Modifier.height(64.dp), Alignment.CenterStart) {
                    GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 24.dp) { onBack() }
                }
                Box(Modifier.padding(top = 10.dp).height(32.dp), Alignment.CenterStart) {
                    GlassIcon(Icons.Rounded.Search, "Search", size = 24.dp, modifier = Modifier.size(40.dp)) { onSearch() }
                }
            }
            Column(Modifier.weight(1f)) {
                ControlPanel(vm)
                Spacer(Modifier.height(10.dp))
                SeekBar(vm)
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
fun NowScreen(vm: PlayerViewModel, openList: () -> Unit, onRetry: () -> Unit) {
    val queue = vm.queue
    if (queue.isEmpty()) {
        Box(Modifier.fillMaxSize().clickable { onRetry() }, Alignment.Center) {
            Text(if (vm.loaded) "No music found\nTap to allow access / retry" else "Loading…",
                color = Color.White.copy(0.8f), fontSize = 16.sp)
        }
        return
    }
    val cfg = LocalConfiguration.current
    val cardW = (cfg.screenWidthDp * 0.36f).dp
    val cardH = cardW * 1.3f
    val pageW = cardW * 0.55f
    val padH = (cfg.screenWidthDp.dp - pageW) / 2
    val pager = rememberPagerState(initialPage = vm.index.coerceIn(0, queue.lastIndex)) { queue.size }
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf(false) }

    // player -> carousel (auto-next, shuffle, tap in list...). Shuffle = very fast sweep + soft landing.
    LaunchedEffect(vm.index, queue.size) {
        val target = vm.index.coerceIn(0, queue.lastIndex)
        if (pager.currentPage != target) {
            auto = true
            try {
                val far = abs(pager.currentPage - target) > 3
                val spec: AnimationSpec<Float> =
                    if (vm.shuffle && far) tween(700, easing = CubicBezierEasing(0.05f, 0.9f, 0.15f, 1f))
                    else tween(480, easing = FastOutSlowInEasing)
                pager.animateScrollToPage(target, animationSpec = spec)
            } finally { auto = false }
        }
    }
    // carousel -> player: only once the scroll has fully settled
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.debounce(180).collect {
            if (!auto && it != vm.index && it in queue.indices) vm.select(it)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.align(BiasAlignment(0f, -0.22f)).fillMaxWidth().height(cardH + 24.dp)) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                val c = pager.currentPage
                for (page in (c - 3)..(c + 3)) {
                    if (page !in queue.indices) continue
                    key(queue[page].id) {
                        val d0 = (page - c) - pager.currentPageOffsetFraction
                        val a = min(abs(d0), 2f)
                        val t by animateFloatAsState(if (page == vm.index) 1f else 0f, tween(450), label = "t")
                        SongCard(
                            queue[page], t,
                            Modifier.zIndex(-a).size(cardW, cardH).graphicsLayer {
                                val d = (page - pager.currentPage) - pager.currentPageOffsetFraction
                                translationX = d * pageW.toPx()
                                rotationY = (d * 38f).coerceIn(-60f, 60f)
                                cameraDistance = 12f * density
                                val s = 1f - 0.09f * min(abs(d), 2f)
                                scaleX = s; scaleY = s
                                this.alpha = 1f - 0.2f * min(abs(d), 2f)
                            }
                        )
                    }
                }
            }
            // invisible pager on top: owns the swipe gesture and taps
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures { off ->
                        val mid = size.width / 2f
                        if (abs(off.x - mid) < cardW.toPx() / 2f) openList()
                        else scope.launch {
                            pager.animateScrollToPage((pager.currentPage + if (off.x > mid) 1 else -1).coerceIn(0, queue.lastIndex))
                        }
                    }
                },
                contentPadding = PaddingValues(horizontal = padH),
                pageSize = PageSize.Fixed(pageW),
                beyondViewportPageCount = 0
            ) { Box(Modifier.fillMaxSize()) }
        }
    }
}

private data class Tile(val song: Song, val title: String, val sub: String, val songIndex: Int, val group: List<Song>?)

@Composable
fun ListScreen(vm: PlayerViewModel, search: String?, onSearch: (String?) -> Unit, onBack: () -> Unit) {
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
        LazyVerticalGrid(
            columns = GridCells.Fixed(3), state = state, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 190.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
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
                val t by animateFloatAsState(if (active || tab != 0) 1f else 0f, tween(450), label = "t")
                SongCard(
                    tile.song, t,
                    Modifier.fillMaxWidth().aspectRatio(0.77f).graphicsLayer {
                        alpha = e
                        val s = 0.85f + 0.15f * e
                        scaleX = s; scaleY = s
                        translationY = (1f - e) * 60f * (if (pos / 3 >= activeRow) 1f else -1f)
                    }.clickable {
                        when {
                            tile.group != null -> { vm.playGroup(tile.group); tab = 0; onSearch(null) }
                            tile.songIndex == vm.index -> onBack()
                            else -> vm.select(tile.songIndex)
                        }
                    },
                    tile.title, tile.sub
                )
            }
        }
    }
}

@Composable
private fun ListHeader(tab: Int, onTab: (Int) -> Unit, search: String?, onSearch: (String?) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, start = 24.dp, end = 24.dp).height(48.dp)) {
        if (search == null) {
            Row(Modifier.fillMaxSize()) {
                listOf("SONG", "ARTIST", "ALBUM").forEachIndexed { i, name ->
                    val sel = i == tab
                    Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                        Box(
                            Modifier.clip(CircleShape)
                                .background(if (sel) Color.White.copy(0.26f) else Color.Transparent)
                                .clickable { onTab(i) }.padding(horizontal = 24.dp, vertical = 10.dp)
                        ) {
                            Text(name, fontSize = 18.sp, letterSpacing = 1.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White.copy(if (sel) 1f else 0.7f))
                        }
                    }
                }
            }
        } else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            GlassSurface(Modifier.fillMaxSize(), CircleShape) {
                Row(Modifier.fillMaxSize().padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (search.isEmpty()) Text("Search music", color = Color.White.copy(0.5f), fontSize = 17.sp)
                        BasicTextField(
                            search, { onSearch(it) }, Modifier.fillMaxWidth().focusRequester(focus),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
                            cursorBrush = SolidColor(Color.White)
                        )
                    }
                    GlassIcon(Icons.Rounded.Close, "Close search", size = 22.dp) { onSearch(null) }
                }
            }
        }
    }
}

// ------------------------------ Settings ------------------------------

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(26.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title.uppercase(), color = Color.White.copy(0.65f), fontSize = 12.sp, letterSpacing = 1.5.sp)
            content()
        }
    }
}

@Composable
private fun <T> ChipRow(options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (label, v) ->
            val sel = v == selected
            Box(
                Modifier.clip(CircleShape).background(Color.White.copy(if (sel) 0.32f else 0.10f))
                    .clickable { onSelect(v) }.padding(horizontal = 16.dp, vertical = 8.dp)
            ) { Text(label, color = Color.White, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 16.sp)
        Switch(
            checked, onChange,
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(0.85f), fontSize = 13.sp, modifier = Modifier.width(64.dp))
        Slider(
            value, onChange, Modifier.weight(1f), valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(0.25f)
            )
        )
        Text(valueText, color = Color.White.copy(0.7f), fontSize = 12.sp, modifier = Modifier.width(48.dp))
    }
}

@Composable
fun SettingsScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val fx = vm.fx
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 24.dp) { onBack() }
            Spacer(Modifier.width(8.dp))
            Text("SETTINGS", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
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
            } else Text("Equalizer isn't available until playback starts.", color = Color.White.copy(0.6f), fontSize = 13.sp)
        }
        Section("Sound") {
            SliderRow("Bass", fx.bassLevel.toFloat(), 0f..1000f, "${fx.bassLevel / 10}%") { fx.changeBass(it.roundToInt()) }
            SliderRow("3D", fx.virtLevel.toFloat(), 0f..1000f, "${fx.virtLevel / 10}%") { fx.changeVirt(it.roundToInt()) }
        }
        Section("Playback") {
            Text("Speed", color = Color.White, fontSize = 16.sp)
            ChipRow(listOf(0.75f, 1f, 1.25f, 1.5f, 2f).map { "${it}x" to it }, vm.speed) { vm.changeSpeed(it) }
            SwitchRow("Skip silence", vm.skipSilence) { vm.changeSkipSilence(it) }
            Text("Sleep timer", color = Color.White, fontSize = 16.sp)
            ChipRow(listOf("Off" to 0, "15 min" to 15, "30 min" to 30, "60 min" to 60), vm.sleepMinutes) { vm.changeSleep(it) }
        }
        Section("Library") {
            Text("Hide tracks shorter than", color = Color.White, fontSize = 16.sp)
            ChipRow(listOf("Off" to 0, "30 s" to 30, "60 s" to 60), vm.minSeconds) { vm.changeMinSeconds(it) }
        }
        Text("Glass Player 1.0", color = Color.White.copy(0.4f), fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(24.dp))
    }
}
