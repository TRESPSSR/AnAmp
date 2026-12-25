// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.mobile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Immutable snapshot combining a [LibraryVm] with its preloaded first page so tab transitions
 * and drill-in animations never flash empty or mutate the exiting tab.
 */
@Immutable
private data class LibraryPageSnapshot(
    val vm: LibraryVm,
    val epoch: Int,
    val albums: List<AlbumRowVm> = emptyList(),
    val artists: List<ArtistRowVm> = emptyList(),
    val groups: List<GroupRowVm> = emptyList(),
    val tracks: List<TrackRowVm> = emptyList(),
)

private fun MobileCoreBridge.loadSnapshot(
    vm: LibraryVm,
    epoch: Int,
): LibraryPageSnapshot =
    when (vm.view) {
        LibraryViewKind.AlbumsGrid, LibraryViewKind.AlbumsList ->
            LibraryPageSnapshot(vm = vm, epoch = epoch, albums = albumsPage(0, PAGE_SIZE))

        LibraryViewKind.ArtistsList ->
            LibraryPageSnapshot(vm = vm, epoch = epoch, artists = artistsPage(0, PAGE_SIZE))

        LibraryViewKind.GenresList, LibraryViewKind.FoldersList, LibraryViewKind.PlaylistsList ->
            LibraryPageSnapshot(vm = vm, epoch = epoch, groups = groupsPage(0, PAGE_SIZE))

        LibraryViewKind.TracksList ->
            LibraryPageSnapshot(vm = vm, epoch = epoch, tracks = tracksPage(0, PAGE_SIZE))
    }

/**
 * Shared 120 Hz GPU-rendered Media Library (Direction B: Filter Chips & Direct Browse).
 *
 * Runs identically on Android (Skia/Vulkan) and iOS (Skiko/Metal) from `commonMain`,
 * driven exclusively by [MobileCoreBridge] (`core/mobile` in Rust).
 */
