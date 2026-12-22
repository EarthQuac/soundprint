package digital.anchorstudio.soundprint

import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class ProFeature(val icon: Int, val title: String, val description: String)
private data class ProGuide(val title: String, val where: String, val steps: List<String>)

private val proFeatures = listOf(
    ProFeature(SoundprintIcons.FileMusic, "Automatic song-info autofill", "After a lyrics/catalog lookup, fill in available song details like title, artist and album automatically."),
    ProFeature(SoundprintIcons.Music2, "Discover music for your mood", "Explore nine current Main Moods and eight distinct Moments, then find matching tracks from your own library."),
    ProFeature(SoundprintIcons.SlidersHorizontal, "Vibe Blender", "Blend two to six of the nine current Main Moods using saved CLAP2 mood profiles, then preview, play or save the highest-ranked matches."),
    ProFeature(SoundprintIcons.Activity, "Background audio scan", "Run the on-device offline mood scan across your music library in the background, with progress, pause and retry controls."),
    ProFeature(SoundprintIcons.Activity, "Personal Intelligence", "SoundPrint learns recurring listening routines and makes time-aware music recommendations, with separate controls for routine learning, routine suggestions and proactive notifications."),
    ProFeature(SoundprintIcons.SquareActivity, "Pro Audio Lab", "Fine-tune your sound with a 10-band equalizer, bass and treble controls, loudness leveling and advanced playback options."),
    ProFeature(SoundprintIcons.Headphones, "Gapless playback & crossfade", "Reduce gaps between tracks or blend the end of one song into the next."),
    ProFeature(SoundprintIcons.Music2, "Synced lyrics & karaoke", "Follow timestamped lyric lines during playback and use karaoke-style synced lyrics. Basic lyrics lookup stays free."),
    ProFeature(SoundprintIcons.Palette, "Exclusive colour palettes", "Personalize Soundprint with six Pro palettes: Blue & white, Emerald, Monochrome, Aurora, Sakura and Vesper. Lavender and Amber remain free."),
    ProFeature(SoundprintIcons.ListMusic, "Smart playlists", "Create rule-based playlists that update automatically as your music library changes."),
    ProFeature(SoundprintIcons.FolderOpen, "Folder auto-watch", "Monitor a selected folder for newly discovered audio and notify you when new songs are found. Discovery does not import songs by itself."),
    ProFeature(SoundprintIcons.Download, "Auto-add newly discovered songs", "Automatically import songs discovered by Folder auto-watch. Turn this off to review and add discovered songs yourself."),
    ProFeature(SoundprintIcons.ShieldCheck, "TwinSense Advanced Scan", "Advanced on-device audio matching helps surface duplicates even when tags differ, explains match confidence, and flags alternate versions for review—not auto-deletion."),
    ProFeature(SoundprintIcons.Waves, "Aura Mode", "Settle into immersive listening with reverb, tonal shaping and slow stereo movement."),
    ProFeature(SoundprintIcons.Image, "Custom artwork", "Display Soundprint custom cover artwork inside the app for songs without embedded cover art. Writing that artwork into audio files is reserved for Founder and Lifetime access.")
)

