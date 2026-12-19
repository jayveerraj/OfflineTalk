package com.jayveerraj.walkietalkie.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jayveerraj.walkietalkie.Group
import com.jayveerraj.walkietalkie.R
import com.jayveerraj.walkietalkie.WalkieTalkie
import com.jayveerraj.walkietalkie.map.OfflineMaps
import com.jayveerraj.walkietalkie.people.Fix
import com.jayveerraj.walkietalkie.people.Person
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.text.DateFormat
import java.util.Date

/** The offline map with everyone's dot and name; this phone in blue. */
@Composable
fun MapPanel(people: List<Person>, me: Fix?, now: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapState by Group.maps.state.collectAsStateWithLifecycle()
    val peers by WalkieTalkie.peers.collectAsStateWithLifecycle()
    val channel by WalkieTalkie.channel.collectAsStateWithLifecycle()
    val youLabel = stringResource(R.string.you)
    val someone = stringResource(R.string.someone)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var failed by remember { mutableStateOf(false) }
    var centered by remember { mutableStateOf(false) }
    var tooLarge by remember { mutableStateOf(false) }

    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply {
            onCreate(null)
            addOnDidFailLoadingMapListener { failed = true }
            getMapAsync { loaded ->
                map = loaded
                loaded.setStyle(Style.Builder().fromUri(OfflineMaps.STYLE)) { ready ->
                    addPeopleLayers(ready)
                    failed = false
                    style = ready
                }
            }
        }
    }
    // MapView follows the screen's lifecycle by hand.
    DisposableEffect(lifecycleOwner) {
        var state = Lifecycle.State.CREATED
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
            state = event.targetState
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(style, people, me, now / 5000) {
        val source = style?.getSourceAs<GeoJsonSource>(SOURCE) ?: return@LaunchedEffect
        val features = buildList {
            people.forEach { person ->
                val fix = person.fix ?: return@forEach
                val live = person.inRange && now - fix.time < 60_000
                val label = person.name?.takeIf { it.isNotBlank() } ?: someone
                add(feature(fix, if (live) label else "$label · ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(fix.time))}", if (live) "live" else "old"))
            }
            me?.let { add(feature(it, youLabel, "me")) }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
        if (!centered) {
            val target = me ?: people.firstNotNullOfOrNull { it.fix }
            if (target != null) {
                map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(target.lat, target.lon), 16.0))
                centered = true
            }
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        Column(Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val progress = mapState.progress
            if (progress != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            mapState.receivingFrom?.let { stringResource(R.string.map_receiving, it) } ?: stringResource(R.string.map_downloading),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                }
            } else if (!mapState.hasMap || failed || tooLarge || mapState.error != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val note = when {
                            tooLarge -> stringResource(R.string.map_too_large)
                            mapState.error != null -> stringResource(R.string.map_error)
                            mapState.hasMap -> stringResource(R.string.map_outside)
                            else -> stringResource(R.string.map_none)
                        }
                        Text(note, style = MaterialTheme.typography.bodyMedium)
                        val sources = peers.filter { it.room == channel.room && it.hasMap }
                        sources.take(3).forEach { peer ->
                            FilledTonalButton(onClick = { Group.maps.fetch(peer.address, peer.name ?: someone, WalkieTalkie.network()) }) {
                                Text(stringResource(R.string.map_get_from, peer.name ?: someone))
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.End) {
            if (mapState.progress == null) {
                FilledTonalButton(onClick = {
                    val bounds = map?.projection?.visibleRegion?.latLngBounds ?: return@FilledTonalButton
                    val name = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
                    tooLarge = !Group.maps.download(bounds, name)
                }) {
                    Text(stringResource(R.string.map_download))
                }
            }
            SmallFloatingActionButton(onClick = {
                me?.let { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lon), 17.0)) }
            }) {
                Icon(painterResource(R.drawable.ic_my_location), contentDescription = stringResource(R.string.map_center))
            }
        }
    }
}

private const val SOURCE = "people"

private fun feature(fix: Fix, label: String, kind: String): Feature =
    Feature.fromGeometry(Point.fromLngLat(fix.lon, fix.lat)).apply {
        addStringProperty("name", label)
        addStringProperty("kind", kind)
    }

private fun addPeopleLayers(style: Style) {
    style.addSource(GeoJsonSource(SOURCE))
    style.addLayer(
        CircleLayer("people-dots", SOURCE).withProperties(
            PropertyFactory.circleRadius(9f),
            PropertyFactory.circleStrokeWidth(3f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleColor(
                Expression.match(
                    Expression.get("kind"),
                    Expression.literal("#9E9E9E"),
                    Expression.stop("me", "#1E88E5"),
                    Expression.stop("live", "#E65100"),
                ),
            ),
        ),
    )
    style.addLayer(
        SymbolLayer("people-names", SOURCE).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(14f),
            PropertyFactory.textOffset(arrayOf(0f, 1.3f)),
            PropertyFactory.textAnchor("top"),
            PropertyFactory.textColor("#202020"),
            PropertyFactory.textHaloColor("#FFFFFF"),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textAllowOverlap(true),
        ),
    )
}
