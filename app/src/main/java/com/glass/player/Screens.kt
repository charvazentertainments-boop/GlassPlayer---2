package com.glass.player

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

enum class Screen { NOW, LIST, SETTINGS, WEB }

/** All layout numbers are fractions of the screen width, measured from the reference mock-ups. */
class Metrics(val w: Dp, val h: Dp) {
    val margin = w * 0.143f          // side margin of cards, grid, dock
    val cardW = w * 0.29f            // base size of a carousel card (playing = x1.1, others = x0.9)
    val cardH = cardW * 1.27f
    val pageW = cardW * 0.66f        // distance between neighbouring cards
    val panelH = w * 0.096f          // control pill height
    val listMargin = w * 0.075f      // side margin of header, cards, rows and dock in the playlist screen
    val tileGap = w * 0.03f
    val tileW = (w - listMargin * 2 - tileGap * 3) / 4f   // card width in the playlist grid (4 columns)
    val tileH = tileW / 0.835f
}

val LocalMetrics = compositionLocalOf { Metrics(390.dp, 800.dp) }
val DockH = 98.dp                    // panel + seek bar + volume bar

private const val LOOP_PAGES = 200_000
private const val LOOP_BASE = 100_000
private fun startPage(index: Int, n: Int) = LOOP_BASE - LOOP_BASE % n + index

private fun shiftOf(a: Float) = if (a <= 1f) 0.66f * a else 0.66f + 0.27f * (a - 1f)
private fun scaleOf(a: Float) = if (a <= 1f) 1f - 0.04f * a else max(0.96f - 0.11f * (a - 1f), 0.5f)

fun fmtDur(ms: Long): String {
    val m = ms / 60_000
    val h = m / 60
    return if (h > 0) "$h h ${m % 60} min" else "$m min"
}

