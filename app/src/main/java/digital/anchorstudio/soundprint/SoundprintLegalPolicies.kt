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
import androidx.compose.runtime.remember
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

/**
 * Draft policy content based on the current app implementation. Keep the draft banner visible
 * until the publisher has completed child-consent, data-controller and publication setup.
 */
internal val soundprintLegalDocuments = listOf(
    SoundprintLegalDocument(
        id = "privacy",
        title = "Privacy Policy",
        summary = "What Soundprint stores on this device, what account features send online, and how to request deletion.",
        sections = listOf(
            SoundprintLegalSection("Who is responsible", "Soundprint is published by Alpha Francis Tichiwangani in Zimbabwe. For privacy questions or requests, contact soundprint.support@gmail.com. This policy is a draft and must be completed and reviewed before publication."),
            SoundprintLegalSection("Music and library data", "Your audio files, imported library, playlists, favourites, tags, playback settings, and on-device mood or duplicate analysis are kept on your device. Soundprint does not upload song audio for playback, CLAP mood analysis, or TwinSense matching. If you choose to edit tags, the app writes them to the selected local file or to a separate copy, according to the action you choose."),
            SoundprintLegalSection("Prime model and stem processing", "Prime downloads approximately 40 MB of Spleeter model files and their MIT licence from Hugging Face the first time you use the feature. The models are stored in Soundprint's app-private storage. Prime decodes and separates local audio on your device into vocal and accompaniment stem files. If you enable Automatic library preparation, Prime queues your existing available songs and newly imported songs for sequential background processing; turning the setting off cancels automatic queue work. Soundprint does not upload the music, stems, or audio-derived content to Hugging Face or another processing server. The separated WAV stems remain in app-private storage for reuse until you clear app data or uninstall Soundprint. Prime's Pro entitlement checks may contact Soundprint's account service, but they do not include your audio."),
            SoundprintLegalSection("Account information", "If you create an account, Soundprint's authentication provider processes your email address, sign-in credentials or Google sign-in token, account identifier, and account security state. Soundprint stores your chosen display name in the account profile. Passwords are handled by the authentication provider; Soundprint does not store a readable copy of your password."),
            SoundprintLegalSection("Listening history and cloud sync", "Listening history is recorded on this device while the History setting is enabled. When you are signed in and history is enabled, Soundprint syncs event identifiers, your account identifier, the app's track identifier, event type, time, playback position, and track duration with Supabase so your history can be restored and merged across devices. The app does not send the audio itself as part of this sync. You can turn History off in Settings or delete your account; local records and cloud records have separate deletion behavior."),
            SoundprintLegalSection("Lyrics lookup", "When you ask Soundprint to look up lyrics, the lookup services receive the song title, artist, album, and track length. The app may contact LRCLIB, lyrics.ovh, and BetterLyrics. These services are independent providers and their own privacy terms apply to information they receive. Soundprint does not send the audio file for lyrics lookup."),
            SoundprintLegalSection("Pro and account records", "The account service stores account-linked Pro entitlement and Founder Access records. Founder Access is currently a free, limited offer. Soundprint checkout and paid subscriptions are not available in this app version, and the app does not collect payment-card details."),
            SoundprintLegalSection("Service providers and network data", "Soundprint uses Supabase for authentication, account profiles, entitlement checks, and optional listening-history sync; Google services for sign-in and Play delivery; Hugging Face as the first-run host for Prime's approximately 40 MB Spleeter model files and licence; and third-party lyrics providers for requested lookups. Hugging Face receives the model download request and ordinary connection information such as your IP address, but not your selected music or stems. A request to any online provider necessarily reveals technical connection information to that provider. The exact service regions, provider retention periods, and international-transfer safeguards must be confirmed in the production configuration before this draft is finalized."),
            SoundprintLegalSection("Zimbabwe data-protection contact", "The final policy must identify the appointed Data Protection Officer and provide that person's contact details. The controller must also confirm its registration/licensing and processing-notification duties with POTRAZ before publication. Those details are not supplied in this draft."),
            SoundprintLegalSection("Retention and deletion", "Your local library remains on your device until you remove it, clear the library, or uninstall the app. Account-linked profile, listening-history, and entitlement records are deleted through account deletion where the provider and database support cascading deletion. Service-provider backups and security logs may persist for their documented retention periods. The final policy must state those periods once confirmed."),
            SoundprintLegalSection("Your choices and rights", "You can edit your display name, turn off History, clear local history, sign out, or request account deletion in Soundprint. You may also contact soundprint.support@gmail.com to ask about access, correction, deletion, or other privacy rights. Requests will be handled under applicable Zimbabwean law."),
            SoundprintLegalSection("Children and age", "The intended minimum age is 12. In Zimbabwe, anyone under 18 is a child. Before Soundprint processes a child's personal information, the parent or legal guardian must give written consent and Soundprint must take reasonable steps to verify that consent. Controllers processing children's information must also conduct regular privacy impact assessments and apply privacy by design and default. The current app does not yet contain a guardian-consent flow. Under-18 account creation and cloud sync are therefore not ready for release; this draft must not be treated as consent or as evidence that the app already meets those requirements."),
            SoundprintLegalSection("Changes and contact", "The final policy will show its effective date and any material updates here. Contact soundprint.support@gmail.com with privacy questions or requests."),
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
            SoundprintLegalSection("Third-party services and Prime", "Lyrics lookup, authentication, cloud sync, and Prime's first-run model download rely on third-party services. Prime uses the MIT-licensed Spleeter 2-stem model weights downloaded from Hugging Face; audio separation itself runs on your device and does not upload your music. When Automatic library preparation is enabled, existing and newly imported local songs may be processed sequentially in the background until the queue is complete or you turn the setting off. Those services may be unavailable, change, or return incomplete or inaccurate results. Their own terms and privacy policies apply to their services."),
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
            SoundprintLegalSection("Your music and Prime stems", "You are responsible for making sure you have the rights or permission needed to access and use audio files you import, process, or share. Soundprint does not grant rights to music stored on your device and does not upload your audio for playback or Prime separation. Prime creates vocal and accompaniment stems locally from the source track; those derived files remain subject to the rights in the original music."),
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
            SoundprintLegalSection("External deletion request", "Google Play requires an external web resource where users can initiate account deletion. A deletion page is implemented in the Cloudflare Worker source at https://soundprint.anchorstuds.com/account-deletion, but it must be deployed and verified before its URL is submitted to Play Console."),
            SoundprintLegalSection("Data kept on the device", "Deleting your account does not clear local music, library entries, or local listening history. You can clear local library data and history separately in Settings. The final policy will describe provider backup and security-log retention after account deletion."),
        )
    ),
)

