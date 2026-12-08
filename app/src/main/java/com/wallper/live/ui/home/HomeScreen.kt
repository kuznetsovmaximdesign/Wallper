package com.wallper.live.ui.home

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.wallper.live.R
import com.wallper.live.WallperApplication
import com.wallper.live.core.Clip
import com.wallper.live.core.Footage
import com.wallper.live.core.FootageCategory
import com.wallper.live.core.WallpaperRole
import com.wallper.live.core.WallpaperRoles
import com.wallper.live.core.formatDuration
import com.wallper.live.data.catalog.CatalogState
import com.wallper.live.media.ClipSource
import com.wallper.live.playback.LoopSpec
import com.wallper.live.ui.HomeTab
import com.wallper.live.ui.MainUiState
import com.wallper.live.ui.components.GlassTokens
import com.wallper.live.ui.components.InlineVideo
import com.wallper.live.ui.components.LayerBackdrop
import com.wallper.live.ui.components.TestTags
import com.wallper.live.ui.components.backdropGlass
import com.wallper.live.ui.components.backdropSource
import com.wallper.live.ui.components.pressScale
import com.wallper.live.ui.components.rememberLayerBackdrop
import com.wallper.live.ui.components.shimmer
import com.wallper.live.work.ExportJob
import java.io.File
import kotlinx.coroutines.delay

/**
 * Video-first gallery: a hero card, a grid of portrait cards and a floating toolbar.
 * The cards nearest to the centre of the viewport play in place: the hero streams the
 * real video, grid cards play short seamless loops cut on the device (light enough to
 * run several at once). Cards further away show a sharp still.
 */
@Composable
fun HomeScreen(
    state: MainUiState,
    onTab: (HomeTab) -> Unit,
    onCategory: (FootageCategory?) -> Unit,
    onRetry: () -> Unit,
    onFootage: (Footage) -> Unit,
    onClip: (Clip) -> Unit,
    onImport: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onCancelExport: (java.util.UUID) -> Unit = {},
    selectedId: String? = null,
    /** Off while the side-by-side viewer is playing, so only one decoder runs. */
    autoplay: Boolean = true,
) {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val gridState = rememberLazyGridState()
    val mediaIds = remember(state.tab, state.visibleFootage, state.clips) {
        if (state.tab == HomeTab.Apple) {
            state.visibleFootage.mapTo(HashSet()) { it.id }
        } else {
            state.clips.mapTo(HashSet()) { it.id }
        }
    }
    val centered by remember(gridState, mediaIds) { derivedStateOf { centeredItems(gridState, mediaIds, MAX_LIVE_CARDS) } }
    // Live previews follow the scroll only once it settles: starting and stopping
    // decoders while the grid moves is what makes scrolling stutter. Cards already
    // playing keep playing while they stay on screen.
    var live by remember(mediaIds) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(centered, gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) return@LaunchedEffect
        delay(LIVE_SETTLE_MS)
        live = centered
    }
    val playing = if (autoplay) live else emptySet()

    // Start from the top whenever the content set changes.
    LaunchedEffect(state.tab, state.category) { gridState.scrollToItem(0) }

    val backdrop = rememberLayerBackdrop()
    Box(modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = 160.dp),
            modifier = Modifier.fillMaxSize().backdropSource(backdrop).testTag(TestTags.GRID),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = insets.calculateTopPadding() + 8.dp,
                bottom = insets.calculateBottomPadding() + 112.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            fullWidth("header") { Header(state.tab, onSettings) }
            when (state.tab) {
                HomeTab.Apple -> appleTab(state, onCategory, onRetry, onFootage, selectedId, playing)
                HomeTab.Mine -> mineTab(state, onClip, onImport, { onTab(HomeTab.Apple) }, onCancelExport, selectedId, playing)
            }
        }

        // A light fade behind the navigation bar; the toolbar itself is glass, so the
        // cards stay visible (blurred) as they scroll under it.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(insets.calculateBottomPadding() + 56.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = 0.75f)),
                    ),
                ),
        )
        BottomToolbar(
            tab = state.tab,
            onTab = onTab,
            onImport = onImport,
            backdrop = backdrop,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
        )
    }
}