@Composable
fun GlassApp(vm: PlayerViewModel) {
    var screen by remember { mutableStateOf(Screen.NOW) }
    var search by remember { mutableStateOf<String?>(null) }
    var menuSong by remember { mutableStateOf<Song?>(null) }
    var coverTarget by remember { mutableStateOf<Song?>(null) }
    var addTo by remember { mutableStateOf<List<Song>?>(null) }
    var deleteTarget by remember { mutableStateOf<List<Song>?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var minSplash by remember { mutableStateOf(false) }
    val showSplash = !(minSplash && vm.loaded)
    val small = remember(vm.cover) { vm.cover?.let { Bitmap.createScaledBitmap(it, 16, 16, true).asImageBitmap() } }
    val bd = remember(small, rootSize) { BackdropInfo(small, rootSize) }
    val perms = remember {
        when {
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.loadSongs() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = coverTarget
        if (uri != null && target != null) vm.setCover(target, uri)
        coverTarget = null
    }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        vm.onDeleteResult(res.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(Unit) { vm.loadSongs(); launcher.launch(perms) }
    LaunchedEffect(Unit) { delay(1500); minSplash = true }
    BackHandler(enabled = screen != Screen.NOW || search != null) {
        if (search != null) search = null
        else if (screen == Screen.WEB) screen = Screen.LIST
        else screen = Screen.NOW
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
                                Screen.LIST -> ListScreen(
                                    vm, search, { search = it }, { menuSong = it },
                                    { addTo = it }, { deleteTarget = it }, { screen = Screen.WEB }
                                ) { screen = Screen.NOW }
                                Screen.SETTINGS -> SettingsScreen(vm) { screen = Screen.NOW }
                                Screen.WEB -> WebScreen(vm) { screen = Screen.LIST }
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
                    SongMenu(
                        vm, s, onPickCover = { coverTarget = s; picker.launch("image/*") },
                        onAddToPlaylist = { addTo = it }, onDelete = { deleteTarget = it }, onDismiss = { menuSong = null }
                    )
                }
                addTo?.let { l -> AddToPlaylistDialog(vm, l) { addTo = null } }
                deleteTarget?.let { t ->
                    ConfirmDialog(
                        if (t.size == 1) "Delete this song?" else "Delete ${t.size} songs?",
                        "The file${if (t.size > 1) "s" else ""} will be permanently removed from your phone.",
                        "Delete",
                        { vm.requestDelete(t) { sender -> deleteLauncher.launch(IntentSenderRequest.Builder(sender).build()) } },
                        { deleteTarget = null }
                    )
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
    val vis by animateFloatAsState(if (screen == Screen.SETTINGS || screen == Screen.WEB || vm.queue.isEmpty()) 0f else 1f, tween(300), label = "vis")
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
            .fillMaxWidth().padding(horizontal = lerp(m.margin, m.listMargin, t)).height(DockH).alpha(vis)
    ) {
        Column {
            Row(Modifier.fillMaxWidth().height(m.panelH), verticalAlignment = Alignment.CenterVertically) {
                // back + search are shifted left so their glyphs line up with the card edge above
                Box(Modifier.offset(x = (-12).dp).width(34.dp * t).fillMaxHeight().clipToBounds().alpha(t), Alignment.Center) {
                    GlassIcon(Icons.Rounded.ArrowBackIosNew, "Back", size = 17.dp, alpha = 0.85f) { onBack() }
                }
                Box(Modifier.offset(x = (-12).dp).width(34.dp * t).fillMaxHeight().clipToBounds().alpha(t), Alignment.Center) {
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
                // only these 7 cards exist at any time. Composition order = draw order (far first, centre last),
                // so nothing is re-composed while the carousel is moving
                val c = pager.currentPage
                val dPlay = ((vm.index - c % n) % n + n) % n
                val playingPage = c + if (dPlay <= n / 2) dPlay else dPlay - n
                for (off in intArrayOf(-3, 3, -2, 2, -1, 1, 0)) {
                    val page = c + off
                    val song = queue.getOrNull(page % n) ?: continue
                    key(page) {
                        val t by animateFloatAsState(if (page == playingPage) 1f else 0f, tween(450), label = "t")
                        SongCard(
                            song, t, cardW, cardH,
                            Modifier.size(cardW, cardH).graphicsLayer {
                                val d = (page - pager.currentPage) - pager.currentPageOffsetFraction
                                val ad = abs(d)
                                translationX = sign(d) * shiftOf(ad) * cardWpx
                                // left cards turn counter-clockwise, right cards clockwise (facing the centre)
                                rotationY = -d.coerceIn(-1f, 1f) * 50f
                                cameraDistance = 24f * this.density
                                // playing card x1.1, all others x0.9
                                val s = scaleOf(ad) * (0.9f + 0.2f * t)
                                scaleX = s; scaleY = s
                                this.alpha = if (ad <= 2f) 1f else (3f - ad).coerceIn(0f, 1f)
                            },
                            opaque = page == playingPage,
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

// =============================================================== playlist screen
private data class Tile(
    val song: Song, val title: String, val sub: String, val songIndex: Int,
    val group: List<Song>?, val playlist: Playlist? = null, val isNew: Boolean = false
)

private fun tileKey(t: Tile, tab: Int): String = when {
    t.isNew -> "new"
    t.playlist != null -> "p${t.playlist.id}"
    t.songIndex >= 0 -> "s${t.song.id}"
    else -> "g$tab${t.title}"
}

/** Fade/scale-in used only for the first moments after the screen opens; scrolled-in items skip it. */
@Composable
private fun Intro(enabled: Boolean, delayMs: Long, fromBelow: Boolean, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(delayMs); shown = true }
    val e by animateFloatAsState(if (shown) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "e")
    Box(
        Modifier.graphicsLayer {
            alpha = e
            val s = 0.85f + 0.15f * e
            scaleX = s; scaleY = s
            translationY = (1f - e) * 60f * (if (fromBelow) 1f else -1f)
        }
    ) { content() }
}

@Composable
private fun GridTile(
    vm: PlayerViewModel, tile: Tile, active: Boolean, isSelected: Boolean,
    onTap: (Tile) -> Unit, onLong: (Tile) -> Unit
) {
    val m = LocalMetrics.current
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLong)
    Box(
        Modifier.fillMaxWidth().aspectRatio(0.835f).pointerInput(tile) {
            detectTapGestures(onLongPress = { long(tile) }, onTap = { tap(tile) })
        }
    ) {
        if (tile.isNew) NewTile(m.tileW, Modifier.fillMaxSize())
        else SongCard(
            tile.song, 1f, m.tileW, m.tileH, Modifier.fillMaxSize(), tile.title, tile.sub,
            progress = if (active) ({ vm.position.toFloat() / vm.duration.coerceAtLeast(1L) }) else null
        )
        if (isSelected) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(m.tileW * 0.11f)).background(Color.White.copy(0.28f)))
            Icon(
                Icons.Rounded.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(5.dp).size(18.dp),
                tint = Color.White
            )
        }
    }
}

@Composable
fun ListScreen(
    vm: PlayerViewModel, search: String?, onSearch: (String?) -> Unit,
    onMenu: (Song) -> Unit, onAddToPlaylist: (List<Song>) -> Unit, onDelete: (List<Song>) -> Unit,
    onOpenWeb: () -> Unit, onBack: () -> Unit
) {
    val m = LocalMetrics.current
    val ctx = LocalContext.current
    val dens = LocalDensity.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val selected: SnapshotStateList<Long> = remember { mutableStateListOf() }
    val selecting = tab == 0 && selected.isNotEmpty()
    var showSort by remember { mutableStateOf(false) }
    var newPlaylist by remember { mutableStateOf(false) }
    var plMenu by remember { mutableStateOf<Playlist?>(null) }
    val q = search?.trim()?.lowercase().orEmpty()

    val tiles = remember(tab, vm.queue, vm.allSongs, vm.playlists, q) {
        val all: List<Tile> = when (tab) {
            0 -> vm.queue.mapIndexed { i, s -> Tile(s, s.title, s.artist, i, null) }
            1 -> vm.allSongs.groupBy { it.artist }.entries.sortedBy { it.key.lowercase() }
                .map { (n, l) -> Tile(l.first(), n, "${l.size} songs", -1, l) }
            2 -> vm.allSongs.groupBy { it.album }.entries.sortedBy { it.key.lowercase() }
                .map { (n, l) -> Tile(l.first(), n, l.first().artist, -1, l) }
            else -> {
                val byId = vm.allSongs.associateBy { it.id }
                val pls = vm.playlists.map { pl ->
                    val ss = pl.songIds.mapNotNull { byId[it] }
                    Tile(ss.firstOrNull() ?: emptySong(pl.id), pl.name, "${ss.size} songs", -1, ss, pl)
                }
                listOf(Tile(emptySong(0), "New playlist", "", -1, null, null, true)) + pls
            }
        }
        if (q.isEmpty()) all
        else all.filter { !it.isNew && (it.title.lowercase().contains(q) || it.sub.lowercase().contains(q)) }
    }
    val activePos = if (tab == 0) tiles.indexOfFirst { it.songIndex == vm.index } else -1
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = max(0, (max(activePos, 0) / 4 - 1) * 4))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = max(0, max(activePos, 0) - 4))
    var intro by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(900); intro = false }
    LaunchedEffect(tab) { selected.clear() }
    BackHandler(enabled = selecting) { selected.clear() }

    // keep the playing card in the middle, whatever changed the song
    LaunchedEffect(vm.index, tab, tiles.size, vm.viewMode) {
        if (tab != 0 || activePos < 0 || q.isNotEmpty()) return@LaunchedEffect
        if (vm.viewMode == 0) {
            val row = activePos / 4 * 4
            val vh = gridState.layoutInfo.viewportSize.height
            val ih = gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.height ?: 300
            val from = gridState.firstVisibleItemIndex
            if (abs(from - row) > 30) {
                val pre = if (row > from) row - 18 else row + 18
                gridState.scrollToItem(pre.coerceIn(0, max(tiles.lastIndex, 0)))
            }
            gridState.animateScrollToItem(row, -(vh / 2 - ih / 2))
        } else {
            val vh = listState.layoutInfo.viewportSize.height
            val ih = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 130
            val from = listState.firstVisibleItemIndex
            if (abs(from - activePos) > 30) {
                val pre = if (activePos > from) activePos - 18 else activePos + 18
                listState.scrollToItem(pre.coerceIn(0, max(tiles.lastIndex, 0)))
            }
            listState.animateScrollToItem(activePos, -(vh / 2 - ih / 2))
        }
    }

    fun toggle(id: Long) { if (selected.contains(id)) selected.remove(id) else selected.add(id) }

    val onTap: (Tile) -> Unit = { tile ->
        when {
            tile.isNew -> newPlaylist = true
            tile.playlist != null -> { vm.playPlaylist(tile.playlist); if (!tile.group.isNullOrEmpty()) tab = 0 }
            tile.group != null -> { vm.playGroup(tile.group); tab = 0; onSearch(null) }
            selecting -> toggle(tile.song.id)
            tile.songIndex == vm.index -> onBack()
            else -> vm.select(tile.songIndex)
        }
    }
    val onLong: (Tile) -> Unit = { tile ->
        when {
            tile.playlist != null -> plMenu = tile.playlist
            tile.isNew || tile.group != null -> {}
            !selecting && tile.songIndex == vm.index -> onMenu(tile.song)
            else -> toggle(tile.song.id)
        }
    }

    val selSongs = if (selecting) vm.queue.filter { selected.contains(it.id) } else emptyList()

    // pulling up past the end of the song list opens the online music page
    val openWeb by rememberUpdatedState(onOpenWeb)
    val tabNow by rememberUpdatedState(tab)
    val pull = remember {
        object : NestedScrollConnection {
            var acc = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y < 0f) {
                        acc += -available.y
                        if (acc > 260f && tabNow == 0) { acc = 0f; openWeb() }
                    } else acc = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                acc = 0f
                return Velocity.Zero
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            SelectionBar(
                count = selSongs.size, inPlaylist = vm.activePlaylistId != null,
                onPlayNext = { vm.playNext(selSongs); selected.clear() },
                onAdd = { onAddToPlaylist(selSongs) },
                onShare = { shareSongs(ctx, selSongs) },
                onDelete = { onDelete(selSongs) },
                onRemove = { vm.removeFromActivePlaylist(selSongs); selected.clear() },
                onClose = { selected.clear() }
            )
        } else {
            ListHeader(
                tab, { tab = it; if (it == 0) vm.showAll() }, search, onSearch,
                vm.viewMode, { vm.changeViewMode(1 - vm.viewMode) }, { showSort = true }
            )
        }
        val bottom = DockH + 24.dp
        if (vm.viewMode == 0) {
            // grid of cards: only the visible cards exist
            LazyVerticalGrid(
                columns = GridCells.Fixed(4), state = gridState, modifier = Modifier.weight(1f).nestedScroll(pull),
                contentPadding = PaddingValues(start = m.listMargin, end = m.listMargin, top = 14.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(m.tileGap),
                verticalArrangement = Arrangement.spacedBy(m.tileGap)
            ) {
                itemsIndexed(tiles, key = { _, t -> tileKey(t, tab) }, contentType = { _, _ -> 0 }) { pos, tile ->
                    val animateIn = remember { intro }
                    val activeRow = max(activePos, 0) / 4
                    Intro(animateIn, (abs(pos / 4 - activeRow) * 45L).coerceAtMost(500L), pos / 4 >= activeRow) {
                        GridTile(
                            vm, tile, tab == 0 && tile.songIndex == vm.index,
                            tile.songIndex >= 0 && selected.contains(tile.song.id), onTap, onLong
                        )
                    }
                }
                if (tab == 0) item(key = "web", span = { GridItemSpan(maxLineSpan) }) { WebEntry(onOpenWeb) }
            }
        } else {
            // rows without images: title + info only
            LazyColumn(
                state = listState, modifier = Modifier.weight(1f).nestedScroll(pull),
                contentPadding = PaddingValues(start = m.listMargin, end = m.listMargin, top = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(tiles, key = { _, t -> tileKey(t, tab) }, contentType = { _, _ -> 1 }) { _, tile ->
                    val active = tab == 0 && tile.songIndex == vm.index
                    val tap by rememberUpdatedState(onTap)
                    val long by rememberUpdatedState(onLong)
                    SongRow(
                        tile.title, if (tile.isNew) "Create a playlist" else tile.sub, active,
                        selecting && tile.songIndex >= 0, tile.songIndex >= 0 && selected.contains(tile.song.id),
                        Modifier.pointerInput(tile) { detectTapGestures(onLongPress = { long(tile) }, onTap = { tap(tile) }) },
                        progress = if (active) ({ vm.position.toFloat() / vm.duration.coerceAtLeast(1L) }) else null
                    )
                }
                if (tab == 0) item(key = "web") { WebEntry(onOpenWeb) }
            }
        }
        Spacer(Modifier.height(bottom))
    }

    if (showSort) SortDialog(vm) { showSort = false }
    if (newPlaylist) NewPlaylistDialog(vm) { newPlaylist = false }
    plMenu?.let { PlaylistMenu(vm, it) { plMenu = null } }
}

/** Last item of the song list: find and add free music from the web. */
@Composable
private fun WebEntry(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).height(44.dp).clip(RoundedCornerShape(12.dp))
            .drawBehind { drawRect(Color.White.copy(0.11f)); drawRect(Grain.brush) }
            .clickable { onClick() }.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(17.dp), tint = Color.White.copy(0.9f))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Find more music online", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text("Free & Creative Commons - or keep pulling up", color = Color.White.copy(0.55f), fontSize = 9.sp)
        }
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Color.White.copy(0.7f))
    }
}