@Composable
internal fun SoundprintPolicyCenter(onDismissRequest: () -> Unit) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selectedDocument = soundprintLegalDocuments.firstOrNull { it.id == selectedId }
    val context = LocalContext.current

    SoundprintTab(
        title = selectedDocument?.title ?: "About & Legal",
        subtitle = if (selectedDocument == null) "Soundprint policies" else selectedDocument.summary,
        context = SoundprintTabContext.SETTINGS,
        onDismissRequest = onDismissRequest,
        content = {
            Text(
                "DRAFT · Effective date and legal review pending",
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 16.sp
            )
            if (selectedDocument == null) {
                Text(
                    "These documents reflect the current app implementation and are not final legal advice. The 12+ age plan requires a verified parent or legal-guardian consent flow before account creation and cloud processing are enabled for under-18 users.",
                    modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                soundprintLegalDocuments.forEach { document ->
                    TextButton(
                        onClick = { selectedId = document.id },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                document.title,
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                document.summary,
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            } else {
                Text(
                    "Draft for Alpha Francis Tichiwangani · Zimbabwe · soundprint.support@gmail.com",
                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    selectedDocument.sections.forEach { section ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                section.heading,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                section.body,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
                val publicPath = when (selectedDocument.id) {
                    "privacy" -> "privacy"
                    "terms" -> "terms"
                    "pro" -> "pro-terms"
                    "refunds" -> "refunds"
                    "copyright" -> "copyright"
                    "deletion" -> "account-deletion"
                    else -> null
                }
                if (publicPath != null) {
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("https://soundprint.anchorstuds.com/$publicPath"))
                            )
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    ) {
                        Text(if (selectedDocument.id == "deletion") "Open web deletion page" else "Open public web copy")
                    }
                }
            }
        },
        actions = if (selectedDocument == null) {
            listOf(SoundprintTabAction("Close", onDismissRequest, SoundprintTabActionStyle.PRIMARY))
        } else {
            listOf(
                SoundprintTabAction("All policies", { selectedId = null }, SoundprintTabActionStyle.SECONDARY),
                SoundprintTabAction("Close", onDismissRequest, SoundprintTabActionStyle.PRIMARY)
            )
        }
    )
}