/** Keys of the (at most [count]) visible media cards closest to the viewport centre. */
private fun centeredItems(grid: LazyGridState, ids: Set<String>, count: Int): Set<String> {
    val info = grid.layoutInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo
        .filter { it.key in ids }
        .sortedBy { kotlin.math.abs(it.offset.y + it.size.height / 2 - center) }
        .take(count)
        .mapNotNullTo(HashSet()) { it.key as? String }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun Header(tab: HomeTab, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(if (tab == HomeTab.Apple) R.string.home_title_gallery else R.string.tab_mine),
            style = MaterialTheme.typography.displaySmall,
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(
            onClick = onSettings,
            shapes = IconButtonDefaults.shapes(),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.size(48.dp).testTag(TestTags.SETTINGS),
        ) {
            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.action_settings))
        }
    }
}

private fun LazyGridScope.appleTab(
    state: MainUiState,
    onCategory: (FootageCategory?) -> Unit,
    onRetry: () -> Unit,
    onFootage: (Footage) -> Unit,
    selectedId: String?,
    playing: Set<String>,
) {
    val catalog = state.catalog
    if (catalog is CatalogState.Ready) {
        fullWidth("categories") { Categories(state.categories, state.category, onCategory) }
    } else {
        fullWidth("categories-skeleton") { CategoriesSkeleton() }
    }
    when (catalog) {
        CatalogState.Loading -> {
            fullWidth("hero-skeleton") { Box(Modifier.aspectRatio(HERO_RATIO).clip(HeroShape).shimmer()) }
            items(6, key = { "skeleton-$it" }) { Box(Modifier.aspectRatio(CARD_RATIO).clip(CardShape).shimmer()) }
        }
        CatalogState.Error -> fullWidth("error") {
            if (state.online) {
                StatusBlock(
                    icon = Icons.Filled.Warning,
                    title = stringResource(R.string.catalog_error_title),
                    body = stringResource(R.string.catalog_error),
                    action = stringResource(R.string.action_retry),
                    actionIcon = Icons.Filled.Refresh,
                    onAction = onRetry,
                    tag = TestTags.CATALOG_ERROR,
                )
            } else {
                // Comes back by itself with the network (see AppContainer.network).
                StatusBlock(
                    icon = Icons.Filled.Info,
                    title = stringResource(R.string.catalog_offline_title),
                    body = stringResource(R.string.catalog_offline_body),
                    action = stringResource(R.string.action_retry),
                    actionIcon = Icons.Filled.Refresh,
                    onAction = onRetry,
                    tag = TestTags.CATALOG_OFFLINE,
                )
            }
        }
        is CatalogState.Ready -> {
            if (!state.online) fullWidth("offline") { OfflineBanner() }
            val all = state.visibleFootage
            val hero = all.firstOrNull()
            if (hero == null) {
                fullWidth("category-empty") {
                    StatusBlock(
                        icon = Icons.Filled.Info,
                        title = stringResource(R.string.category_empty),
                        body = null,
                        action = stringResource(R.string.action_show_all),
                        onAction = { onCategory(null) },
                    )
                }
                return
            }
            item(key = hero.id, span = { GridItemSpan(maxLineSpan) }) {
                FootageCard(hero, state, hero.id == selectedId, hero.id in playing, hero = true) {
                    onFootage(hero)
                }
            }
            items(all.drop(1), key = { it.id }) { footage ->
                FootageCard(footage, state, footage.id == selectedId, footage.id in playing) {
                    onFootage(footage)
                }
            }
        }
    }
}

private fun LazyGridScope.mineTab(
    state: MainUiState,
    onClip: (Clip) -> Unit,
    onImport: () -> Unit,
    onBrowse: () -> Unit,
    onCancelExport: (java.util.UUID) -> Unit,
    selectedId: String?,
    playing: Set<String>,
) {
    // Right after a cold start the library is still being read: not "empty" yet.
    if (!state.libraryLoaded) {
        items(4, key = { "mine-skeleton-$it" }) { Box(Modifier.aspectRatio(CARD_RATIO).clip(CardShape).shimmer()) }
        return
    }
    // Wallpapers being prepared stand in the grid where they will appear.
    items(state.runningExports, key = { "job-${it.id}" }) { job ->
        PreparingCard(job, onCancel = { onCancelExport(job.id) })
    }
    items(state.clips, key = { it.id }) { clip ->
        ClipCard(clip, state.rolesOf(clip), clip.id == selectedId, clip.id in playing) { onClip(clip) }
    }
    if (state.clips.isEmpty() && state.runningExports.isEmpty()) {
        fullWidth("empty") { LibraryEmpty(onBrowse, onImport) }
    }
}