private val proGuides = listOf(
    ProGuide("Automatic song-info autofill", "Search or open a track’s lyrics/catalog lookup", listOf("Open a song whose tags are incomplete.", "Run the lyrics or catalog lookup and review the available match.", "Use the autofill action to apply the returned title, artist, album and other available metadata.", "Check the result before leaving the editor; catalog matches can be incomplete or ambiguous.")),
    ProGuide("Discover: recommendations for your mood", "Discover", listOf("Open Discover from the app navigation.", "Choose a mood, genre, activity or recommendation category.", "Browse the suggested tracks and use the available play or queue action to try them.", "Use local mood matching to find tracks already in your own library when available.")),
    ProGuide("Vibe Blender: blend up to six Main Moods", "Discover → top-right Vibe Blender", listOf("Open Discover and tap Vibe Blender in the top-right corner.", "Start with the three suggested Main Moods or add up to six distinct choices from the nine current Main Moods. Moments are intentionally excluded.", "Adjust each mood's influence; Soundprint combines the selected moods using their saved CLAP2 profile scores for each song.", "Preview the ranked matches, play the blend, or save the current top 30 as a playlist.")),
    ProGuide("Background audio scan: offline mood analysis", "Settings → Discover / Offline mood scan", listOf("Open the Discover or mood-scan controls in Settings.", "Start the offline mood scan; the on-device model may need a one-time download before the first scan.", "Let Soundprint analyse your library in the background and check the progress, completed, pending and failed track counts.", "Pause the scan when needed or retry tracks that failed. Analysis runs on-device.")),
    ProGuide("Personal Intelligence: routines and recommendations", "Settings → Personal Intelligence", listOf("Open Settings and find Personal Intelligence.", "Enable Learn my listening routines to let SoundPrint recognise repeated listening patterns. Listening history must also be enabled.", "Enable Routine recommendations to use those learned patterns when selecting music for recurring moments.", "Enable or disable Recommendation notifications independently; turning notifications off stops proactive alerts without changing the other controls.", "Routine learning requires repeated evidence across multiple days, so recommendations become more personal as you use SoundPrint.")),
    ProGuide("Synced lyrics and karaoke", "Now Playing → Lyrics", listOf("Start a track and open its Lyrics panel.", "Look up lyrics if none are available.", "When timestamped lyrics exist, the current line follows playback; tap a line when line-seeking is available.", "Switch to karaoke-style presentation for a cleaner sing-along view. Ordinary lyrics lookup remains free.")),
    ProGuide("Audio Lab: EQ, bass, treble and loudness", "Audio Lab / Equalizer", listOf("Open Audio Lab while a track is playing.", "Enable the equalizer, then adjust the 10 frequency bands: low bands shape bass, middle bands affect body and presence, and high bands affect brightness.", "Use bass and treble controls for broad adjustments; use preamp if boosting several bands to avoid clipping.", "Enable loudness leveling for more consistent perceived volume between tracks. Start with small changes and compare at the same volume.")),
    ProGuide("Gapless playback and crossfade", "Settings → Playback", listOf("Open Playback settings.", "Enable gapless playback if you want tracks to follow with minimal silence.", "Set a short crossfade duration if you prefer the outgoing track to blend into the next.", "Test with two tracks; live recordings and albums intended to flow together usually benefit from shorter or disabled crossfade.")),
    ProGuide("Six Pro colour palettes", "Settings → Appearance / Theme", listOf("Open Appearance or Theme settings.", "Choose Blue & white, Emerald, Monochrome, Aurora, Sakura or Vesper.", "Return to the player and library to see the selected palette applied throughout the interface.", "Lavender and Amber remain available without Pro.")),
    ProGuide("Smart playlists and folder auto-watch", "Playlists and Folders", listOf("Open Playlists and create a smart/rule-based playlist.", "Add one or more rules such as artist, genre, rating or other available track metadata, then save it.", "The playlist collects tracks matching those rules rather than requiring you to add every song manually.", "Open Folders and enable folder watching for a supported music folder; grant Android file access when prompted so Soundprint can detect new tracks.")),
    ProGuide("TwinSense: advanced audio matching", "TwinSense / duplicate review", listOf("Open the TwinSense duplicate scan from the library tools.", "Run a scan and allow local audio analysis to finish.", "Review the match confidence and compare suspected duplicates or alternate versions before deciding what to keep.", "Use the review actions deliberately: TwinSense flags candidates for you and should not be treated as permission to auto-delete music.")),
    ProGuide("Player, queue, favourites and library basics", "Player and library", listOf("Use the queue to decide what plays next; add tracks from song menus or library lists.", "Tap the favourite control to keep a track easy to find.", "Use Songs, Albums, Artists, Genres and Folders to browse your own local collection.", "If you remove a track from the library, check Recycle Bin if you need to restore its library entry.")),
    ProGuide("Aura Mode: immersive listening", "Now Playing → Aura", listOf("Start a song, preferably one with spacious production, ambient textures or a slow build.", "Open Aura Mode and use headphones at a comfortable, low volume.", "Lie back somewhere comfortable, close your eyes if safe, relax your jaw and shoulders, and breathe slowly without forcing it.", "Let your attention follow one instrument or sound at a time; you do not need to imagine anything specific. Tap anywhere to return to the player.", "Settle into a softer, roomier sound with gentle stereo movement. For the fullest effect, start playback before entering Aura Mode."))
)

private val freeFeatures = listOf(
    "Import and play your own local music",
    "Look up and read lyrics",
    "Create regular playlists, save favourites and manage your queue",
    "Smart Mixes and everyday music-library tools",
    "Basic duplicate scanning and review",
    "Lavender and Amber colour palettes",
    "Listening history, statistics, and library backup and restore",
    "Monthly and yearly listening recaps, including shareable story and square cards"
)

