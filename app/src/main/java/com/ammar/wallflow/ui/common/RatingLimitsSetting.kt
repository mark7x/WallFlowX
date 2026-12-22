package com.ammar.wallflow.ui.common

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ammar.wallflow.R
import com.ammar.wallflow.data.rating.DEFAULT_LIMITS
import com.ammar.wallflow.data.rating.wallpaperRatingStore
import kotlinx.coroutines.launch

/** Sets how many sets a favorite of each star rating survives. Used in Settings > Downloads. */
@Composable
fun RatingLimitsSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = remember { wallpaperRatingStore(context) }
    val scope = rememberCoroutineScope()
    var limits by remember { mutableStateOf(DEFAULT_LIMITS) }
    LaunchedEffect(Unit) {
        limits = store.limits()
    }
    Column(modifier = modifier) {
        PickSliders()
        Text(
            text = stringResource(R.string.rating_limits_title),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = stringResource(R.string.rating_help),
            style = MaterialTheme.typography.bodySmall,
        )
        listOf(1, 2, 3, 4).forEach { stars ->
            Column(modifier = Modifier.padding(vertical = 2.dp)) {
                Text(
                    text = stringResource(R.string.remove_after_label, stars),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(1, 2, 3, 5, 10).forEach { sets ->
                        FilterChip(
                            selected = limits[stars] == sets,
                            onClick = {
                                scope.launch {
                                    store.setLimit(stars, sets)
                                    limits = store.limits()
                                }
                            },
                            label = { Text(text = sets.toString()) },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Sliders for how auto wallpaper picks favorites: one weight per rating (0 = never, 10 = most
 * often), and how often offline copies come up against online favorites.
 */
@Composable
private fun PickSliders() {
    val context = LocalContext.current
    val ps = com.ammar.wallflow.data.rating.PickSettings
    var weights by remember { mutableStateOf(ps.weights(context)) }
    var share by remember { mutableStateOf(ps.offlineShare(context)) }
    Column(modifier = Modifier.padding(bottom = 8.dp)) {
        Text(text = stringResource(R.string.pick_weights_title), style = MaterialTheme.typography.bodyMedium)
        Text(text = stringResource(R.string.pick_weights_help), style = MaterialTheme.typography.bodySmall)
        (com.ammar.wallflow.data.rating.MAX_STARS downTo 0).forEach { stars ->
            val label = if (stars == 0) stringResource(R.string.unrated) else "★".repeat(stars)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(72.dp),
                )
                androidx.compose.material3.Slider(
                    value = weights[stars].toFloat(),
                    onValueChange = { v ->
                        weights = weights.toMutableList().also { it[stars] = v.toInt() }
                    },
                    onValueChangeFinished = { ps.setWeight(context, stars, weights[stars]) },
                    valueRange = 0f..ps.MAX_WEIGHT.toFloat(),
                    steps = ps.MAX_WEIGHT - 1,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (weights[stars] == 0) "never" else "×${weights[stars]}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(48.dp).padding(start = 8.dp),
                )
            }
        }
        androidx.compose.material3.TextButton(onClick = {
            ps.resetWeights(context)
            weights = ps.weights(context)
        }) { Text(text = stringResource(R.string.pick_weights_reset)) }

        Text(text = stringResource(R.string.pick_share_title), style = MaterialTheme.typography.bodyMedium)
        Text(text = stringResource(R.string.pick_share_help), style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(
                checked = share == ps.MIX_BY_WEIGHT,
                onCheckedChange = { mix ->
                    share = if (mix) ps.MIX_BY_WEIGHT else 50
                    ps.setOfflineShare(context, share)
                },
            )
            Text(text = stringResource(R.string.pick_share_mix), style = MaterialTheme.typography.bodySmall)
        }
        if (share != ps.MIX_BY_WEIGHT) {
            androidx.compose.material3.Slider(
                value = share.toFloat(),
                onValueChange = { share = (it / 5).toInt() * 5 },
                onValueChangeFinished = { ps.setOfflineShare(context, share) },
                valueRange = 0f..100f,
                steps = 19,
            )
            Text(
                text = stringResource(R.string.pick_share_value, share, 100 - share),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
