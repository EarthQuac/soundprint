package digital.anchorstudio.soundprint

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class SoundprintLegalSection(
    val heading: String,
    val body: String
)

internal data class SoundprintLegalDocument(
    val id: String,
    val title: String,
    val summary: String,
    val sections: List<SoundprintLegalSection>
)

internal val soundprintLegalDocuments = listOf(
    SoundprintLegalDocument(
        id = "privacy",
        title = "Privacy Policy",
        summary = "You can listen offline without an account. Learn what leaves your device, what is on by default and how to delete your data.",
        sections = listOf(
            SoundprintLegalSection("Who is responsible", "Alpha Francis Tichiwangani, an independent developer in Zimbabwe, publishes SoundPrint and decides how the app and its account services use personal information. In this policy, “we” means the publisher. For privacy questions and requests, email soundprint.support@gmail.com."),
            SoundprintLegalSection("What stays on your device", "You can play local music without signing in. SoundPrint reads files and folders you select or allow through Android, including file names, locations, song tags, artwork, lyrics and duration. It uses this information to build your library, play tracks, edit tags and find duplicates. A watched folder can be scanned again in the background. Without access, SoundPrint cannot import or update those files. You can change permissions in Android settings and remove watched folders in SoundPrint."),
            SoundprintLegalSection("Music analysis and playback", "CLAP mood analysis and TwinSense matching run on your device. SoundPrint stores analysis results, numerical representations of audio and your corrections locally. It does not upload your recordings for these features or for playback. Mood labels describe music and listening patterns. They are not a medical assessment. Google Play delivers the model with the Play installation."),
            SoundprintLegalSection("What other people can see", "Android playback controls, connected devices, notifications and the lock screen may show track details and artwork. You can adjust notification visibility in Android. SoundPrint stores playlists, favourites and player settings locally. Editing a file can change the original or create a copy. If you share a track or export a backup, the recipient or storage service you select receives a separate copy. Android backup and device transfer may include selected app preferences."),
            SoundprintLegalSection("Signing in", "An account is optional for local listening. It is needed for account recovery, cloud sync and account-linked Pro access. Supabase handles email, authentication credentials, verification codes, account and session identifiers, and sign-in status. If you choose Google sign-in, Google supplies an identity token and may supply your email, name and profile picture. SoundPrint uses profile information to display your username and initial. We use your email for verification, security, recovery and deletion requests. Never send passwords or verification codes to support."),
            SoundprintLegalSection("Listening history and cloud sync", "Listening history, cloud sync and routine learning start enabled. History records plays, skips, listening times and playback progress. Signed-out history stays on the device. When signed in with history and sync enabled, SoundPrint sends account, event and track identifiers, event type, time, position and duration to Supabase. Sync may run in the background and resume after reconnecting. It lets you restore listening statistics across devices without sending the music itself."),
            SoundprintLegalSection("How recommendations work", "Personal Intelligence uses listening patterns to suggest music, playlists and times to listen. With routine learning, history and cloud sync enabled, signed-in users also sync mood labels, days, hours, start times and session counts. Routine records exclude titles, artists and track identifiers. SoundPrint matches routines to music on your device. You can change Listening history, Learn my listening routines, sync and recommendation settings. To erase saved records, use Manage your data."),
            SoundprintLegalSection("Lyrics and karaoke", "Online searches and requests for word timing can send a search phrase, title, artist, album, track length or provider track ID to LRCLIB, lyrics.ovh or Better Lyrics. If a title is missing, it may come from a file name. Providers receive connection details, including your IP address. Audio is not sent for lyrics. To avoid these requests, use embedded or local lyrics and skip online search and online timing features."),
            SoundprintLegalSection("What lyrics services keep", "LRCLIB says it stores search terms with hit counts separately from account identity and IP address. Its operational logs may include the requested URL. Better Lyrics says it keeps API request logs for up to seven days, then keeps anonymous aggregate statistics. We cannot give a retention period for lyrics.ovh. These independent providers control their logs. Deleting a SoundPrint account does not erase their records."),
            SoundprintLegalSection("Importing music from a link", "If you import an HTTPS link, your device contacts the selected host and any permitted redirect destinations. They receive the requested URL and standard connection details. A URL may contain a private access token. Only use links you trust. You can import local files instead."),
            SoundprintLegalSection("Optional diagnostics", "Share anonymous diagnostics is off by default. When enabled, SoundPrint sends the operation name, duration, type and success or error status to our Cloudflare service to find slow or failing features. This covers operations such as startup, playback, scanning, imports and lyrics searches. The stored measurements include the platform and exclude account and device identifiers, song details, paths and exception text. Cloudflare Workers Analytics Engine retains measurements for three months. Turning the setting off stops future collection."),
            SoundprintLegalSection("Founder Access and Pro", "Supabase stores account-linked access rights and Founder claims so SoundPrint can check and restore Pro features. Founder Access is free. Deleting the account removes the linked entitlement and releases the Founder place."),
            SoundprintLegalSection("Google Play Billing", "Paid checkout is unavailable in the version covered on 29 December 2026. If a later version offers purchases, Google Play will handle checkout and payment credentials. SoundPrint may receive product and order identifiers, a purchase token, transaction time, payment state and subscription, renewal, expiry or refund status. We may link those records to your account to verify purchases, restore access, prevent misuse, resolve disputes and meet accounting duties. SoundPrint does not need your full card number or security code."),
            SoundprintLegalSection("Managing future purchases", "If you subscribe, manage or cancel renewal through Google Play under Payments and subscriptions. Uninstalling SoundPrint or deleting your SoundPrint account should not be relied on to cancel a Play subscription. Google keeps its own transaction records. We will keep necessary purchase records for the entitlement, any unresolved dispute and applicable legal retention periods. We will explain any material changes before new processing begins."),
            SoundprintLegalSection("Website and support", "Cloudflare serves our policy, recovery and deletion pages. The policy page does not require sign-in. Account pages send the information you enter to Supabase for verification and may use browser storage for authentication. Password recovery may load Google Fonts and software from esm.sh. These hosts receive connection details. If you email support, we receive your address, message and attachments through Gmail. We use them to answer you and retain them while needed to resolve the matter or meet a legal duty."),
            SoundprintLegalSection("Why we use information", "We use information needed to provide requested features, perform account obligations and meet legal duties. Where permitted, we rely on legitimate interests in securing accounts, preventing abuse and keeping services reliable, subject to your rights. We rely on consent for optional diagnostics and where the law requires it. You can withdraw consent without charge. We do not sell personal information or use it for targeted advertising. We may disclose information when required by law or necessary to establish or defend legal claims."),
            SoundprintLegalSection("Processing outside Zimbabwe", "Our primary Supabase database is in London, United Kingdom. Google, Cloudflare, lyrics providers and hosts you choose may process requests in other countries. Online requests reveal technical details such as IP address, time and client information. Zimbabwe’s Cyber and Data Protection Act requires adequate protection or another permitted basis for international transfers. Where written consent is required, it must be obtained separately. Reading this policy does not give consent. Contact us for information about recipients and safeguards."),
            SoundprintLegalSection("Security and retention", "SoundPrint uses encrypted HTTPS connections, authenticated account requests and verification checks for destructive actions. Security systems can record sign-in activity and use a protected representation of an email address to limit repeated reset requests. We retain account information while the account is open and synced records until erased or the account is deleted. Reset timestamps prevent older copies from being uploaded again. They remain linked to the account until deletion. Security logs and residual backups may persist until the provider’s security or backup cycle ends, or longer if legally required."),
            SoundprintLegalSection("Delete selected information", "Open Settings or Account and choose Manage your data. You can also visit https://soundprint.anchorstuds.com/data-deletion to clear account history or routines, or reset your profile. Follow the email verification and confirmation steps. The app also offers local controls for signed-out history, mood analysis, corrections, playlists and favourites. Clear device-only records on each device. New listening can create new records if collection remains enabled."),
            SoundprintLegalSection("Delete your account", "Choose Delete account in Account or visit https://soundprint.anchorstuds.com/account-deletion. Verify your email and confirm permanent deletion. This removes your account and linked active cloud records. Signing out or uninstalling alone leaves the account open. Deleting the account does not erase local music, local library records or exported backups. Clear app storage to remove private app data and delete exported copies separately."),
            SoundprintLegalSection("Children and parents", "In Zimbabwe, anyone under 18 is a child. If you are under 18, do not create an account or send personal information through online features. SoundPrint has no in-app process to verify a guardian’s written consent. Where required, a parent or legal guardian must give written consent and their authority must be verified before a child’s information is processed. A guardian may contact us to exercise the child’s rights or report information supplied without proper consent. We will investigate and remove information held without a lawful basis."),
            SoundprintLegalSection("Your rights", "You can ask what information we hold, how we obtained it, how we use it and who receives it. You can request access, object to processing, correct misleading or inaccurate information, request deletion and withdraw consent. You may object to direct marketing free of charge. We may need to verify your identity or authority before acting. Email soundprint.support@gmail.com. You may also complain to the Postal and Telecommunications Regulatory Authority of Zimbabwe (POTRAZ), Zimbabwe’s Data Protection Authority, at https://www.potraz.gov.zw/."),
            SoundprintLegalSection("Changes to this policy", "We may change this policy as our features or legal obligations change. We publish updates at https://soundprint.anchorstuds.com/privacy and in SoundPrint under About & Legal. We will identify the effective date, explain material changes and request fresh consent where required."),
        )
    ),
    SoundprintLegalDocument(
        id = "terms",
        title = "Terms of Service",
        summary = "Rules for using Soundprint and the music and data you choose to manage with it.",
        sections = listOf(
            SoundprintLegalSection("Draft status and provider", "These draft terms describe Soundprint as provided by Alpha Francis Tichiwangani in Zimbabwe. They are not ready to be relied on as a contract until reviewed and published with an effective date. Contact soundprint.support@gmail.com."),
            SoundprintLegalSection("Using Soundprint", "Soundprint is an offline-first music player and library tool. You may use it to play and organize audio that you are authorized to access. You remain responsible for complying with copyright, privacy, and other laws when importing, editing, or sharing files."),
            SoundprintLegalSection("Your music and edits", "Soundprint does not sell or license the music in your device library. Your files remain under your control. Metadata edits affect a local file or a separate copy only when you choose an edit action. Back up important files before editing or restoring a library backup."),
            SoundprintLegalSection("Accounts and eligibility", "An account is optional for local playback, but required for account-linked features such as cross-device history sync and Founder Access claims. Account features are subject to the age and guardian-consent requirements in the Privacy Policy. Do not share your sign-in codes or let another person use your account."),
            SoundprintLegalSection("Third-party services", "Lyrics lookup, authentication, and cloud sync rely on third-party services. Those services may be unavailable, change, or return incomplete or inaccurate results. Their own terms and privacy policies apply to their services."),
            SoundprintLegalSection("Availability and changes", "Soundprint is under active development. Features may change or be unavailable, subject to applicable law. We will not use this clause to remove mandatory consumer rights. Material terms will be presented before a new paid offer is made."),
            SoundprintLegalSection("Liability and governing law", "These draft terms are intended to be governed by the laws of Zimbabwe, subject to any mandatory consumer protections that apply to you. Any warranty or liability limits in the final terms will apply only to the extent permitted by law."),
        )
    ),
    SoundprintLegalDocument(
        id = "pro",
        title = "Pro and Founder Access Terms",
        summary = "Current Pro access is limited to the free Founder Access offer; paid checkout is not live.",
        sections = listOf(
            SoundprintLegalSection("Current availability", "Soundprint checkout and paid subscriptions are not available in this app version. You will not be charged by Soundprint for Pro through this version."),
            SoundprintLegalSection("Founder Access", "Founder Access is a free, limited offer for eligible accounts while spots remain. The app displays current eligibility and availability. A verified account email is required to claim it. If an account successfully claims Founder Access, the account receives the lifetime Pro entitlement described in the app. Deleting that account releases the Founder spot back to the available pool."),
            SoundprintLegalSection("Account and feature access", "Founder Access is linked to the account that claimed it. Keep access to that account to use the entitlement. Pro features may depend on compatible devices, Android permissions, or third-party services. The app's current feature descriptions show what is available."),
            SoundprintLegalSection("Future paid plans", "If paid plans become available, Soundprint will provide the price, billing period, renewal, cancellation, and refund terms before purchase. These terms must be updated before a paid checkout launches."),
        )
    ),
    SoundprintLegalDocument(
        id = "refunds",
        title = "Refunds and Cancellation",
        summary = "No paid Pro purchase or recurring subscription is currently available in the app.",
        sections = listOf(
            SoundprintLegalSection("Current version", "Soundprint checkout and paid subscriptions are not available in this app version. Founder Access is free, so there is no Soundprint purchase to cancel or refund in this version."),
            SoundprintLegalSection("If purchases are introduced", "Before any paid plan launches, Soundprint will show the price, billing frequency, renewal and cancellation method, and applicable refund terms at checkout. If a purchase is handled by Google Play, cancellation and refund requests will follow the purchase flow and policies displayed by Google Play, subject to mandatory rights under applicable law."),
            SoundprintLegalSection("Contact", "For a question about a future Soundprint purchase, contact soundprint.support@gmail.com and include the store order reference. Do not send payment-card numbers or passwords."),
        )
    ),
    SoundprintLegalDocument(
        id = "copyright",
        title = "Copyright and Music Rights",
        summary = "Soundprint plays music you select; it does not provide a streaming catalogue.",
        sections = listOf(
            SoundprintLegalSection("Your music", "You are responsible for making sure you have the rights or permission needed to access and use audio files you import, edit, or share. Soundprint does not grant rights to music stored on your device. Your imported audio remains on your device for local playback and library features."),
            SoundprintLegalSection("Metadata and lyric results", "Song metadata you edit is saved to a local file or copy when you choose to do so. Lyrics lookup results come from independent third-party services. Those services and the relevant rightsholders control the rights in lyrics and other third-party material."),
            SoundprintLegalSection("Contact", "If you believe Soundprint itself is infringing a right, email soundprint.support@gmail.com with the material, the right you own or represent, and how to contact you. For material returned by an independent lyrics provider, contact that provider as well."),
        )
    ),
    SoundprintLegalDocument(
        id = "deletion",
        title = "Account and Data Deletion",
        summary = "Delete an account from the app; local music stays on your device.",
        sections = listOf(
            SoundprintLegalSection("In-app deletion", "Open Account in Soundprint, choose Delete account, verify the account email with the six-digit code, and type SOUNDPRINT/DELETE. Successful deletion permanently removes the signed-in account and its linked cloud records. Your local audio files and local library are not deleted."),
            SoundprintLegalSection("External deletion request", "Visit https://soundprint.anchorstuds.com/account-deletion to request deletion without the app."),
            SoundprintLegalSection("Data kept on the device", "Deleting your account does not clear local music, library entries, or local listening history. You can clear local library data and history separately in Settings. See the Privacy Policy for provider backup and security-log retention after account deletion."),
        )
    ),
)