@Composable
fun AlpacaLibraryScreen(
    bridge: MobileCoreBridge,
    coverLoader: CoverLoader,
    darkTheme: Boolean,
    revision: Int,
    playingLocation: String?,
    playingActive: Boolean,
    topPadding: Dp,
    bottomPadding: Dp,
    onEffect: (MobileEffect) -> Unit,
    modifier: Modifier = Modifier,
    backTrigger: Int = 0,
    palette: AlpacaPalette = AlpacaTokens.palette(darkTheme),
) {
    val coverCache = remember(coverLoader) { CoverCache(coverLoader) }
    val scope = rememberCoroutineScope()

    var epochCounter by remember(bridge) { mutableIntStateOf(0) }
    var snapshot by remember(bridge) { mutableStateOf<LibraryPageSnapshot?>(null) }
    var transitionDirection by remember { mutableIntStateOf(1) }

    fun send(
        action: MobileAction,
        dir: Int = 1,
    ) {
        transitionDirection = dir
        scope.launch {
            val (nextSnap, effects) =
                withContext(Dispatchers.Default) {
                    val result = bridge.dispatch(action)
                    val nextEpoch = epochCounter + 1
                    bridge.loadSnapshot(result.library, nextEpoch) to result.effects
                }
            epochCounter = nextSnap.epoch
            snapshot = nextSnap
            effects.forEach(onEffect)
        }
    }

    LaunchedEffect(bridge, playingLocation, playingActive) {
        val nextSnap =
            withContext(Dispatchers.Default) {
                bridge.setPlaying(playingLocation, playingActive)
                val nextEpoch = epochCounter + 1
                bridge.loadSnapshot(bridge.libraryVm(), nextEpoch)
            }
        epochCounter = nextSnap.epoch
        snapshot = nextSnap
    }

    LaunchedEffect(bridge, revision) {
        if (revision > 0) {
            val nextSnap =
                withContext(Dispatchers.Default) {
                    val nextEpoch = epochCounter + 1
                    bridge.loadSnapshot(bridge.libraryVm(), nextEpoch)
                }
            epochCounter = nextSnap.epoch
            snapshot = nextSnap
        }
    }

    LaunchedEffect(backTrigger) {
        if (backTrigger > 0) {
            send(MobileAction.Back, dir = -1)
        }
    }

    val s = LocalAlpacaStrings.current
    val vm = snapshot?.vm ?: LibraryVm(title = s.libraryTitle, atRoot = true)

    LaunchedEffect(bridge, vm.asking) {
        if (!vm.asking) return@LaunchedEffect
        while (true) {
            delay(200L)
            val nextSnap =
                withContext(Dispatchers.Default) {
                    val result = bridge.dispatch(MobileAction.PollShelves)
                    val nextEpoch = epochCounter + 1
                    bridge.loadSnapshot(result.library, nextEpoch)
                }
            epochCounter = nextSnap.epoch
            snapshot = nextSnap
            if (!nextSnap.vm.asking) break
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(palette.window)
                .padding(top = topPadding),
    ) {
        LibraryTopBar(
            vm = vm,
            palette = palette,
            onBack = { send(MobileAction.Back, dir = -1) },
            onToRoot = { send(MobileAction.ToRoot, dir = -1) },
            onSelectSource = { key -> send(MobileAction.SelectSource(key), dir = 1) },
            onToggleSearch = { send(MobileAction.SetSearchOpen(!vm.searchOpen), dir = 0) },
            onClose = { onEffect(MobileEffect.CloseLibrary) },
        )

        if (vm.atRoot || vm.searchOpen) {
            AnimatedContent(
                targetState = vm.searchOpen,
                transitionSpec = {
                    fadeIn(tween(AlpacaTokens.Motion.SEARCH_CROSSFADE_MS)) togetherWith
                        fadeOut(tween(AlpacaTokens.Motion.SEARCH_CROSSFADE_MS))
                },
                label = "chipsOrSearch",
            ) { searchOpen ->
                if (searchOpen) {
                    SearchBar(
                        query = vm.searchQuery,
                        palette = palette,
                        onQueryChange = { q -> send(MobileAction.SetSearchQuery(q), dir = 0) },
                        onClose = { send(MobileAction.SetSearchOpen(false), dir = 0) },
                    )
                } else {
                    FilterChipStrip(
                        chips = vm.chips,
                        activeIndex = vm.activeChip,
                        palette = palette,
                        onSelect = { idx ->
                            val dir = if (idx >= vm.activeChip) 1 else -1
                            send(MobileAction.SelectChip(idx), dir = dir)
                        },
                    )
                }
            }
        }

        val loadedSnapshot = snapshot
        if (loadedSnapshot == null) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
        AnimatedContent(
            targetState = loadedSnapshot,
            contentKey = { snap ->
                Triple(
                    snap.vm.view,
                    snap.vm.atRoot,
                    if (snap.vm.atRoot) snap.vm.activeChip else snap.vm.title,
                )
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                val d = transitionDirection
                val dur = AlpacaTokens.Motion.TAB_SLIDE_MS
                if (d == 0) {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                } else {
                    (
                        slideInHorizontally(tween(dur)) { full -> full / 5 * d } +
                            fadeIn(tween(dur))
                    ) togetherWith (
                        slideOutHorizontally(tween(dur)) { full -> -full / 6 * d } +
                            fadeOut(tween(dur - 40))
                    )
                }
            },
            label = "libraryContent",
        ) { pageSnap ->
            val pageVm = pageSnap.vm
            when (pageVm.view) {
                LibraryViewKind.AlbumsGrid ->
                    AlbumsGridContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.albums,
                        coverCache = coverCache,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenAlbum = { album ->
                            val sk = album.sourceKey
                            val rid = album.remoteId
                            if (sk != null && rid != null) {
                                send(
                                    MobileAction.OpenRemoteAlbum(sk, rid, album.title, album.subtitle),
                                    dir = 1,
                                )
                            } else {
                                send(
                                    MobileAction.OpenAlbum(album.id, album.title, album.subtitle),
                                    dir = 1,
                                )
                            }
                        },
                    )

                LibraryViewKind.AlbumsList ->
                    AlbumsListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.albums,
                        coverCache = coverCache,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenAlbum = { album ->
                            val sk = album.sourceKey
                            val rid = album.remoteId
                            if (sk != null && rid != null) {
                                send(
                                    MobileAction.OpenRemoteAlbum(sk, rid, album.title, album.subtitle),
                                    dir = 1,
                                )
                            } else {
                                send(
                                    MobileAction.OpenAlbum(album.id, album.title, album.subtitle),
                                    dir = 1,
                                )
                            }
                        },
                    )

                LibraryViewKind.ArtistsList ->
                    ArtistsListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.artists,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenArtist = { artist ->
                            val sk = artist.sourceKey
                            val rid = artist.remoteId
                            if (sk != null && rid != null) {
                                send(MobileAction.OpenRemoteArtist(sk, rid, artist.name), dir = 1)
                            } else {
                                send(MobileAction.OpenArtist(artist.id, artist.name), dir = 1)
                            }
                        },
                    )

                LibraryViewKind.GenresList ->
                    GroupsListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.groups,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenGroup = { group ->
                            send(MobileAction.OpenGenre(group.id, group.name), dir = 1)
                        },
                    )

                LibraryViewKind.FoldersList ->
                    GroupsListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.groups,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenGroup = { group ->
                            send(MobileAction.OpenFolder(group.id, group.name), dir = 1)
                        },
                    )

                LibraryViewKind.PlaylistsList ->
                    GroupsListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.groups,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onOpenGroup = { group ->
                            val sk = group.sourceKey ?: return@GroupsListContent
                            val rid = group.remoteId ?: return@GroupsListContent
                            send(MobileAction.OpenPlaylist(sk, rid, group.name), dir = 1)
                        },
                    )

                LibraryViewKind.TracksList ->
                    TracksListContent(
                        bridge = bridge,
                        itemCount = pageVm.itemCount,
                        epoch = pageSnap.epoch,
                        initialPage = pageSnap.tracks,
                        albumHeader = pageVm.albumHeader,
                        playingActive = pageVm.playingActive,
                        coverCache = coverCache,
                        palette = palette,
                        bottomPadding = bottomPadding,
                        asking = pageVm.asking,
                        onPlayAll = { send(MobileAction.PlayAll, dir = 0) },
                        onEnqueueAll = { send(MobileAction.EnqueueAll, dir = 0) },
                        onPlayTrack = { idx -> send(MobileAction.PlayTrack(idx), dir = 0) },
                        onEnqueueTrack = { idx -> send(MobileAction.EnqueueTrack(idx), dir = 0) },
                    )
            }
        }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryTopBar(
    vm: LibraryVm,
    palette: AlpacaPalette,
    onBack: () -> Unit,
    onToRoot: () -> Unit,
    onSelectSource: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(AlpacaTokens.Spacing.navBarHeight)
                .padding(horizontal = AlpacaTokens.Spacing.screenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!vm.atRoot) {
            Box(
                modifier =
                    Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                        .background(palette.control)
                        .combinedClickable(onClick = onBack, onLongClick = onToRoot),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "‹",
                    color = palette.text,
                    fontSize = AlpacaTokens.Type.rootTitle,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = vm.title,
                color = palette.text,
                fontSize = AlpacaTokens.Type.subTitle,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            val switcher = vm.sourceSwitcher
            if (switcher != null) {
                var expanded by remember { mutableStateOf(false) }
                Box(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                                .background(palette.control)
                                .border(1.dp, palette.edge, RoundedCornerShape(AlpacaTokens.Radius.pill))
                                .clickable { expanded = true }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = switcher.activeLabel,
                            color = palette.text,
                            fontSize = AlpacaTokens.Type.subTitle,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "▾",
                            color = palette.dim,
                            fontSize = AlpacaTokens.Type.rowSubtitle,
                        )
                    }
                    AlpacaMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                    ) {
                        switcher.options.forEach { opt ->
                            val selected = opt.key == switcher.activeKey
                            AlpacaMenuItem(
                                text = opt.label,
                                selected = selected,
                                onClick = {
                                    expanded = false
                                    onSelectSource(opt.key)
                                },
                            )
                        }
                    }
                }
            } else {
                val s = LocalAlpacaStrings.current
                Text(
                    text = if (vm.atRoot) s.libraryTitle else vm.title,
                    color = palette.text,
                    fontSize = AlpacaTokens.Type.rootTitle,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(Modifier.width(8.dp))
        TopBarIconButton(
            label = if (vm.searchOpen) "✕" else "⌕",
            active = vm.searchOpen,
            palette = palette,
            onClick = onToggleSearch,
        )
        Spacer(Modifier.width(8.dp))
        TopBarIconButton(
            label = "✕",
            active = false,
            palette = palette,
            onClick = onClose,
        )
    }
}