private fun labelOf(category: FootageCategory): Int = when (category) {
    FootageCategory.Mountains -> R.string.category_mountains
    FootageCategory.Forests -> R.string.category_forests
    FootageCategory.Coasts -> R.string.category_coasts
    FootageCategory.Deserts -> R.string.category_deserts
    FootageCategory.Meadows -> R.string.category_meadows
    FootageCategory.Ice -> R.string.category_ice
    FootageCategory.Landscapes -> R.string.category_landscapes
    FootageCategory.Cities -> R.string.category_cities
    FootageCategory.Underwater -> R.string.category_underwater
    FootageCategory.Space -> R.string.category_space
    FootageCategory.Night -> R.string.category_night
    FootageCategory.Abstract -> R.string.category_abstract
}

/** Expressive toggle buttons: the selected one fills and morphs from a pill to a rounded square. */
@Composable
private fun Categories(available: List<FootageCategory>, selected: FootageCategory?, onCategory: (FootageCategory?) -> Unit) {
    // Only topics that have scenes get a button.
    val options = listOf<FootageCategory?>(null) + available
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 6.dp)) {
        items(options, key = { it?.name ?: "All" }) { category ->
            ToggleButton(
                checked = selected == category,
                onCheckedChange = { onCategory(category) },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.testTag(TestTags.category(category?.name ?: "All")),
            ) {
                Text(
                    stringResource(category?.let(::labelOf) ?: R.string.category_all),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun FootageCard(
    footage: Footage,
    state: MainUiState,
    selected: Boolean,
    playing: Boolean,
    hero: Boolean = false,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as WallperApplication).container }
    val covers = container.covers
    val motion = container.motionThumbs
    // Only sharp pictures cut from the 4K master are shown. Apple's own stills are tiny
    // (356 px), so until a sharp one exists the card shows its placeholder instead.
    var cover by remember(footage.id) {
        mutableStateOf<Any?>(
            if (hero) {
                covers.cached(footage) ?: motion.poster(footage.id)
            } else {
                motion.poster(footage.id) ?: covers.cached(footage)
            },
        )
    }
    var loop by remember(footage.id) { mutableStateOf(if (hero) null else motion.cached(footage.id)) }
    LaunchedEffect(footage.id) {
        // The full-width card wants the big frame even when a small poster exists.
        if (if (hero) covers.cached(footage) != null else cover != null) return@LaunchedEffect
        // Cards merely scrolled past are not worth decoding a 4K frame for.
        if (!hero) delay(COVER_SETTLE_MS)
        // A frame of the 4K master (up to 2560 px); a live loop may replace it later.
        covers.cover(footage)?.let { if (cover == null || hero) cover = it }
    }
    // Live loops are cut only for cards the person stopped on, not for every card the
    // grid scrolls past (cutting decodes video too).
    LaunchedEffect(footage.id, playing) {
        if (!playing) return@LaunchedEffect
        if (hero) {
            // Its live loop is not shown here, but lets the viewer move the instant it opens.
            motion.get(footage.id, footage.previewUrl ?: footage.masterUrl)
        } else if (loop == null) {
            val made = motion.get(footage.id, footage.previewUrl ?: footage.masterUrl)
            if (made != null) {
                motion.poster(footage.id)?.let { cover = it }
                loop = made
            } else if (cover == null) {
                covers.cover(footage)?.let { cover = it }
            }
        }
    }
    // Cards in view learn their video's length now, so the viewer starts playing at once.
    LaunchedEffect(footage.id, playing) {
        if (playing) container.probe.durationMs(ClipSource.of(footage.previewUrl ?: footage.masterUrl))
    }
    val video = when {
        !playing -> null
        hero -> footage.inlineSpec()
        else -> loop?.let { LoopSpec(Uri.fromFile(it), loopMs = 0, fadeMs = 0) }
    }
    MediaCard(
        tag = TestTags.card(footage.id),
        cover = cover,
        video = video,
        title = footage.title,
        caption = footage.collection?.takeIf { it != footage.title },
        selected = selected,
        hero = hero,
        onClick = onClick,
        badge = { state.runningExport(footage.id)?.let { ProgressBadge(it.progress) } },
    )
}

@Composable
private fun ClipCard(
    clip: Clip,
    roles: Set<WallpaperRole>,
    selected: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as WallperApplication).container }
    val library = container.library
    val motion = container.motionThumbs
    // The clip itself is 4K: a light loop cut from it lets several cards play at once.
    val motionId = "clip-${clip.id}"
    var loop by remember(clip.id) { mutableStateOf(motion.cached(motionId)) }
    LaunchedEffect(clip.id, playing) {
        if (playing && loop == null) loop = motion.get(motionId, Uri.fromFile(library.fileOf(clip)).toString())
    }
    MediaCard(
        tag = TestTags.card(clip.id),
        cover = library.coverOf(clip),
        video = if (playing) loop?.let { LoopSpec(Uri.fromFile(it), loopMs = 0, fadeMs = 0) } else null,
        title = clip.title,
        caption = (if (clip.isUhd) "4K · " else "") + formatDuration(clip.loopMs),
        selected = selected,
        hero = false,
        onClick = onClick,
        badge = {
            when {
                roles.size == 2 || (roles.isNotEmpty() && !WallpaperRoles.separateLockSupported) ->
                    StatusBadge(R.string.badge_active)
                WallpaperRole.Home in roles -> StatusBadge(R.string.badge_home)
                WallpaperRole.Lock in roles -> StatusBadge(R.string.badge_lock)
                else -> Unit
            }
        },
    )
}

