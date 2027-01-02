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
            SoundprintLegalSection("Music analysis and playback", "Mood analysis and TwinSense matching run on your device. SoundPrint stores analysis results, numerical representations of audio and your corrections locally. It does not upload your recordings for these features or for playback. Mood labels describe music and listening patterns. They are not a medical assessment. Google Play delivers the mood scanner with the Play installation."),
            SoundprintLegalSection("What other people can see", "Android playback controls, connected devices, notifications and the lock screen may show track details and artwork. You can adjust notification visibility in Android. SoundPrint stores playlists, favourites and player settings locally. Editing a file can change the original or create a copy. If you share a track or export a backup, the recipient or storage service you select receives a separate copy. Android backup and device transfer may include selected app preferences."),
            SoundprintLegalSection("Signing in", "An account is optional for local listening. It is needed for account recovery, cloud sync and account-linked Pro access. Supabase handles email, authentication credentials, verification codes, account and session identifiers, and sign-in status. If you choose Google sign-in, Google supplies an identity token and may supply your email, name and profile picture. SoundPrint uses profile information to display your username and initial. We use your email for verification, security, recovery and deletion requests. Never send passwords or verification codes to support. We record your agreement to the Terms and acknowledgement of the Privacy Policy with their versions and server timestamps until account deletion. We ask existing account holders once for this version."),
            SoundprintLegalSection("Listening history and cloud sync", "Listening history, cloud sync and routine learning are optional and off by default. Saved choices are preserved. Review them in Settings under Listening & personalization. History records plays, skips, listening times and playback progress. Signed-out history stays on the device. When signed in with history and sync enabled, SoundPrint sends account, event and track identifiers, event type, time, position and duration to Supabase. Sync may run in the background and resume after reconnecting. It lets you restore listening statistics across devices without sending the music itself."),
            SoundprintLegalSection("How recommendations work", "Personal Intelligence uses listening patterns to suggest music, playlists and times to listen. With routine learning, history and cloud sync enabled, signed-in users also sync mood labels, days, hours, start times and session counts. Routine records exclude titles, artists and track identifiers. SoundPrint matches routines to music on your device. You can change Listening history, Learn my listening routines, sync and recommendation settings. To erase saved records, use Manage your data."),
            SoundprintLegalSection("Lyrics and karaoke", "Online searches and requests for word timing can send a search phrase, title, artist, album, track length or provider track ID to LRCLIB, lyrics.ovh or Better Lyrics. If a title is missing, it may come from a file name. Providers receive connection details, including your IP address. Audio is not sent for lyrics. To avoid these requests, use embedded or local lyrics and skip online search and online timing features."),
            SoundprintLegalSection("What lyrics services keep", "LRCLIB says it stores search terms with hit counts separately from account identity and IP address. Its operational logs may include the requested URL. Better Lyrics says it keeps API request logs for up to seven days, then keeps anonymous aggregate statistics. We cannot give a retention period for lyrics.ovh. These independent providers control their logs. Deleting a SoundPrint account does not erase their records."),
            SoundprintLegalSection("Importing music from a link", "If you import an HTTPS link, your device contacts the selected host and any permitted redirect destinations. They receive the requested URL and standard connection details. A URL may contain a private access token. Only use links you trust. You can import local files instead."),
            SoundprintLegalSection("Optional diagnostics", "Share anonymous diagnostics is off by default. When enabled, SoundPrint sends the operation name, duration, type and success or error status to our Cloudflare service to find slow or failing features. This covers operations such as startup, playback, scanning, imports and lyrics searches. The stored measurements include the platform and exclude account and device identifiers, song details, paths and exception text. Cloudflare Workers Analytics Engine retains measurements for three months. Turning the setting off stops future collection."),
            SoundprintLegalSection("Founder Access and Pro", "Supabase stores account-linked access rights and Founder claims so SoundPrint can check and restore Pro features. Founder Access is free. Deleting the account removes the linked entitlement and releases the Founder place. Lifetime means for as long as we offer SoundPrint Pro. If we plan to end it, we will give at least 60 days’ notice where practical."),
            SoundprintLegalSection("Google Play Billing", "Google Play Billing handles checkout for paid Pro access. You give payment details to Google Play. SoundPrint does not receive your full card number or security code. Google Play provides purchase information that can include the product ID, purchase token, order ID, purchase time and status, and any renewal, expiry or refund details. We use these details to verify purchases with Google, grant or restore Pro, prevent fraud and resolve billing questions. We link a purchase to your SoundPrint account using an opaque identifier and store a hash of the purchase token to manage access. Google processes payments under its privacy policy at https://policies.google.com/privacy."),
            SoundprintLegalSection("Purchase records and cancellation", "We keep purchase records for as long as needed to provide access, resolve disputes and meet tax or accounting obligations. After account deletion, we retain only records still needed for those purposes. Google keeps its own transaction records. To stop renewal, open Google Play, select your profile, then Payments and subscriptions, Subscriptions, SoundPrint and Cancel subscription. Uninstalling the app or deleting your SoundPrint account does not cancel renewal."),
            SoundprintLegalSection("Website and support", "Cloudflare serves our policy, recovery and deletion pages. The policy page does not require sign-in. Account pages send the information you enter to Supabase for verification and may use browser storage for authentication. Cloudflare serves the password recovery code directly. The page contacts Supabase to verify the reset link and update your password. If you email support, we receive your address, message and attachments through Gmail. We use them to answer you and retain them while needed to resolve the matter or meet a legal duty."),
            SoundprintLegalSection("Why we use information", "We use information needed to provide requested features, perform account obligations and meet legal duties. Where permitted, we rely on legitimate interests in securing accounts, preventing abuse and keeping services reliable, subject to your rights. We rely on consent for optional diagnostics and where the law requires it. You can withdraw consent without charge. We do not sell personal information or use it for targeted advertising. We may disclose information when required by law or necessary to establish or defend legal claims."),
            SoundprintLegalSection("Processing outside Zimbabwe", "Our primary Supabase database is in London, United Kingdom. Google, Cloudflare, Resend, lyrics providers and hosts you choose may process requests in other countries. Online requests reveal technical details such as IP address, time and client information. Zimbabwe’s Cyber and Data Protection Act requires adequate protection or another permitted basis for international transfers. Contact us to ask about recipients and safeguards."),
            SoundprintLegalSection("Security and retention", "SoundPrint uses encrypted HTTPS connections, authenticated account requests and verification checks for destructive actions. Security systems can record sign-in activity and use a protected representation of an email address to limit repeated reset requests. We retain account information while the account is open and synced records until erased or the account is deleted. Reset timestamps prevent older copies from being uploaded again. They remain linked to the account until deletion. Security logs and residual backups may persist until the provider’s security or backup cycle ends, or longer if legally required. If we close online services, we will give reasonable notice where practical. Your local music stays with you. Your statutory rights and refunds are unaffected."),
            SoundprintLegalSection("Delete selected information", "Open Settings or Account and choose Manage your data. You can also visit https://soundprint.anchorstuds.com/data-deletion to clear account history or routines, or reset your profile. Follow the email verification and confirmation steps. The app also offers local controls for signed-out history, mood analysis, corrections, playlists and favourites. Clear device-only records on each device. New listening can create new records if collection remains enabled."),
            SoundprintLegalSection("Delete your account", "Choose Delete account in Account or visit https://soundprint.anchorstuds.com/account-deletion. Verify your email and confirm permanent deletion. This removes your account and linked active cloud records, subject to the purchase record exceptions above. Signing out or uninstalling alone leaves the account open. Deleting the account does not erase local music, local library records or exported backups. Clear app storage to remove private app data and delete exported copies separately."),
            SoundprintLegalSection("Age and guardian approval", "SoundPrint is for people aged 13 and older. People aged 13 to 17 need approval from a parent or legal guardian to create an account by email or Google. People aged 18 or older can create their own account. Children under 13 cannot create accounts. The app checks the date of birth on the device and does not send it to us. For a teen’s request, Supabase processes the teen’s email and the parent or guardian’s email. Resend delivers a message showing the teen’s email and a private link. The recipient can approve, decline or ignore the request. We store hashes of both addresses and the approval link, a request ID, the policy version and request and approval times. Approval is valid for one sign-up with the same email within 24 hours of the request. We remove the request after use, cancellation, decline or expiry. Short-lived records limit repeated emails and prevent canceled requests from reopening. Email providers may retain delivery logs. A parent or guardian can contact soundprint.support@gmail.com to report an unauthorized account or request deletion."),
            SoundprintLegalSection("Your rights", "You can ask what information we hold, how we obtained it, how we use it and who receives it. You can request access, object to processing, correct misleading or inaccurate information, request deletion and withdraw consent. You may object to direct marketing free of charge. We may need to verify your identity or authority before acting. Email soundprint.support@gmail.com. We aim to respond within 30 days. You may also complain to the Postal and Telecommunications Regulatory Authority of Zimbabwe (POTRAZ), Zimbabwe’s Data Protection Authority, at https://www.potraz.gov.zw/."),
            SoundprintLegalSection("Changes to this policy", "We may change this policy as our features or legal obligations change. We publish updates at https://soundprint.anchorstuds.com/privacy and in SoundPrint under About & Legal. We will identify the effective date, explain material changes and request fresh consent where required."),
        )
    ),
    SoundprintLegalDocument(
        id = "terms",
        title = "Terms of Service",
        summary = "How to use SoundPrint, look after your music and manage your account, Pro access and purchases.",
        sections = listOf(
            SoundprintLegalSection("Who provides SoundPrint", "Alpha Francis Tichiwangani, an independent developer based in Zimbabwe, provides SoundPrint. These terms cover the Android app, related account services and SoundPrint support pages. In these terms, “we” means the publisher and “you” means the person using SoundPrint. Contact us at soundprint.support@gmail.com."),
            SoundprintLegalSection("Your agreement", "Please read these terms before using SoundPrint. By choosing to use the service, you agree to these terms to the extent allowed by law. If you disagree, you can stop using it. You can still request your data, close an account or exercise your legal rights. Agreement to these terms does not replace any separate consent required to process personal information."),
            SoundprintLegalSection("Account choices", "You must be aged 13 or older to use SoundPrint. People aged 13 to 17 need approval from a parent or legal guardian to create an account by email or Google. People aged 18 or older can create their own account. Children under 13 cannot create accounts. You can play local music without an account, including while waiting for approval. Enter your correct date of birth and use your own email. If you are a teen, ask your parent or guardian before providing their email address. Only they may approve your request. Opening the link does not approve it. They must select Approve account within 24 hours. If they decline or the link expires, you cannot create an account with that request. For new and existing accounts, agree to these Terms and acknowledge reading the Privacy Policy."),
            SoundprintLegalSection("Local playback", "SoundPrint plays and organises audio you provide. You can listen locally without creating an account. SoundPrint does not supply a streaming catalogue or grant rights to songs, lyrics or artwork. You keep the rights you already have in your files and edits."),
            SoundprintLegalSection("Imports and sharing", "Use files and direct HTTPS links you are authorised to access. Only download, convert, copy, edit or share material when you have permission or the law allows it. A working link alone does not give that permission. Do not bypass copy protection or use SoundPrint to distribute infringing material. If you share a file or backup, the destination receives a copy that you control separately."),
            SoundprintLegalSection("Edits, deletion and backups", "Check the selected tracks and destination before you confirm. Tag edits can change original files. Conversions can affect quality. Restoring a backup can replace more recent changes. Removing a library entry and deleting a file from storage have different effects. Keep a separate copy of anything you cannot replace. Listening history sync cannot restore missing audio."),
            SoundprintLegalSection("Recommendations and matching", "SoundPrint analyses music on your device. TwinSense helps identify similar or duplicate tracks. Personal Intelligence uses listening patterns for suggestions. Mood labels, matches and recommendations can be wrong. Review the results before changing your library, particularly before deleting a possible duplicate."),
            SoundprintLegalSection("Lyrics and karaoke", "Online searches and timing requests may contact LRCLIB, lyrics.ovh or Better Lyrics. Results can be incomplete, inaccurate or unavailable. Check the match before saving lyrics or applying suggested metadata. Rights in lyrics and artwork belong to their respective owners. A search result does not give you a licence to republish it."),
            SoundprintLegalSection("Connectivity and providers", "Some features depend on your Android version, hardware, permissions, installed components and third-party services. Downloads and sync may use mobile data and incur charges from your provider. Google Play terms apply to your use of the store. Services you access independently may have their own terms. Our obligations to you remain subject to applicable law."),
            SoundprintLegalSection("Account security", "Use an email address you control. Protect your device, passwords, sign-in links and verification codes. Never send a password or code to support. If you suspect someone has used your account, secure the email account, reset your credentials and contact us promptly."),
            SoundprintLegalSection("Listening and sync", "Listening history, cloud sync and routine learning are optional and off by default. Saved choices are preserved. Review them in Settings under Listening & personalization. Signed-in devices may sync listening events and learned routines in the background. You can change these settings or use Manage your data to erase selected records. Turning a setting off may leave previously stored records in place. The Privacy Policy explains the controls, providers and international processing at https://soundprint.anchorstuds.com/privacy."),
            SoundprintLegalSection("Closing your account", "Use Delete account in Account or visit https://soundprint.anchorstuds.com/account-deletion. Verify your email and confirm deletion. This permanently removes the account, its linked cloud records and Founder Access, except for purchase records retained as described in the Privacy Policy. Cancel any subscription separately in Google Play. Signing out or uninstalling does not delete an account. Local files and exported backups must be managed separately. For selected data only, visit https://soundprint.anchorstuds.com/data-deletion."),
            SoundprintLegalSection("Paid Pro access", "SoundPrint uses Google Play Billing for paid Pro access. Viewing a price or tapping a locked feature does not authorise a charge. Founder Access remains free."),
            SoundprintLegalSection("How Founder Access works", "Founder Access is a limited, free offer. Sign in with a verified email and claim a place while the offer is available. A displayed place count can change before your request completes. Access begins when the account service confirms the claim. A failed or pending request does not reserve a place."),
            SoundprintLegalSection("Keeping your access", "A confirmed Founder claim gives that account lifetime Pro access without recurring fees. Use the same account on another device. An internet connection may be needed to check access. Founder Access does not renew or incur charges. Deleting the account releases its place, which someone else can claim. Opening another account does not restore the claim. Lifetime means for as long as we offer SoundPrint Pro. If we plan to end it, we will give at least 60 days’ notice where practical."),
            SoundprintLegalSection("Before you confirm", "Check the features, price, currency, taxes, duration and any trial or renewal terms shown at checkout. You can leave before confirming. Google Play handles payment. Pro access depends on a verified purchase. Keep your receipt and use the same Google Play account when restoring a purchase."),
            SoundprintLegalSection("Payments and renewal", "Google Play handles payment. SoundPrint may verify a purchase with Google to grant or restore access. A one-time purchase does not renew. A subscription marked as auto-renewing continues at the disclosed interval until cancelled. If a trial converts to paid access, the offer will state when charges start and how much you will pay. Cancel before renewal or the trial deadline to avoid the next charge."),
            SoundprintLegalSection("Cancellation and refunds", "For a Google Play subscription, open Google Play, tap your profile, choose Payments and subscriptions, then Subscriptions, select SoundPrint and choose Cancel subscription. Cancel separately before deleting your SoundPrint account. Uninstalling does not cancel a subscription. Ordinarily you keep access through the paid period and cancellation alone does not refund it. Use Google Play’s refund process or contact us with the order reference. Store rules cannot remove mandatory legal remedies."),
            SoundprintLegalSection("Zimbabwean consumer rights", "Where section 53 of Zimbabwe’s Consumer Protection Act applies, you may cancel an electronic transaction without giving a reason or paying a penalty within seven days after receiving the goods or concluding the agreement, as applicable. A payment covered by that right must be refunded in full within fourteen days of cancellation. Email us to exercise this right. Other statutory rights remain available."),
            SoundprintLegalSection("Permission to use the app", "We grant you a limited, non-exclusive licence to install and use SoundPrint on compatible devices you control, subject to these terms and applicable store rules. We and our licensors retain rights in the software and branding. Third-party and open-source components remain subject to their own licences. Nothing here restricts rights those licences or applicable law give you."),
            SoundprintLegalSection("Protecting the service", "Do not impersonate others, access another person’s account without permission, interfere with the service, evade access checks or manipulate Founder claims or purchases. Do not resell account access or distribute modified copies as official SoundPrint releases. Report suspected abuse or a security issue privately to support."),
            SoundprintLegalSection("Interruptions and restrictions", "Maintenance, outages or provider changes may interrupt online features. We may restrict affected access where reasonably necessary to prevent abuse, protect accounts or comply with law. Where lawful and practical, we will explain the reason and give you a way to challenge the decision. Contact support if an access check fails or you believe a restriction is mistaken. If we close online services, we will give reasonable notice where practical. Your local music stays with you. Your statutory rights and refunds are unaffected."),
            SoundprintLegalSection("Quality and responsibility", "We are responsible for providing SoundPrint with the care and quality required by law. No software works on every device or can guarantee every match, edit or recovery. If something goes wrong, contact us so we can investigate. To the extent the law allows, we are not liable for indirect losses or for lost files where reasonable backups would have prevented the loss. Nothing here excludes liability that law does not allow us to exclude or limits a mandatory right to repair, replacement, refund, compensation or another remedy."),
            SoundprintLegalSection("Questions and complaints", "Email soundprint.support@gmail.com with the feature, app version, what happened and the outcome you seek. For a rights complaint, identify the material, your rights and how we can reach you. Do not include private library backups, payment credentials or verification codes. You may also approach the Consumer Protection Commission in Zimbabwe, another competent regulator or a court with jurisdiction."),
            SoundprintLegalSection("Applicable law", "Zimbabwean law governs these terms, subject to mandatory protections in your place of residence. You may use any forum available to you by law. If a provision cannot be enforced, the remaining provisions continue to apply to the extent permitted by law."),
            SoundprintLegalSection("Changes to these terms", "We may update these terms as SoundPrint or the law changes. We will publish the effective date at https://soundprint.anchorstuds.com/terms and in About & Legal. We will give reasonable advance notice of material changes where practical and seek agreement when required. Changes do not retrospectively remove accrued rights or convert free access into a paid commitment. You can save or print this page for your records."),
        )
    ),
    SoundprintLegalDocument(
        id = "pro",
        title = "Pro and Founder Access Terms",
        summary = "How paid Pro purchases and free Founder Access work.",
        sections = listOf(
            SoundprintLegalSection("Getting Pro", "Google Play Billing handles paid Pro purchases. The offer shows the included features, price and duration. Sign in before buying. To restore lifetime access, use the original Soundprint and Google Play accounts. Deleting your Soundprint account removes its linked entitlement. Founder Access is a separate free offer. Lifetime means for as long as we offer SoundPrint Pro. If we plan to end it, we will give at least 60 days’ notice where practical."),
            SoundprintLegalSection("Founder Access", "Founder Access is a free, limited offer for eligible accounts while spots remain. The app displays current eligibility and availability. A verified account email is required to claim it. If an account successfully claims Founder Access, the account receives the lifetime Pro entitlement described in the app. Deleting that account releases the Founder spot back to the available pool."),
            SoundprintLegalSection("Account and feature access", "Founder Access is linked to the account that claimed it. Keep access to that account to use the entitlement. Pro features may depend on compatible devices, Android permissions, or third-party services. The app's current feature descriptions show what is available."),
            SoundprintLegalSection("Renewal and cancellation", "One-time purchases do not renew. Auto-renewing plans continue at the interval shown at checkout until cancelled. Cancel in Google Play under Payments and subscriptions, then Subscriptions. Cancel before a trial ends to avoid the first charge. See Refunds and Cancellation for refund options."),
        )
    ),
    SoundprintLegalDocument(
        id = "refunds",
        title = "Refunds and Cancellation",
        summary = "How to stop renewal or request a refund through Google Play.",
        sections = listOf(
            SoundprintLegalSection("Cancel a subscription", "For a subscription purchased through Google Play Billing, open Google Play with the purchasing account. Tap your profile, then Payments and subscriptions, Subscriptions, SoundPrint and Cancel subscription. Follow the prompts. Cancel before the next billing date or trial deadline. Uninstalling SoundPrint or deleting your account does not cancel billing. One-time purchases and free Founder Access do not renew."),
            SoundprintLegalSection("Request a refund", "Cancellation normally leaves access in place until the paid period ends and does not automatically refund earlier charges. Request a refund through Google Play at https://support.google.com/googleplay/answer/2479637 or email us. Eligibility depends on the purchase, timing and applicable law. A refund may end the corresponding paid access. Your statutory rights, including the Zimbabwean cancellation rights described in the Terms of Service where applicable, remain intact."),
            SoundprintLegalSection("Contact", "For a question about a SoundPrint purchase, contact soundprint.support@gmail.com and include the store order reference. Do not send payment-card numbers or passwords."),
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
            SoundprintLegalSection("In-app deletion", "Open Account in Soundprint, choose Delete account, verify the account email with the six-digit code, and type SOUNDPRINT/DELETE. Successful deletion permanently removes the signed-in account and its linked cloud records. Your local audio files and local library are not deleted. Cancel any subscription separately in Google Play before deleting your account. Google keeps its own purchase records."),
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

internal val termsChapters = listOf(
    "Using SoundPrint" to 0..2,
    "Your music and files" to 3..5,
    "Analysis and online tools" to 6..8,
    "Accounts and privacy" to 9..11,
    "Pro and Founder Access" to 12..14,
    "Purchases and refunds" to 15..18,
    "Fair use and service access" to 19..21,
    "Your rights and support" to 22..25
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
internal fun SoundprintPolicyCenter(initialId: String? = null, onDismissRequest: () -> Unit) {
    var selectedId by rememberSaveable(initialId) { mutableStateOf<String?>(initialId) }
    var chapterIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val document = soundprintLegalDocuments.firstOrNull { it.id == selectedId }
    val chapters = when (document?.id) {
        "privacy" -> privacyChapters
        "terms" -> termsChapters
        else -> emptyList()
    }
    val chapter = chapterIndex?.let { chapters.getOrNull(it) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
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
                chapter != null -> "${document?.title} · Section ${(chapterIndex ?: 0) + 1} of ${chapters.size}"
                chapters.isNotEmpty() -> "Effective 2 January 2027"
                document != null -> "Effective 2 January 2027"
                else -> "SoundPrint policies"
            },
            icon = if (chapters.isNotEmpty()) SoundprintIcons.ShieldCheck else null,
            context = SoundprintTabContext.SETTINGS,
            onDismissRequest = onDismissRequest,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (document == null) {
                        soundprintLegalDocuments.forEach { item ->
                            PolicyRow(item.title, item.summary) { selectedId = item.id }
                        }
                    } else {
                        if (chapters.isNotEmpty() && chapter == null) {
                            Text(document.summary, Modifier.padding(bottom = 8.dp),
                                color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
                            chapters.forEachIndexed { index, (title, _) ->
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
                            if (chapter != null && next in chapters.indices) {
                                PolicyRow("Next · ${chapters[next].first}") { chapterIndex = next }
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
