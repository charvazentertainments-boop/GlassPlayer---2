package com.glass.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

const val APP_NAME = "Glass Player"

/** Share one or many songs through the system share sheet. */
fun shareSongs(ctx: Context, songs: List<Song>) {
    if (songs.isEmpty()) return
    val i = if (songs.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, songs[0].uri)
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(songs.map { it.uri }))
    i.type = "audio/*"
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val clip = ClipData.newRawUri("songs", songs[0].uri)
    songs.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
    i.clipData = clip
    ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Start-up screen: logo (res/drawable-nodpi/icon.png) + app name; the library loads behind it. */
@Composable
fun Splash() {
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { go = true }
    val p by animateFloatAsState(if (go) 1f else 0f, tween(900, easing = FastOutSlowInEasing), label = "splash")
    val inf = rememberInfiniteTransition(label = "loader")
    val x by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "x"
    )
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1C1715), Color(0xFF090706))))
            .pointerInput(Unit) { detectTapGestures { } },
        Alignment.Center
    ) {
        Column(Modifier.offset(y = (-16).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painterResource(R.drawable.icon), null,
                Modifier.size(92.dp).clip(RoundedCornerShape(22.dp)).graphicsLayer {
                    alpha = p
                    val s = 0.88f + 0.12f * p
                    scaleX = s; scaleY = s
                }
            )
            Spacer(Modifier.height(22.dp))
            Text(
                APP_NAME.uppercase(), color = Color.White.copy(0.88f), fontSize = 13.sp,
                fontWeight = FontWeight.Light, letterSpacing = 5.sp, modifier = Modifier.graphicsLayer { alpha = p }
            )
            Spacer(Modifier.height(16.dp))
            Box(Modifier.width(44.dp).height(1.5.dp).clip(CircleShape).background(Color.White.copy(0.14f))) {
                Box(Modifier.offset(x = (58f * x - 14f).dp).width(14.dp).fillMaxHeight().background(Color.White.copy(0.75f)))
            }
        }
    }
}

@Composable
internal fun DialogBox(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.widthIn(max = 300.dp).fillMaxWidth().clip(shape)
            .background(Color(0xF0201C1B)).drawBehind { drawRect(Grain.brush) }
            .border(1.dp, Color.White.copy(0.14f), shape).padding(18.dp),
        content = content
    )
}

@Composable
internal fun MenuItem(icon: ImageVector, label: String, danger: Boolean = false, trailing: String? = null, onClick: () -> Unit) {
    val c = if (danger) Color(0xFFFF8A80) else Color.White
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClick() }.padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = c.copy(0.9f))
        Spacer(Modifier.width(12.dp))
        Text(label, color = c, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, color = Color.White.copy(0.5f), fontSize = 10.sp)
    }
}

@Composable
internal fun Field(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label.uppercase(), color = Color.White.copy(0.55f), fontSize = 8.5.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(0.10f)).padding(horizontal = 12.dp),
            Alignment.CenterStart
        ) {
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                cursorBrush = SolidColor(Color.White)
            )
        }
    }
}

@Composable
private fun Buttons(confirm: String, danger: Boolean = false, enabled: Boolean = true, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.End) {
        Text("Cancel", color = Color.White.copy(0.7f), fontSize = 12.sp,
            modifier = Modifier.clip(CircleShape).clickable { onCancel() }.padding(horizontal = 14.dp, vertical = 8.dp))
        Spacer(Modifier.width(6.dp))
        Text(confirm, color = if (danger) Color(0xFFFF8A80) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(CircleShape).background(Color.White.copy(if (enabled) 0.22f else 0.08f))
                .clickable(enabled = enabled) { onConfirm() }.padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(message, color = Color.White.copy(0.7f), fontSize = 11.sp)
            Spacer(Modifier.height(16.dp))
            Buttons(confirm, danger = true, onCancel = onDismiss) { onConfirm(); onDismiss() }
        }
    }
}