@Composable
private fun MediaCard(
    tag: String,
    cover: Any?,
    video: LoopSpec?,
    title: String,
    caption: String?,
    selected: Boolean,
    hero: Boolean,
    onClick: () -> Unit,
    badge: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = if (hero) HeroShape else CardShape
    Box(
        Modifier
            .pressScale(interaction, pressed = 0.97f)
            .aspectRatio(if (hero) HERO_RATIO else CARD_RATIO)
            .clip(shape)
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            // One clear label for TalkBack, even when the title text is scrolled out of view.
            .semantics { contentDescription = listOfNotNull(title, caption).joinToString(", ") }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .testTag(tag),
    ) {
        // Placeholder only until there is a picture: an endless sweep under a playing
        // card would keep every card redrawing for nothing.
        if (cover == null) Box(Modifier.fillMaxSize().shimmer()) else Box(Modifier.fillMaxSize().background(CardPlaceholder))
        if (cover != null) {
            AsyncImage(
                model = cover,
                contentDescription = null, // the card itself is labelled
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (video != null) InlineVideo(video)
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (hero) 160.dp else 104.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(if (hero) 20.dp else 14.dp)) {
            if (caption != null) {
                Text(caption.uppercase(), style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.75f))
            }
            Text(
                title,
                style = if (hero) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) { badge() }
    }
}

/**
 * Material 3 Expressive floating toolbar (the two tabs) next to a FAB for importing a
 * video. The toolbar is Liquid Glass: the gallery shows through it, blurred and vibrant.
 */
@Composable
private fun BottomToolbar(
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    onImport: () -> Unit,
    backdrop: LayerBackdrop,
    modifier: Modifier,
) {
    val background = MaterialTheme.colorScheme.background
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ToolbarFabGap),
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = Color.Transparent,
                toolbarContentColor = Color.White,
            ),
            modifier = Modifier
                .backdropGlass(
                    backdrop = backdrop,
                    base = background,
                    tint = ToolbarGlass.copy(alpha = 0.42f),
                    fallback = ToolbarGlass,
                )
                .border(1.dp, GlassTokens.rim, CircleShape),
        ) {
            ToolbarTab(stringResource(R.string.tab_gallery), tab == HomeTab.Apple, TestTags.TAB_GALLERY) { onTab(HomeTab.Apple) }
            ToolbarTab(stringResource(R.string.tab_mine), tab == HomeTab.Mine, TestTags.TAB_MINE) { onTab(HomeTab.Mine) }
        }
        FloatingToolbarDefaults.VibrantFloatingActionButton(
            onClick = onImport,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            // The toolbar FAB fills whatever it is given (its own toolbar layout sizes it):
            // standalone it needs the expanded toolbar's FAB size, or it swallows the screen.
            modifier = Modifier.size(ToolbarFabSize).testTag(TestTags.IMPORT),
        ) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.action_import))
        }
    }
}

private val ToolbarGlass = Color(0xFF17171E)
private val ToolbarFabGap = 8.dp
private val ToolbarFabSize = 56.dp

@Composable
private fun ToolbarTab(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    ToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        colors = ToggleButtonDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            checkedContainerColor = Color.White,
            checkedContentColor = Color.Black,
        ),
        elevation = null,
        modifier = Modifier.testTag(tag),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
    }
}