@Composable
private fun BarIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit) {
    GlassIcon(icon, desc, Modifier.size(30.dp), size = 17.dp, alpha = 0.92f, onClick = onClick)
}

@Composable
private fun SelectionBar(
    count: Int, inPlaylist: Boolean, onPlayNext: () -> Unit, onAdd: () -> Unit, onShare: () -> Unit,
    onDelete: () -> Unit, onRemove: () -> Unit, onClose: () -> Unit
) {
    val m = LocalMetrics.current
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(30.dp), Alignment.Center) {
        GlassSurface(Modifier.padding(horizontal = m.listMargin).fillMaxWidth().height(30.dp), CircleShape) {
            Row(Modifier.fillMaxSize().padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("$count selected", color = Color.White, fontSize = 11.sp, modifier = Modifier.weight(1f))
                BarIcon(Icons.Rounded.PlaylistPlay, "Play next", onPlayNext)
                BarIcon(Icons.Rounded.PlaylistAdd, "Add to playlist", onAdd)
                BarIcon(Icons.Rounded.Share, "Share", onShare)
                if (inPlaylist) BarIcon(Icons.Rounded.RemoveCircleOutline, "Remove from playlist", onRemove)
                BarIcon(Icons.Rounded.Delete, "Delete", onDelete)
                BarIcon(Icons.Rounded.Close, "Cancel selection", onClose)
            }
        }
    }
}

