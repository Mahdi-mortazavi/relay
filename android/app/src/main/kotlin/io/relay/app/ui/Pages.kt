package io.relay.app.ui

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.IntOffset
import io.relay.app.R

/** Every page that can lie over the home screen (docs/design/2.14.md, "Settings"). */
enum class Page(@StringRes val title: Int, @StringRes val hint: Int? = null, @DrawableRes val icon: Int? = null) {
    SETTINGS(R.string.settings),
    CHECK(R.string.check_title, R.string.check_hint, R.drawable.ic_check_way),
    GENERAL(R.string.settings_general, R.string.settings_general_hint, R.drawable.ic_general),
    CONNECTION(R.string.settings_connection, R.string.settings_connection_hint, R.drawable.ic_connection),
    VPN(R.string.settings_vpn, R.string.settings_vpn_hint, R.drawable.ic_vpn),
    PRIVACY(R.string.settings_privacy, R.string.settings_privacy_hint, R.drawable.ic_privacy),
    LIMITS(R.string.settings_limits, R.string.settings_limits_hint, R.drawable.ic_limits),
    EXPERT(R.string.settings_expert, R.string.settings_expert_hint, R.drawable.ic_expert),
    HELP(R.string.settings_help, R.string.settings_help_hint, R.drawable.ic_help),
    DETAILS(R.string.monitor_toggle_show),
    SETUP(R.string.setup_title),
    WINDOWS(R.string.windows_title),
}

/** The pages that are open, the home screen under all of them. */
class Pages(open: List<Page> = emptyList()) {
    var stack by mutableStateOf(open)
        private set

    /** The page Back just left, until what opened it has the focus again. */
    var closed by mutableStateOf<Page?>(null)

    fun open(page: Page) {
        closed = null
        stack = stack.takeWhile { it != page } + page
    }

    fun back() {
        closed = stack.lastOrNull()
        stack = stack.dropLast(1)
    }

    fun home() {
        closed = null
        stack = emptyList()
    }

    companion object {
        val Kept = Saver<Pages, ArrayList<String>>(
            save = { pages -> ArrayList(pages.stack.map { it.name }) },
            restore = { names -> Pages(names.map(Page::valueOf)) },
        )
    }
}

@Composable
fun rememberPages(): Pages = rememberSaveable(saver = Pages.Kept) { Pages() }

/** Draws the page on top, or the home screen for null. Each keeps its scroll while it is open. */
@Composable
internal fun PageHost(pages: Pages, content: @Composable (Page?) -> Unit) {
    val kept = rememberSaveableStateHolder()
    val still = reducedMotion()
    BackHandler(enabled = pages.stack.isNotEmpty(), onBack = pages::back)
    LaunchedEffect(pages.stack) { (Page.entries - pages.stack.toSet()).forEach { kept.removeState(it.name) } }
    AnimatedContent(
        targetState = pages.stack,
        contentKey = { it.lastOrNull() },
        transitionSpec = {
            if (still) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                // Out the way it came in. Start and End are mirrored in Persian by Compose.
                val to = if (targetState.size > initialState.size) SlideDirection.Start else SlideDirection.End
                // The Standard spring's stiffness, and no bounce: an overshoot of a whole page shows its edge.
                val slide = spring<IntOffset>(Spring.DampingRatioNoBouncy, 380f)
                slideIntoContainer(to, slide) togetherWith slideOutOfContainer(to, slide)
            }
        },
        label = "page",
    ) { stack ->
        val page = stack.lastOrNull()
        kept.SaveableStateProvider(page?.name ?: "home") { content(page) }
    }
}

/**
 * Gives the focus back to what opened [page] when Back leaves it. Only for a keyboard or a
 * screen reader: anyone else would see a row light up for no reason.
 */
@Composable
internal fun Modifier.opens(pages: Pages, page: Page): Modifier {
    val context = LocalContext.current
    val reader = remember(context) {
        context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    }
    val wanted = reader || LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focus = remember { FocusRequester() }
    if (wanted && pages.closed == page) {
        LaunchedEffect(Unit) {
            runCatching { focus.requestFocus() }
            pages.closed = null
        }
    }
    // A clickable does not take the focus in touch mode, which is the mode TalkBack is in.
    return focusRequester(focus).focusProperties { if (reader) canFocus = true }
}
