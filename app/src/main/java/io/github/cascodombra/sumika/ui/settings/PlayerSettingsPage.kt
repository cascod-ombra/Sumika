package io.github.cascodombra.sumika.ui.settings

import io.github.cascodombra.sumika.designsystem.components.SwitchRow
import io.github.cascodombra.sumika.designsystem.components.ChoiceValueRow
import io.github.cascodombra.sumika.designsystem.components.CardGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.cascodombra.sumika.R
import io.github.cascodombra.sumika.anime.PlayerSettings
import io.github.cascodombra.sumika.anime.upscale.UpscaleLevel
import io.github.cascodombra.sumika.ui.anime.upscaleName

/** Video player options: gestures, skipping openings, autoplay, when an episode counts as watched. */
@Composable
fun PlayerSettingsPage() {
    val c = LocalContext.current
    var seek by remember { mutableIntStateOf(PlayerSettings.seekSeconds(c)) }
    var intro by remember { mutableIntStateOf(PlayerSettings.introSeconds(c)) }
    var autoplay by remember { mutableStateOf(PlayerSettings.autoplayNext(c)) }
    var seen by remember { mutableIntStateOf(PlayerSettings.seenPercent(c)) }
    var hide by remember { mutableIntStateOf(PlayerSettings.hideAfterMs(c)) }
    var swap by remember { mutableStateOf(PlayerSettings.swapGestures(c)) }
    var hold by remember { mutableStateOf(PlayerSettings.holdSpeed(c)) }
    var skipButtons by remember { mutableStateOf(PlayerSettings.skipButtons(c)) }
    var autoSkip by remember { mutableStateOf(PlayerSettings.autoSkip(c)) }
    var aniSkip by remember { mutableStateOf(PlayerSettings.aniSkip(c)) }
    var brightness by remember { mutableStateOf(PlayerSettings.rememberBrightness(c)) }
    var upscale by remember { mutableStateOf(PlayerSettings.upscale(c)) }
    var meteredQuality by remember { mutableStateOf(PlayerSettings.meteredQuality(c)) }

    CardGroup(stringResource(R.string.pset_group_playback)) {
        SwitchRow(stringResource(R.string.pset_autoplay), stringResource(R.string.pset_autoplay_hint), autoplay) {
            autoplay = it; PlayerSettings.setAutoplayNext(c, it)
        }
        ChoiceValueRow(stringResource(R.string.pset_seen), stringResource(R.string.pset_seen_hint), listOf(70, 80, 85, 90, 95), seen, { "$it %" }) {
            seen = it; PlayerSettings.setSeenPercent(c, it)
        }
        ChoiceValueRow(stringResource(R.string.pset_hide), null, listOf(2_000, 3_000, 4_000, 6_000, 10_000), hide, { stringResource(R.string.pset_seconds_short, it / 1000) }) {
            hide = it; PlayerSettings.setHideAfterMs(c, it)
        }
    }

    CardGroup(stringResource(R.string.pset_group_picture)) {
        ChoiceValueRow(stringResource(R.string.player_upscale), stringResource(R.string.pset_upscale_hint), UpscaleLevel.entries, upscale, { stringResource(upscaleName(it)) }) {
            upscale = it; PlayerSettings.setUpscale(c, it)
        }
    }

    CardGroup(stringResource(R.string.pset_group_data)) {
        ChoiceValueRow(
            stringResource(R.string.pset_metered_quality),
            stringResource(R.string.pset_metered_quality_hint),
            listOf("best", "1080", "720", "480", "360"),
            meteredQuality,
            { q -> if (q == "best") stringResource(R.string.pset_metered_quality_off) else "${q}p" },
        ) {
            meteredQuality = it; PlayerSettings.setMeteredQuality(c, it)
        }
    }

    CardGroup(stringResource(R.string.pset_group_gestures)) {
        ChoiceValueRow(stringResource(R.string.pset_seek), stringResource(R.string.pset_seek_hint), listOf(5, 10, 15, 30), seek, { stringResource(R.string.pset_seconds_short, it) }) {
            seek = it; PlayerSettings.setSeekSeconds(c, it)
        }
        SwitchRow(stringResource(R.string.pset_hold), stringResource(R.string.pset_hold_hint), hold) {
            hold = it; PlayerSettings.setHoldSpeed(c, it)
        }
        SwitchRow(stringResource(R.string.pset_swap), stringResource(R.string.pset_swap_hint), swap) {
            swap = it; PlayerSettings.setSwapGestures(c, it)
        }
        SwitchRow(stringResource(R.string.pset_brightness), stringResource(R.string.pset_brightness_hint), brightness) {
            brightness = it; PlayerSettings.setRememberBrightness(c, it)
        }
    }

    CardGroup(stringResource(R.string.pset_group_skip)) {
        SwitchRow(stringResource(R.string.pset_skip_buttons), stringResource(R.string.pset_skip_buttons_hint), skipButtons) {
            skipButtons = it; PlayerSettings.setSkipButtons(c, it)
        }
        SwitchRow(stringResource(R.string.pset_auto_skip), stringResource(R.string.pset_auto_skip_hint), autoSkip) {
            autoSkip = it; PlayerSettings.setAutoSkip(c, it)
        }
        SwitchRow(stringResource(R.string.pset_aniskip), stringResource(R.string.pset_aniskip_hint), aniSkip) {
            aniSkip = it; PlayerSettings.setAniSkip(c, it)
        }
        ChoiceValueRow(stringResource(R.string.pset_intro), stringResource(R.string.pset_intro_hint), listOf(60, 75, 85, 90, 120), intro, { stringResource(R.string.pset_seconds_short, it) }) {
            intro = it; PlayerSettings.setIntroSeconds(c, it)
        }
    }
}