@Composable
private fun ListHeader(
    tab: Int, onTab: (Int) -> Unit, search: String?, onSearch: (String?) -> Unit,
    viewMode: Int, onViewMode: () -> Unit, onSort: () -> Unit
) {
    val m = LocalMetrics.current
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(30.dp), Alignment.Center) {
        if (search == null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = m.listMargin), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    listOf("SONG", "ARTIST", "ALBUM", "LISTS").forEachIndexed { i, name ->
                        val sel = i == tab
                        Box(
                            Modifier.height(22.dp).clip(CircleShape)
                                .background(if (sel) Color.White.copy(0.26f) else Color.Transparent)
                                .clickable { onTab(i) }.padding(horizontal = 11.dp),
                            Alignment.Center
                        ) {
                            Text(
                                name, fontSize = 10.sp, letterSpacing = 0.4.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White.copy(if (sel) 1f else 0.68f)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                GlassIcon(Icons.Rounded.Sort, "Sort", Modifier.size(26.dp), size = 16.dp, alpha = 0.85f) { onSort() }
                // the glyph (not the touch box) ends exactly on the right margin
                GlassIcon(
                    if (viewMode == 0) Icons.Rounded.ViewList else Icons.Rounded.GridView, "Change view",
                    Modifier.size(26.dp).offset(x = 5.dp), size = 16.dp, alpha = 0.85f
                ) { onViewMode() }
            }
        } else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            GlassSurface(Modifier.padding(horizontal = m.listMargin).fillMaxWidth().height(28.dp), CircleShape) {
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

// =============================================================== settings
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
private fun ActionChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).background(Color.White.copy(0.22f)).clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 6.dp)
    ) { Text(label, color = Color.White, fontSize = 10.5.sp) }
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
private fun StatLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(label, color = Color.White.copy(0.7f), fontSize = 11.sp)
        Text(value, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProfileSection(vm: PlayerViewModel) {
    var editName by remember { mutableStateOf(false) }
    var statsOpen by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.setProfilePhoto(uri)
    }
    // computed only when the tab is opened
    val snap = remember(statsOpen) { if (statsOpen) vm.statsSnapshot() else null }
    val arrow by animateFloatAsState(if (statsOpen) 180f else 0f, tween(250), label = "arrow")
    Section("Profile") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(vm.profilePhotoPath, vm.profilePhotoVer, 58.dp, Modifier.clickable { picker.launch("image/*") })
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    vm.profileName.ifEmpty { "Tap to set your name" }, color = Color.White, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.clickable { editName = true }
                )
                Text("Tap the photo to change it", color = Color.White.copy(0.5f), fontSize = 9.sp)
            }
        }
        // collapsed tab: the listening statistics only open when the user asks for them
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(0.10f))
                .clickable { statsOpen = !statsOpen }.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Listening statistics", color = Color.White, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp).rotate(arrow), tint = Color.White.copy(0.8f))
        }
        AnimatedVisibility(visible = statsOpen && snap != null) {
            if (snap != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatLine("Total listening time", fmtDur(snap.totalMs))
                StatLine("Today", fmtDur(snap.todayMs))
                StatLine("Last 7 days", fmtDur(snap.weekMs))
                StatLine("Songs played", "${snap.plays} plays · ${snap.songsPlayed} songs")
                if (snap.top.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text("TOP 10 BY LISTENING TIME", color = Color.White.copy(0.6f), fontSize = 9.sp, letterSpacing = 1.2.sp)
                    snap.top.forEachIndexed { i, (s, ms) ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", color = Color.White.copy(0.5f), fontSize = 10.sp, modifier = Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.title, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(s.artist, color = Color.White.copy(0.55f), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(fmtDur(ms), color = Color.White.copy(0.8f), fontSize = 10.sp)
                        }
                    }
                } else Text("Nothing played yet.", color = Color.White.copy(0.5f), fontSize = 10.sp)
            }
        }
    }
    if (editName) NameDialog(vm.profileName, { vm.changeProfileName(it) }) { editName = false }
}