internal val privacyChapters = listOf(
    "About SoundPrint" to 0..0,
    "Your music and device" to 1..3,
    "Accounts and listening" to 4..6,
    "Lyrics and online tools" to 7..10,
    "Pro and payments" to 11..13,
    "Data use and security" to 14..17,
    "Deleting your data" to 18..19,
    "Your rights and choices" to 20..22
)

@Composable
private fun PolicyRow(title: String, detail: String? = null, number: Int? = null, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(colors.onSurface.copy(alpha = 0.045f))
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 14.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (number != null) {
            Text(number.toString().padStart(2, '0'), color = colors.primary,
                fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface)
            if (detail != null) Text(detail, fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
        }
        SoundprintIcon(SoundprintIcons.ChevronRight, null, Modifier.size(17.dp), tint = colors.primary)
    }
}

@Composable
internal fun SoundprintPolicyCenter(onDismissRequest: () -> Unit) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var chapterIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val document = soundprintLegalDocuments.firstOrNull { it.id == selectedId }
    val chapter = chapterIndex?.let { privacyChapters.getOrNull(it) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val privacy = document?.id == "privacy"
    val back: () -> Unit = {
        when {
            chapter != null -> chapterIndex = null
            document != null -> selectedId = null
            else -> onDismissRequest()
        }
    }
    // A separate scroll position keeps a newly opened chapter at its first line.
    key(selectedId, chapterIndex) {
        SoundprintTab(
            title = chapter?.first ?: document?.title ?: "About & Legal",
            subtitle = when {
                chapter != null -> "Privacy Policy · Section ${(chapterIndex ?: 0) + 1} of ${privacyChapters.size}"
                privacy -> "Effective 29 December 2026"
                document != null -> "Under review"
                else -> "SoundPrint policies"
            },
            icon = if (privacy) SoundprintIcons.ShieldCheck else null,
            context = SoundprintTabContext.SETTINGS,
            onDismissRequest = onDismissRequest,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (document == null) {
                        soundprintLegalDocuments.forEach { item ->
                            PolicyRow(item.title, item.summary) { selectedId = item.id }
                        }
                    } else {
                        if (privacy && chapter == null) {
                            Text(document.summary, Modifier.padding(bottom = 8.dp),
                                color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
                            privacyChapters.forEachIndexed { index, (title, _) ->
                                PolicyRow(title, number = index + 1) { chapterIndex = index }
                            }
                        } else {
                            val sections = chapter?.let { document.sections.slice(it.second) } ?: document.sections
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                                    sections.forEach { section ->
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(section.heading, Modifier.semantics { heading() },
                                                color = colors.primary, fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
                                            Text(section.body, color = colors.onSurface,
                                                fontSize = 15.sp, lineHeight = 24.sp)
                                        }
                                    }
                                }
                            }
                            val next = (chapterIndex ?: -1) + 1
                            if (chapter != null && next in privacyChapters.indices) {
                                PolicyRow("Next · ${privacyChapters[next].first}") { chapterIndex = next }
                            }
                        }
                        val path = when (document.id) {
                            "pro" -> "pro-terms"
                            "deletion" -> "account-deletion"
                            else -> document.id
                        }
                        TextButton(
                            onClick = {
                                context.startActivity(Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://soundprint.anchorstuds.com/$path")))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (document.id == "deletion") "Open web deletion page" else "Read on the web")
                        }
                    }
                }
            },
            actions = buildList {
                if (document != null) add(SoundprintTabAction(
                    if (chapter == null) "All policies" else "Sections", back, SoundprintTabActionStyle.SECONDARY
                ))
                add(SoundprintTabAction("Close", onDismissRequest, SoundprintTabActionStyle.PRIMARY))
            }
        )
    }
}
