package io.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.ui.theme.LocalColors
import java.util.Locale

/**
 * What a step can be in. [Offer] means the platform will do the asking for us;
 * [Instruct] means it will not, and the honest thing is to say where the button
 * is rather than show one that does nothing.
 */
enum class StepAction { Offer, Instruct, Done }

data class OnboardingStep(
    val title: String,
    val body: String,
    val action: StepAction,
    val actionLabel: String,
    val onAction: () -> Unit,
    /**
     * Whether sharing depends on it (notifications, battery) rather than it
     * being a shortcut (tile, widget, long-press). Shown in two groups, because
     * five steps of equal weight hid which two mattered (docs/ux-audit.md P-36).
     */
    val essential: Boolean = false,
)

/**
 * The first launch.
 *
 * Relay's whole value is being *there* when a laptop has no internet — which
 * means the setup that matters is not "how do I share" but "where will this be
 * when I need it". So this screen is a checklist of exactly that, and every
 * item that Android will let an app request is a button rather than a
 * paragraph telling someone to go and find a setting.
 *
 * Shown once. Skippable from the first frame: someone who knows what they are
 * doing should never have to read it, and everything here is reachable from
 * Settings afterwards.
 */
@Composable
fun OnboardingScreen(
    steps: List<OnboardingStep>,
    onDone: () -> Unit,
) {
    // The steps scroll; the button does not.
    //
    // It was inside the scroller, and on a short screen it sat below the fold —
    // caught on an emulator, where the first-run check could not find it. A
    // primary action that has to be scrolled to is a primary action some people
    // never reach, and "some people" on a first-run screen means they never get
    // past it.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(8.dp))
            // Skippable from the first frame, as this screen always promised: everything on it is
            // reachable later, and whoever knows what they are doing should not have to read it.
            QuietAction(stringResource(R.string.onboarding_skip), Modifier.align(Alignment.End).offset(x = Edge), onClick = onDone)
            Headline(stringResource(R.string.onboarding_title), Modifier.semantics { heading() })
            Lede(stringResource(R.string.onboarding_body))
            Spacer(Modifier.height(24.dp))
            OnboardingSteps(steps)

            Spacer(Modifier.height(16.dp))
        }

        PrimaryButton(
            stringResource(R.string.onboarding_done),
            Modifier.padding(top = 12.dp, bottom = 24.dp).fillMaxWidth().heightIn(min = 56.dp),
            onClick = onDone,
        )
    }
}

/** The steps themselves, which Settings shows again later. */
@Composable
internal fun OnboardingSteps(steps: List<OnboardingStep>, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    Column(modifier) {
        val (needed, optional) = steps.partition { it.essential }
        var number = 0
        for ((label, group) in listOf(
            R.string.onboarding_section_needed to needed,
            R.string.onboarding_section_optional to optional,
        )) {
            if (group.isEmpty()) continue
            Text(
                stringResource(label),
                Modifier.padding(top = if (number == 0) 0.dp else 24.dp).semantics { heading() },
                colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            group.forEachIndexed { i, step ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
                StepRow(++number, step)
            }
        }
    }
}

@Composable
private fun StepRow(number: Int, step: OnboardingStep) {
    val colors = LocalColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
        // The number, not a tick: these are things to do. A row that is already done has the tick.
        Box(Modifier.widthIn(min = 32.dp)) {
            if (step.action == StepAction.Done) {
                // The title says "Done" to a screen reader; drawn, because the Persian font has no tick.
                Icon(painterResource(R.drawable.ic_check), null, tint = colors.ink)
            } else {
                Text(
                    // A count in prose, so it follows the reader's digits.
                    String.format(Locale.getDefault(), "%d", number),
                    color = colors.muted,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            val done = stringResource(R.string.onboarding_done)
            Text(
                step.title,
                Modifier.semantics { if (step.action == StepAction.Done) stateDescription = done },
                colors.ink,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(step.body, color = colors.ink2, style = MaterialTheme.typography.bodySmall)
            when (step.action) {
                // Something to press: the platform will do the asking.
                StepAction.Offer -> SubtleButton(step.actionLabel, Modifier.padding(top = 12.dp), onClick = step.onAction)
                // Where the control is, when the platform will not ask for us. Text and not a
                // button: pressing it could only say the same sentence again.
                StepAction.Instruct ->
                    Text(step.actionLabel, Modifier.padding(top = 8.dp), colors.ink, style = MaterialTheme.typography.bodySmall)
                StepAction.Done -> Unit
            }
        }
    }
}