/** Opens the MIUI/HyperOS permission page of the app (Show on lock screen, pop-up windows...). */
private fun openAppPermissions(ctx: android.content.Context) {
    try {
        val i = Intent("miui.intent.action.APP_PERM_EDITOR")
        i.setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
        i.putExtra("extra_pkgname", ctx.packageName)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    } catch (e: Exception) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e2: Exception) {
        }
    }
}

@Composable
fun SettingsScreen(vm: PlayerViewModel, onBack: () -> Unit) {
    val m = LocalMetrics.current
    val ctx = LocalContext.current
    val fx = vm.fx
    val cur = vm.queue.getOrNull(vm.index)
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    LaunchedEffect(Unit) { while (true) { canOverlay = Settings.canDrawOverlays(ctx); delay(1000) } }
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
        ProfileSection(vm)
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
            if (cur != null) {
                Text("Song: ${cur.title}", color = Color.White.copy(0.75f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ActionChip("Set for this song") {
                        vm.eqStore.put(cur.id, fx.snapshot())
                        fx.applyForSong(vm.eqStore.get(cur.id))
                    }
                    if (vm.eqStore.has(cur.id)) ActionChip("Remove") {
                        vm.eqStore.remove(cur.id)
                        fx.applyForSong(null)
                    }
                }
                if (fx.songActive) Text("This song plays with its own equalizer.", color = Color.White.copy(0.55f), fontSize = 9.sp)
            }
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
        Section("Lock screen") {
            SwitchRow("Full-screen player on lock screen", vm.lockScreenOn) { on ->
                vm.changeLockScreen(on)
                if (on && !canOverlay) ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            Text(
                if (canOverlay) "Permission granted. The player shows when the screen turns on while music is playing."
                else "Needs the \"Display over other apps\" permission (on Xiaomi also allow \"Display pop-up windows while running in the background\").",
                color = Color.White.copy(0.55f), fontSize = 9.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!canOverlay) ActionChip("Grant permission") {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                ActionChip("App permissions") { openAppPermissions(ctx) }
            }
            Text(
                "Xiaomi / HyperOS: in App permissions also allow \"Show on lock screen\" and " +
                    "\"Display pop-up windows while running in the background\", and set Battery saver to \"No restrictions\".",
                color = Color.White.copy(0.55f), fontSize = 9.sp
            )
        }
        Section("Library") {
            Text("Hide tracks shorter than", color = Color.White, fontSize = 12.sp)
            ChipRow(listOf("Off" to 0, "30 s" to 30, "60 s" to 60), vm.minSeconds) { vm.changeMinSeconds(it) }
        }
        Text("$APP_NAME 2.0", color = Color.White.copy(0.4f), fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(16.dp))
    }
}