@Composable
fun ProScreen(onBack: () -> Unit, entitled: Boolean = false, entitlementSource: String? = null,
              onClaimFounder: (() -> Unit)? = null,
              founderRemaining: Int = 0, founderCapacity: Int = 100, founderOfferEnabled: Boolean = false, founderMessage: String? = null,
              signedIn: Boolean = false, onSignIn: (() -> Unit)? = null,
              focusFeature: String? = null, founderAvailabilityKnown: Boolean = true,
              founderClaimPending: Boolean = false) {
    var policiesOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        ProPageHeader(onBack)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (entitled) {
                ProActiveCard(entitlementSource)
                if (focusFeature?.startsWith("TwinSense", ignoreCase = true) == true) TwinSenseAdvancedSpotlight()
                if (!signedIn && onSignIn != null) ProSignInButton(onSignIn)
                ProTutorialSection()
                ProFeaturesGrid()
            } else {
                ProHero()
                if (focusFeature?.startsWith("TwinSense", ignoreCase = true) == true) TwinSenseAdvancedSpotlight()
                if (!signedIn && onSignIn != null) ProSignInButton(onSignIn)
                ProFounderOffer(onClaimFounder, founderRemaining, founderCapacity, founderOfferEnabled, founderMessage, signedIn, onSignIn, founderAvailabilityKnown, founderClaimPending)
                ProPlans()
                ProTutorialSection()
                ProFreeFeatures()
                ProFeaturesGrid()
                Text("Soundprint remains free to use for your music. Paid plans are not available until checkout launches. Founder Access remains subject to available spots and eligibility.",
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp), fontSize = 11.sp, lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { policiesOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("View policies", fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }
    }
    if (policiesOpen) SoundprintPolicyCenter(onDismissRequest = { policiesOpen = false })
}

@Composable
private fun TwinSenseAdvancedSpotlight() {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.surface)
            .border(1.dp, scheme.primary.copy(alpha = 0.48f), RoundedCornerShape(22.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                    .background(scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                TwinSenseMark(Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("THE FEATURE YOU SELECTED", fontSize = 9.sp, letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Bold, color = scheme.primary)
                Text("TwinSense Advanced Scan", fontSize = 17.sp, lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
            }
            ProFeatureBadge()
        }
        Text(
            "Go beyond obvious file copies. Advanced Scan decodes your tracks on your device and compares deeper audio characteristics, helping TwinSense surface likely duplicates and alternate versions even when tags do not match.",
            fontSize = 12.sp, lineHeight = 18.sp, color = scheme.onSurfaceVariant
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                .background(scheme.surfaceVariant.copy(alpha = 0.52f))
                .padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TwinSenseBenefitRow("Audio-level comparison", "Checks harmonic profile, frequency balance, brightness, texture and estimated rhythm.")
            TwinSenseBenefitRow("Clear match explanations", "Shows confidence and the signals that contributed to each result.")
            TwinSenseBenefitRow("Review stays in your hands", "Compare both tracks and review alternate versions before moving anything to Recycle Bin.")
            TwinSenseBenefitRow("Local analysis", "Audio decoding and advanced analysis happen on your device.")
        }
        Text(
            "Basic Scan remains free. Advanced Scan adds the deeper audio-analysis pass; it can take longer because Soundprint analyses the audio itself.",
            fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TwinSenseBenefitRow(title: String, detail: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        SoundprintIcon(SoundprintIcons.Check, null, Modifier.padding(top = 1.dp).size(15.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, fontSize = 10.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProPageHeader(onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            shape = RoundedCornerShape(0.dp)).padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            SoundprintIcon(SoundprintIcons.ChevronLeft, null, tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text("Soundprint Pro", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProHero() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
        .background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f), RoundedCornerShape(26.dp))
        .padding(22.dp)) {
        Row(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            ProFeatureBadge()
            Spacer(Modifier.width(7.dp))
            Text("Your music. Your way.", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
        Text("Meet Soundprint Pro.", modifier = Modifier.padding(top = 18.dp), fontSize = 34.sp, lineHeight = 39.sp,
            letterSpacing = (-0.8).sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text("More control, smarter music tools, and a deeper listening experience. Keep enjoying Soundprint for free, or explore the Pro power suite with the plan that works for you.",
            modifier = Modifier.padding(top = 10.dp), fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(Modifier.padding(top = 17.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("Your music, your library", "Local-first listening", "Flexible plans").forEach { label ->
                Text(label, Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.background.copy(alpha = 0.8f))
                    .padding(horizontal = 11.dp, vertical = 7.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProSignInButton(onSignIn: () -> Unit) {
    OutlinedButton(
        onClick = onSignIn,
        modifier = Modifier.fillMaxWidth().height(46.dp),
        shape = RoundedCornerShape(50.dp)
    ) {
        SoundprintIcon(SoundprintIcons.UserRound, null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text("Sign in to claim", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ProFounderOffer(onClaim: (() -> Unit)?, remaining: Int, capacity: Int, offerEnabled: Boolean, message: String?, signedIn: Boolean, onSignIn: (() -> Unit)?, availabilityKnown: Boolean, claimPending: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Get Pro free for life", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
        Text("The first 100 eligible, email-verified accounts can claim lifetime Pro at no cost. Claims are confirmed securely by Soundprint.",
            fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.075f))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), RoundedCornerShape(24.dp))
            .padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProFeatureBadge()
                Spacer(Modifier.width(8.dp))
                Text("Founder Access · Lifetime Pro", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                when {
                    message == "Checking spots left..." -> "Checking spots left..."
                    !availabilityKnown -> "Founder availability is currently unknown."
                    remaining <= 0 -> "All founder spots have been claimed."
                    else -> "$remaining of $capacity founder spots remain. Each eligible account can claim once."
                },
                modifier = Modifier.padding(top = 7.dp), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (availabilityKnown && !offerEnabled && message != "Checking spots left...") {
                Text("Founder Access is currently closed.", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            message?.takeUnless { it == "Checking spots left..." }?.let {
                Text(it, modifier = Modifier.padding(top = 10.dp), fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = { if (!signedIn) onSignIn?.invoke() else onClaim?.invoke() },
                enabled = availabilityKnown && !claimPending && message != "Checking spots left..." &&
                    offerEnabled && remaining > 0 && (if (signedIn) onClaim != null else onSignIn != null),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(50.dp)) {
                Text(if (!offerEnabled || remaining <= 0) "Founder offer unavailable" else if (!signedIn) "Sign in to claim founder offer" else "Claim founder offer")
            }
        }
    }
}

@Composable
private fun ProPlans() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Text("Choose your Pro plan", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Text("Checkout is not live yet. These are planned prices; you will not be charged from this page.",
                modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ProPlanCard("Monthly", "$5.99", "/ month", "Flexible monthly access. Cancel any time; Pro access would end when your paid period ends.",
                "Flexible billing", false, Modifier.weight(1f), SoundprintIcons.Timer)
            ProPlanCard("Lifetime", "$79.99", "once", "Pay once. Keep the included Soundprint Pro features for life, with no recurring bill.",
                "Own Pro for life", false, Modifier.weight(1f), SoundprintIcons.Infinity)
        }
        ProPlanCard("Yearly", "$44.99", "/ year", "One yearly payment for the best ongoing value. That's about $3.75 per month, billed annually.",
            "BEST VALUE · SAVE 37%", true, Modifier.fillMaxWidth(), SoundprintIcons.Timer)
    }
}

@Composable
private fun ProPlanCard(title: String, price: String, cadence: String, description: String, tag: String,
                        featured: Boolean, modifier: Modifier = Modifier, icon: Int) {
    Column(modifier.clip(RoundedCornerShape(20.dp))
        .background(if (featured) MaterialTheme.colorScheme.primary.copy(alpha = 0.055f) else MaterialTheme.colorScheme.surface)
        .border(
            1.dp,
            if (featured) MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f),
            RoundedCornerShape(20.dp)
        )
        .padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SoundprintIcon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        }
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.Bottom) {
            Text(price, fontSize = 25.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(cadence, modifier = Modifier.padding(start = 4.dp, bottom = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(description, modifier = Modifier.padding(top = 8.dp), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(tag, modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(50))
            .background(if (featured) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else MaterialTheme.colorScheme.background)
            .padding(horizontal = 9.dp, vertical = 6.dp), fontSize = 9.sp,
            fontWeight = if (featured) FontWeight.Medium else FontWeight.Normal,
            color = if (featured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth().padding(top = 13.dp), shape = RoundedCornerShape(50.dp),
            contentPadding = ButtonDefaults.ContentPadding) {
            Text(if (title == "Lifetime") "Lifetime checkout coming soon" else if (title == "Monthly") "Monthly plan coming soon" else "Annual plan coming soon",
                fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ProTutorialSection() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface)
        .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("YOUR QUICK-START GUIDE", fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Text("Get the most out of Pro", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text("Open a guide below for where to find the feature and how to use it. Some controls vary slightly by device and app version.",
            fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        proGuides.forEachIndexed { index, guide -> ProGuideRow(index + 1, guide) }
    }
}

@Composable
private fun ProGuideRow(number: Int, guide: ProGuide) {
    var expanded by remember { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(if (expanded) 90f else 0f, tween(220, easing = FastOutSlowInEasing), label = "guide-chevron")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.background.copy(alpha = 0.5f))
        ) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                Text(number.toString(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Text(guide.title, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                Text(guide.where, modifier = Modifier.padding(top = 3.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SoundprintIcon(SoundprintIcons.ChevronRight, null, modifier = Modifier.size(17.dp).rotate(chevronAngle), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(220)),
            exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 53.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                guide.steps.forEachIndexed { index, step ->
                    Row(verticalAlignment = Alignment.Top) {
                        Text((index + 1).toString() + ".", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        Text(step, modifier = Modifier.padding(start = 7.dp).weight(1f), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProFreeFeatures() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f), RoundedCornerShape(20.dp))
        .padding(16.dp)) {
        Text("What stays free", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text("Soundprint stays useful without Pro. These features are free for everyone.",
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        freeFeatures.forEach { feature ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f)).padding(11.dp), verticalAlignment = Alignment.Top) {
                SoundprintIcon(SoundprintIcons.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Text(feature, modifier = Modifier.padding(start = 9.dp).weight(1f), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun ProFeaturesGrid() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text("Every Pro feature", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Text("The tools included with Soundprint Pro.", modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        proFeatures.forEach { feature ->
            run {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f), RoundedCornerShape(18.dp))
                .padding(16.dp),
                verticalAlignment = Alignment.Top) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center) {
                    SoundprintIcon(feature.icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(feature.title, modifier = Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        ProFeatureBadge(Modifier.padding(top = 1.dp))
                    }
                    Text(feature.description, modifier = Modifier.padding(top = 6.dp), fontSize = 11.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            }
        }
    }
}

@Composable
private fun ProActiveCard(entitlementSource: String?) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.24f), RoundedCornerShape(24.dp))
        .padding(18.dp)) {
        Row(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ProFeatureBadge()
            Spacer(Modifier.width(7.dp))
            Text(when (entitlementSource) { "founder" -> "Founder Access"; "lifetime" -> "Lifetime access"; else -> "Pro active" }, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            when (entitlementSource) { "founder" -> "Founder Access is active"; "lifetime" -> "Lifetime access is active"; else -> "Welcome to Soundprint Pro" },
            modifier = Modifier.padding(top = 16.dp), fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text(
            when (entitlementSource) { "founder" -> "Your lifetime Founder Access is active. Founder accounts are entitled to embed Soundprint artwork into audio files; the current editor does not yet provide that action."; "lifetime" -> "Your Lifetime entitlement is active. Lifetime accounts are entitled to embed Soundprint artwork into audio files; the current editor does not yet provide that action."; else -> "Your Pro entitlement is active. Soundprint artwork is available inside the app, but cannot be embedded into audio files with a Pro plan." },
            modifier = Modifier.padding(top = 8.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF090A0D, name = "Soundprint Pro - Promotional")
@Composable
private fun ProScreenPromotionalPreview() {
    MaterialTheme(
        colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFFC4B5FD),
            onPrimary = Color(0xFF171321),
            background = Color(0xFF090A0D),
            surface = Color(0xFF14141B),
            onSurface = Color(0xFFF5F5F6),
            surfaceVariant = Color(0xFF211E2B),
            onSurfaceVariant = Color(0xFFA5A5B2),
            outline = Color(0xFF2A2933),
            outlineVariant = Color(0xFF34333D)
        )
    ) {
        ProScreen(onBack = {})
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF090A0D, name = "Soundprint Pro - Active")
@Composable
private fun ProScreenActivePreview() {
    MaterialTheme(
        colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFFC4B5FD),
            onPrimary = Color(0xFF171321),
            background = Color(0xFF090A0D),
            surface = Color(0xFF14141B),
            onSurface = Color(0xFFF5F5F6),
            surfaceVariant = Color(0xFF211E2B),
            onSurfaceVariant = Color(0xFFA5A5B2),
            outline = Color(0xFF2A2933),
            outlineVariant = Color(0xFF34333D)
        )
    ) {
        ProScreen(onBack = {}, entitled = true, entitlementSource = "trial")
    }
}