/** Long-press menu of the playing song. */
@Composable
fun SongMenu(
    vm: PlayerViewModel, song: Song,
    onPickCover: () -> Unit, onAddToPlaylist: (List<Song>) -> Unit, onDelete: (List<Song>) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            if (!editing) {
                Text(song.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artist, color = Color.White.copy(0.6f), fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                MenuItem(Icons.Rounded.Image, "Change cover image") { onPickCover(); onDismiss() }
                if (song.coverPath != null)
                    MenuItem(Icons.Rounded.Restore, "Use original cover") { vm.resetCover(song); onDismiss() }
                MenuItem(Icons.Rounded.Edit, "Edit title, artist, album") { editing = true }
                if (vm.isEdited(song))
                    MenuItem(Icons.Rounded.Restore, "Restore original info") { vm.resetInfo(song); onDismiss() }
                MenuItem(Icons.Rounded.PlaylistAdd, "Add to playlist") { onAddToPlaylist(listOf(song)); onDismiss() }
                MenuItem(Icons.Rounded.Share, "Share") { shareSongs(ctx, listOf(song)); onDismiss() }
                MenuItem(Icons.Rounded.Delete, "Delete from device", danger = true) { onDelete(listOf(song)); onDismiss() }
            } else {
                var title by remember { mutableStateOf(song.title) }
                var artist by remember { mutableStateOf(song.artist) }
                var album by remember { mutableStateOf(song.album) }
                Text("EDIT INFO", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.height(12.dp))
                Field("Title", title) { title = it }
                Spacer(Modifier.height(10.dp))
                Field("Artist", artist) { artist = it }
                Spacer(Modifier.height(10.dp))
                Field("Album", album) { album = it }
                Spacer(Modifier.height(16.dp))
                Buttons("Save", onCancel = onDismiss) { vm.editInfo(song, title, artist, album); onDismiss() }
            }
        }
    }
}

/** Pick a playlist (or create one) for the given songs. */
@Composable
fun AddToPlaylistDialog(vm: PlayerViewModel, songs: List<Song>, onDismiss: () -> Unit) {
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            Text("ADD TO PLAYLIST", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(10.dp))
            if (creating) {
                Field("Playlist name", name) { name = it }
                Spacer(Modifier.height(14.dp))
                Buttons("Create", enabled = name.isNotBlank(), onCancel = { creating = false }) {
                    vm.createPlaylist(name, songs); onDismiss()
                }
            } else {
                MenuItem(Icons.Rounded.Add, "New playlist") { creating = true }
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(vm.playlists, key = { it.id }) { pl ->
                        MenuItem(Icons.Rounded.QueueMusic, pl.name, trailing = "${pl.songIds.size}") {
                            vm.addToPlaylist(pl.id, songs); onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewPlaylistDialog(vm: PlayerViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            Text("NEW PLAYLIST", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(12.dp))
            Field("Name", name) { name = it }
            Spacer(Modifier.height(16.dp))
            Buttons("Create", enabled = name.isNotBlank(), onCancel = onDismiss) { vm.createPlaylist(name); onDismiss() }
        }
    }
}

@Composable
fun PlaylistMenu(vm: PlayerViewModel, playlist: Playlist, onDismiss: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(playlist.name) }
    if (deleting) {
        ConfirmDialog("Delete playlist?", "\"${playlist.name}\" will be removed. Your songs stay on the phone.", "Delete",
            { vm.deletePlaylist(playlist.id) }, onDismiss)
        return
    }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            if (!renaming) {
                Text(playlist.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                MenuItem(Icons.Rounded.Edit, "Rename") { renaming = true }
                MenuItem(Icons.Rounded.Delete, "Delete playlist", danger = true) { deleting = true }
            } else {
                Field("Name", name) { name = it }
                Spacer(Modifier.height(16.dp))
                Buttons("Save", enabled = name.isNotBlank(), onCancel = onDismiss) { vm.renamePlaylist(playlist.id, name); onDismiss() }
            }
        }
    }
}

@Composable
fun SortDialog(vm: PlayerViewModel, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            Text("SORT SONGS", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(10.dp))
            listOf(
                Triple(0, Icons.Rounded.SortByAlpha, "Alphabetical (A-Z)"),
                Triple(1, Icons.Rounded.History, "Recently played"),
                Triple(2, Icons.Rounded.TrendingUp, "Most played")
            ).forEach { (mode, icon, label) ->
                MenuItem(icon, label, trailing = if (vm.sortMode == mode) "✓" else null) {
                    vm.changeSort(mode); onDismiss()
                }
            }
        }
    }
}

@Composable
fun NameDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(current) }
    Dialog(onDismissRequest = onDismiss) {
        DialogBox {
            Text("YOUR NAME", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(12.dp))
            Field("Name", name) { name = it }
            Spacer(Modifier.height(16.dp))
            Buttons("Save", onCancel = onDismiss) { onSave(name); onDismiss() }
        }
    }
}