@Composable
private fun TopBarIconButton(
    label: String,
    active: Boolean,
    palette: AlpacaPalette,
    onClick: () -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = if (active) palette.accent else palette.control,
        animationSpec = AlpacaTokens.Motion.chipSpring(),
        label = "iconBg",
    )
    val fg by animateColorAsState(
        targetValue = if (active) palette.onAccent else palette.text,
        animationSpec = AlpacaTokens.Motion.chipSpring(),
        label = "iconFg",
    )
    Box(
        modifier =
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                .background(bg)
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = AlpacaTokens.Type.subTitle,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun FilterChipStrip(
    chips: List<ChipVm>,
    activeIndex: Int,
    palette: AlpacaPalette,
    onSelect: (Int) -> Unit,
) {
    LazyRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(AlpacaTokens.Spacing.chipBarHeight),
        contentPadding = PaddingValues(horizontal = AlpacaTokens.Spacing.screenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(AlpacaTokens.Spacing.chipGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(chips, key = { _, chip -> chip.id }) { index, chip ->
            val selected = index == activeIndex
            val bg by animateColorAsState(
                targetValue = if (selected) palette.accent else palette.control,
                animationSpec = AlpacaTokens.Motion.chipSpring(),
                label = "chipBg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) palette.onAccent else palette.text,
                animationSpec = AlpacaTokens.Motion.chipSpring(),
                label = "chipFg",
            )
            val s = LocalAlpacaStrings.current
            val chipLabel =
                when (chip.id) {
                    "albums" -> s.libraryChipAlbums
                    "music" -> s.libraryChipMusic
                    "folders" -> s.libraryChipFolders
                    "genres" -> s.libraryChipGenres
                    "playlists" -> s.libraryChipPlaylists
                    "recent" -> s.libraryChipRecent
                    "most_played" -> s.libraryChipMostPlayed
                    "history" -> s.libraryChipHistory
                    "unplayed" -> s.libraryChipUnplayed
                    else -> chip.label
                }
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                        .background(bg)
                        .clickable { onSelect(index) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = chipLabel,
                    color = fg,
                    fontSize = AlpacaTokens.Type.chip,
                    lineHeight = 18.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SearchBar(
    query: String,
    palette: AlpacaPalette,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { requester.requestFocus() }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(AlpacaTokens.Spacing.searchBarHeight)
                .padding(horizontal = AlpacaTokens.Spacing.screenHorizontal, vertical = 4.dp)
                .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                .background(palette.control)
                .border(1.dp, palette.edge, RoundedCornerShape(AlpacaTokens.Radius.pill))
                .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val s = LocalAlpacaStrings.current
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = s.librarySearchHint,
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowTitle,
                    lineHeight = 20.sp,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle =
                    TextStyle(
                        color = palette.text,
                        fontSize = AlpacaTokens.Type.rowTitle,
                        lineHeight = 20.sp,
                    ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(requester),
            )
        }
        if (query.isNotEmpty()) {
            Text(
                text = s.commonClear,
                color = palette.accent,
                fontSize = AlpacaTokens.Type.rowSubtitle,
                fontWeight = FontWeight.Medium,
                modifier =
                    Modifier
                        .clickable { onQueryChange("") }
                        .padding(start = 10.dp),
            )
        } else {
            Text(
                text = s.commonCancel,
                color = palette.dim,
                fontSize = AlpacaTokens.Type.rowSubtitle,
                modifier =
                    Modifier
                        .clickable(onClick = onClose)
                        .padding(start = 10.dp),
            )
        }
    }
}

/** Virtualized page cache pre-seeded with page 0 so tab switches have zero blank/skeleton frames. */
private const val PAGE_SIZE = 48

@Composable
private fun <T> rememberPagedItems(
    epoch: Int,
    initialPage: List<T>,
    fetch: (offset: Int, limit: Int) -> List<T>,
): (Int) -> T? {
    val pages =
        remember(epoch, initialPage) {
            mutableStateMapOf<Int, List<T>>().apply {
                if (initialPage.isNotEmpty()) put(0, initialPage)
            }
        }
    val loading = remember(epoch, initialPage) { mutableSetOf<Int>() }
    val scope = rememberCoroutineScope()

    return { index ->
        val pageIndex = index / PAGE_SIZE
        val page = pages[pageIndex]
        if (page == null && loading.add(pageIndex)) {
            scope.launch {
                val loaded = withContext(Dispatchers.Default) { fetch(pageIndex * PAGE_SIZE, PAGE_SIZE) }
                pages[pageIndex] = loaded
            }
        }
        page?.getOrNull(index - pageIndex * PAGE_SIZE)
    }
}

@Composable
private fun AlbumsGridContent(
    bridge: MobileCoreBridge,
    itemCount: Int,
    epoch: Int,
    initialPage: List<AlbumRowVm>,
    coverCache: CoverCache,
    palette: AlpacaPalette,
    bottomPadding: Dp,
    asking: Boolean,
    onOpenAlbum: (AlbumRowVm) -> Unit,
) {
    val itemAt = rememberPagedItems(epoch, initialPage) { offset, limit -> bridge.albumsPage(offset, limit) }
    if (itemCount == 0) {
        EmptyState(palette, asking = asking)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = AlpacaTokens.Spacing.screenHorizontal,
                end = AlpacaTokens.Spacing.screenHorizontal,
                top = 8.dp,
                bottom = bottomPadding + 16.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(AlpacaTokens.Spacing.gridGap),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(count = itemCount) { index ->
            val album = itemAt(index)
            if (album == null) {
                AlbumTileSkeleton(palette)
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AlpacaTokens.Radius.albumCover))
                            .clickable { onOpenAlbum(album) },
                ) {
                    CoverArt(
                        location = album.coverLocation,
                        tintSeed = album.tintSeed.ifEmpty { album.title },
                        cornerRadius = AlpacaTokens.Radius.albumCover,
                        cache = coverCache,
                        palette = palette,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                    )
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = album.title,
                        color = palette.text,
                        fontSize = AlpacaTokens.Type.rowTitle,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (album.subtitle.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = album.subtitle,
                            color = palette.dim,
                            fontSize = AlpacaTokens.Type.rowSubtitle,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumTileSkeleton(palette: AlpacaPalette) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(AlpacaTokens.Radius.albumCover))
                    .background(palette.card),
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier =
                Modifier
                    .fillMaxWidth(0.7f)
                    .height(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.card),
        )
    }
}

@Composable
private fun AlbumsListContent(
    bridge: MobileCoreBridge,
    itemCount: Int,
    epoch: Int,
    initialPage: List<AlbumRowVm>,
    coverCache: CoverCache,
    palette: AlpacaPalette,
    bottomPadding: Dp,
    asking: Boolean,
    onOpenAlbum: (AlbumRowVm) -> Unit,
) {
    val itemAt = rememberPagedItems(epoch, initialPage) { offset, limit -> bridge.albumsPage(offset, limit) }
    if (itemCount == 0) {
        EmptyState(palette, asking = asking)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 16.dp),
    ) {
        items(count = itemCount) { index ->
            val album = itemAt(index) ?: return@items
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(AlpacaTokens.Spacing.trackRowHeight)
                        .clickable { onOpenAlbum(album) }
                        .padding(horizontal = AlpacaTokens.Spacing.rowHorizontal),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(
                    location = album.coverLocation,
                    tintSeed = album.tintSeed.ifEmpty { album.title },
                    cornerRadius = AlpacaTokens.Radius.trackThumb,
                    cache = coverCache,
                    palette = palette,
                    modifier = Modifier.size(AlpacaTokens.Spacing.trackThumb),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = album.title,
                        color = palette.text,
                        fontSize = AlpacaTokens.Type.rowTitle,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (album.subtitle.isNotEmpty()) {
                        Text(
                            text = album.subtitle,
                            color = palette.dim,
                            fontSize = AlpacaTokens.Type.rowSubtitle,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistsListContent(
    bridge: MobileCoreBridge,
    itemCount: Int,
    epoch: Int,
    initialPage: List<ArtistRowVm>,
    palette: AlpacaPalette,
    bottomPadding: Dp,
    asking: Boolean,
    onOpenArtist: (ArtistRowVm) -> Unit,
) {
    val itemAt = rememberPagedItems(epoch, initialPage) { offset, limit -> bridge.artistsPage(offset, limit) }
    if (itemCount == 0) {
        EmptyState(palette, asking = asking)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 16.dp),
    ) {
        items(count = itemCount) { index ->
            val artist = itemAt(index) ?: return@items
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenArtist(artist) }
                        .padding(
                            horizontal = AlpacaTokens.Spacing.rowHorizontal,
                            vertical = 11.dp,
                        ),
            ) {
                Text(
                    text = artist.name,
                    color = palette.text,
                    fontSize = AlpacaTokens.Type.rowTitle,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (artist.subtitle.isNotEmpty()) {
                    Text(
                        text = artist.subtitle,
                        color = palette.dim,
                        fontSize = AlpacaTokens.Type.rowSubtitle,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(
                color = palette.edge.copy(alpha = 0.45f),
                modifier = Modifier.padding(start = AlpacaTokens.Spacing.rowHorizontal),
            )
        }
    }
}

@Composable
private fun GroupsListContent(
    bridge: MobileCoreBridge,
    itemCount: Int,
    epoch: Int,
    initialPage: List<GroupRowVm>,
    palette: AlpacaPalette,
    bottomPadding: Dp,
    asking: Boolean,
    onOpenGroup: (GroupRowVm) -> Unit,
) {
    val itemAt = rememberPagedItems(epoch, initialPage) { offset, limit -> bridge.groupsPage(offset, limit) }
    if (itemCount == 0) {
        EmptyState(palette, asking = asking)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 16.dp),
    ) {
        items(count = itemCount) { index ->
            val group = itemAt(index) ?: return@items
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenGroup(group) }
                        .padding(
                            horizontal = AlpacaTokens.Spacing.rowHorizontal,
                            vertical = 14.dp,
                        ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        color = palette.text,
                        fontSize = AlpacaTokens.Type.rowTitle,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = group.subtitle
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            color = palette.dim,
                            fontSize = AlpacaTokens.Type.rowSubtitle,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (group.trackCount > 0) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "${group.trackCount}",
                        color = palette.dim,
                        fontSize = AlpacaTokens.Type.rowSubtitle,
                        lineHeight = 18.sp,
                    )
                }
            }
            HorizontalDivider(
                color = palette.edge.copy(alpha = 0.45f),
                modifier = Modifier.padding(start = AlpacaTokens.Spacing.rowHorizontal),
            )
        }
    }
}

@Composable
private fun TracksListContent(
    bridge: MobileCoreBridge,
    itemCount: Int,
    epoch: Int,
    initialPage: List<TrackRowVm>,
    albumHeader: AlbumHeaderVm?,
    playingActive: Boolean,
    coverCache: CoverCache,
    palette: AlpacaPalette,
    bottomPadding: Dp,
    asking: Boolean,
    onPlayAll: () -> Unit,
    onEnqueueAll: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onEnqueueTrack: (Int) -> Unit,
) {
    val itemAt = rememberPagedItems(epoch, initialPage) { offset, limit -> bridge.tracksPage(offset, limit) }
    if (itemCount == 0 && albumHeader == null) {
        EmptyState(palette, asking = asking)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding + 16.dp),
    ) {
        if (albumHeader != null) {
            item(key = "album_header") {
                EditorialAlbumHeader(
                    header = albumHeader,
                    coverCache = coverCache,
                    palette = palette,
                    onPlayAll = onPlayAll,
                    onEnqueueAll = onEnqueueAll,
                )
            }
        }
        items(count = itemCount) { index ->
            val track = itemAt(index) ?: return@items
            TrackRow(
                track = track,
                showThumb = albumHeader == null,
                trackNumber = index + 1,
                playingActive = playingActive,
                coverCache = coverCache,
                palette = palette,
                onPlay = { onPlayTrack(index) },
                onEnqueue = { onEnqueueTrack(index) },
            )
        }
    }
}

@Composable
private fun EditorialAlbumHeader(
    header: AlbumHeaderVm,
    coverCache: CoverCache,
    palette: AlpacaPalette,
    onPlayAll: () -> Unit,
    onEnqueueAll: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = AlpacaTokens.Spacing.screenHorizontal,
                    vertical = 12.dp,
                ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverArt(
                location = header.coverLocation,
                tintSeed = header.title,
                cornerRadius = AlpacaTokens.Radius.albumCover,
                cache = coverCache,
                palette = palette,
                modifier = Modifier.size(AlpacaTokens.Spacing.albumHeaderCover),
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = header.title,
                    color = palette.text,
                    fontSize = AlpacaTokens.Type.albumHeaderTitle,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (header.subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = header.subtitle,
                        color = palette.dim,
                        fontSize = AlpacaTokens.Type.rowSubtitle,
                        lineHeight = 18.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                                .background(palette.accent)
                                .clickable(onClick = onPlayAll)
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        val s = LocalAlpacaStrings.current
                        Text(
                            text = s.libraryPlayButton,
                            color = palette.onAccent,
                            fontSize = AlpacaTokens.Type.chip,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                                .background(palette.control)
                                .clickable(onClick = onEnqueueAll)
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                    ) {
                        val s = LocalAlpacaStrings.current
                        Text(
                            text = s.libraryQueueButton,
                            color = palette.text,
                            fontSize = AlpacaTokens.Type.chip,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = palette.edge.copy(alpha = 0.6f))
    }
}

@Composable
private fun TrackRow(
    track: TrackRowVm,
    showThumb: Boolean,
    trackNumber: Int,
    playingActive: Boolean,
    coverCache: CoverCache,
    palette: AlpacaPalette,
    onPlay: () -> Unit,
    onEnqueue: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val rowBg = if (track.isPlaying) palette.playingTint else palette.window
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(AlpacaTokens.Spacing.trackRowHeight)
                .background(rowBg)
                .clickable(onClick = onPlay)
                .padding(horizontal = AlpacaTokens.Spacing.rowHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showThumb) {
            Box(contentAlignment = Alignment.Center) {
                CoverArt(
                    location = track.location,
                    tintSeed = track.title,
                    cornerRadius = AlpacaTokens.Radius.trackThumb,
                    cache = coverCache,
                    palette = palette,
                    modifier = Modifier.size(AlpacaTokens.Spacing.trackThumb),
                )
                if (track.isPlaying) {
                    Box(
                        modifier =
                            Modifier
                                .size(AlpacaTokens.Spacing.trackThumb)
                                .clip(RoundedCornerShape(AlpacaTokens.Radius.trackThumb))
                                .background(palette.window.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        EqualizerBars(active = playingActive, color = palette.accent)
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
        } else {
            Box(
                modifier = Modifier.width(28.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (track.isPlaying) {
                    EqualizerBars(active = playingActive, color = palette.accent)
                } else {
                    Text(
                        text = "$trackNumber",
                        color = palette.dim,
                        fontSize = AlpacaTokens.Type.rowSubtitle,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (track.isPlaying) palette.accent else palette.text,
                fontSize = AlpacaTokens.Type.rowTitle,
                lineHeight = 20.sp,
                fontWeight = if (track.isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (track.subtitle.isNotEmpty()) {
                Text(
                    text = track.subtitle,
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowSubtitle,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (track.duration.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = track.duration,
                color = palette.dim,
                fontSize = AlpacaTokens.Type.caption,
            )
        }

        Box {
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(AlpacaTokens.Radius.pill))
                        .clickable { menuOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "⋯",
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.subTitle,
                )
            }
            AlpacaMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                AlpacaMenuItem(
                    text = "Play",
                    onClick = {
                        menuOpen = false
                        onPlay()
                    },
                )
                AlpacaMenuItem(
                    text = "Enqueue",
                    onClick = {
                        menuOpen = false
                        onEnqueue()
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyState(
    palette: AlpacaPalette,
    asking: Boolean = false,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (asking) "Loading from sources…" else "No items found",
            color = palette.dim,
            fontSize = AlpacaTokens.Type.rowTitle,
        )
    }
}