/** Icon, message and one clear way forward: the error, offline and empty states. */
@Composable
private fun StatusBlock(
    icon: ImageVector,
    title: String,
    body: String?,
    action: String,
    onAction: () -> Unit,
    actionIcon: ImageVector? = null,
    tag: String? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 40.dp, bottom = 24.dp, start = 8.dp, end = 8.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (body != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        FilledTonalButton(
            onClick = onAction,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            if (actionIcon != null) {
                Icon(actionIcon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            }
            Text(action, maxLines = 1, softWrap = false)
        }
    }
}

/** The library has nothing yet: two equal ways to fill it. */
@Composable
private fun LibraryEmpty(onBrowse: () -> Unit, onImport: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 24.dp).testTag(TestTags.LIBRARY_EMPTY),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Three empty frames hint at what will fill this space.
        Box(Modifier.size(width = 156.dp, height = 124.dp), contentAlignment = Alignment.Center) {
            listOf(-8f, 8f, 0f).forEach { tilt ->
                Box(
                    Modifier
                        .size(width = 64.dp, height = 112.dp)
                        .graphicsLayer {
                            rotationZ = tilt
                            // Fanned out like cards in a hand, the middle one on top and raised.
                            translationX = (tilt * 5).dp.toPx()
                            translationY = if (tilt == 0f) -6.dp.toPx() else 0f
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp)),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onBrowse, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.action_browse), maxLines = 1, softWrap = false)
            }
            FilledTonalButton(onClick = onImport, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.action_import_short), maxLines = 1, softWrap = false)
            }
        }
    }
}

/** A quiet pill above the grid while there is no network. */
@Composable
private fun OfflineBanner() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(TestTags.OFFLINE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.tertiary, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(R.string.offline_banner),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
        )
    }
}

/** Topic buttons while the catalog loads: same height, so nothing jumps when they arrive. */
@Composable
private fun CategoriesSkeleton() {
    Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(56.dp, 72.dp, 88.dp, 64.dp).forEach { width ->
            Box(Modifier.size(width = width, height = 40.dp).clip(RoundedCornerShape(50)).shimmer())
        }
    }
}

/** A wallpaper being cut: where it will appear, with its progress and a way to stop it. */
@Composable
private fun PreparingCard(job: ExportJob, onCancel: () -> Unit) {
    val percent = (job.progress * 100).toInt().coerceIn(0, 100)
    Box(
        Modifier
            .aspectRatio(CARD_RATIO)
            .clip(CardShape)
            .shimmer()
            .semantics { contentDescription = listOfNotNull(job.title, "$percent%").joinToString(", ") }
            .testTag(TestTags.preparing(job.id.toString())),
    ) {
        Box(Modifier.align(Alignment.Center)) { ProgressBadge(job.progress, size = 56.dp) }
        IconButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(48.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel_export), tint = Color.White)
        }
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            Text(
                stringResource(R.string.export_preparing, percent).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.75f),
                maxLines = 1,
            )
            if (job.title != null) {
                Text(
                    job.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(label: Int) {
    Row(
        Modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(Color(0xFF5BE38A), CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ProgressBadge(progress: Float, size: androidx.compose.ui.unit.Dp = 40.dp) {
    // Progress glides between the worker's reports instead of jumping.
    val shown by androidx.compose.animation.core.animateFloatAsState(progress.coerceIn(0.02f, 1f), label = "progress")
    Box(Modifier.size(size).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
        CircularWavyProgressIndicator(
            progress = { shown },
            modifier = Modifier.size(size * 0.75f),
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.2f),
        )
    }
}

private const val CARD_RATIO = 9f / 16f
private val CardPlaceholder = Color(0xFF15151B)
private const val MAX_LIVE_CARDS = 4
private const val LIVE_SETTLE_MS = 250L
/** A card that stays this long on screen gets a sharp cover cut from the 4K master. */
private const val COVER_SETTLE_MS = 400L
private const val HERO_RATIO = 4f / 5f
private const val PREVIEW_START_MS = 30_000L
private const val PREVIEW_LENGTH_MS = 20_000L

/**
 * What a card plays in place: Apple's light stream when there is one, otherwise the
 * 4K 240 fps master through the layer-dropping decoder, capped at 30 fps for a card.
 */
private fun Footage.inlineSpec(): LoopSpec {
    val light = previewUrl
    return LoopSpec(
        uri = Uri.parse(light ?: masterUrl),
        loopMs = PREVIEW_LENGTH_MS,
        fadeMs = 0,
        clipStartMs = PREVIEW_START_MS,
        clipEndMs = PREVIEW_START_MS + PREVIEW_LENGTH_MS,
        highFrameRate = light == null && highFrameRate,
        maxFps = 30.0,
    )
}
private val CardShape = RoundedCornerShape(24.dp)
private val HeroShape = RoundedCornerShape(32.dp)
