package digital.anchorstudio.soundprint

import android.app.DatePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject

internal enum class GateStep { Welcome, Birthday, Policies, Guardian, Waiting, Local }

internal enum class AccountNotice(val text: String) {
    Policies("Read and accept both policies to continue."),
    Guardian("Guardian approval required."),
    LocalOnly("Accounts aren't available for your age yet."),
    Pending("Guardian approval pending.")
}

internal fun GateStep.backNotice(): AccountNotice? = when (this) {
    GateStep.Policies -> AccountNotice.Policies
    GateStep.Guardian, GateStep.Waiting -> AccountNotice.Guardian
    else -> null
}

internal fun GateStep.birthdayNotice(): AccountNotice? = when (this) {
    GateStep.Guardian -> AccountNotice.Guardian
    GateStep.Local -> AccountNotice.LocalOnly
    else -> null
}

internal fun birthdayRoute(date: LocalDate, today: LocalDate): GateStep {
    require(!date.isAfter(today))
    return when {
        !date.plusYears(18).isAfter(today) -> GateStep.Policies
        !date.plusYears(13).isAfter(today) -> GateStep.Guardian
        else -> GateStep.Local
    }
}

private suspend fun approval(action: String, id: String, child: String = "", guardian: String = ""): String {
    val body = JSONObject().put("action", action).put("request", id)
    if (action == "send") body.put("child", child).put("guardian", guardian)
    val (code, result) = SoundprintSupabase.postFunction("guardian", body.toString())
    check(code == 200)
    return JSONObject(result).getString("state")
}

// Persist only an opaque cancellation handle, never a birthday or address.
class CancelGuardianRequest(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        return try {
            approval("cancel", id)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
    }
}

private fun cancelApproval(context: Context, id: String) {
    WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
        "cancel-guardian-$id", ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<CancelGuardianRequest>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("id" to id)).build())
}

@Composable
private fun RecordArt() {
    val c = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth().height(144.dp)) {
        val u = minOf(1.dp.toPx(), size.width / 300f)
        val r = u * 58
        drawCircle(c.primary.copy(.075f), 71*u)
        for (side in listOf(-1,1)) {
            listOf(15,26,10,17,7,4,8,3).forEachIndexed { i,h ->
                val x = center.x + side * (82 + 9*i) * u
                drawLine(c.primary.copy(.52f-i*.045f), Offset(x,center.y-h*u),Offset(x,center.y+h*u),3*u,StrokeCap.Round)
            }
        }
        drawCircle(Brush.sweepGradient(listOf(c.primary,c.onPrimary,c.primary,c.onPrimary,c.primary)),r)
        drawCircle(c.onPrimary.copy(.25f),r)
        repeat(8) { drawCircle(c.primary.copy(.56f), (28+4*it)*u,style=Stroke(u)) }
        drawCircle(c.primary,24*u)
        drawCircle(c.onPrimary,5*u)
    }
}

// Hold an outstanding request only while the process lives. Re-entering the
// same sign-up after local listening can resume it without keeping the DOB.
private object ListeningReturn {
    var pending: Pair<String,String>? = null
}

@Composable
internal fun AccountAgeGate(account: String, cancel: () -> Unit, local: () -> Unit,
                            finish: (AccountChoices) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val resume = remember { ListeningReturn.pending?.takeIf { it.first.equals(account,true) }?.second }
    var step by remember { mutableStateOf(if (resume == null) GateStep.Welcome else GateStep.Waiting) }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var address by remember { mutableStateOf("") }
    var request by remember { mutableStateOf(resume) }
    var choices by remember { mutableStateOf(AccountChoices()) }
    var sending by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cooldown by remember { mutableIntStateOf(0) }
    var handedOff by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    fun abandon() {
        job?.cancel()
        sending = false
        request?.let {
            cancelApproval(context, it)
            if (ListeningReturn.pending?.second == it) ListeningReturn.pending = null
        }
        request = null
        address = ""
        cooldown = 0
    }
    fun playLocally() {
        SoundprintNotificationCenter.accountFeedback(null)
        local()
    }
    fun back() {
        if (picker) { picker = false; return }
        if (handedOff) return
        val previous = step
        SoundprintNotificationCenter.accountFeedback(previous.backNotice())
        abandon()
        choices = AccountChoices()
        date = null
        when (previous) {
            GateStep.Welcome -> cancel()
            GateStep.Birthday -> step = GateStep.Welcome
            GateStep.Waiting -> step = GateStep.Guardian
            else -> step = GateStep.Birthday
        }
    }
    BackHandler { back() }
    DisposableEffect(Unit) {
        onDispose { if (!handedOff && request != null) abandon() }
    }
    if (picker) {
        DisposableEffect(Unit) {
            val today = LocalDate.now()
            val initial = date ?: today
            val dialog = DatePickerDialog(context, { _, y,m,d ->
                date = LocalDate.of(y,m+1,d).takeUnless { it.isAfter(LocalDate.now()) }
                picker = false
            },initial.year,initial.monthValue-1,initial.dayOfMonth)
            dialog.datePicker.maxDate = System.currentTimeMillis()
            dialog.setOnDismissListener { picker = false }
            dialog.show()
            onDispose { dialog.dismiss() }
        }
    }
    val valid = android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches() &&
        !address.equals(account,true) && address.length <= 254
    fun send() {
        if (!valid || sending || cooldown > 0) return
        val id = request ?: UUID.randomUUID().toString()
        request = id
        sending = true
        job = scope.launch {
            try {
                val result = approval("send", id, account, address)
                ensureActive()
                if (result == "approved") {
                    SoundprintNotificationCenter.accountFeedback(null)
                    step = GateStep.Policies
                } else {
                    check(result == "waiting")
                    cooldown = 60
                    step = GateStep.Waiting
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                SoundprintNotificationCenter.error("Couldn’t send the email", "Check the address and try again in a minute.")
            } finally { sending = false }
        }
    }
    LaunchedEffect(cooldown) { if (cooldown > 0) { delay(1000); cooldown-- } }
    LaunchedEffect(step,request) {
        val id = request ?: return@LaunchedEffect
        if (step != GateStep.Waiting) return@LaunchedEffect
        // A saved request may already have been approved while listening locally.
        var announced = id != resume
        if (announced) SoundprintNotificationCenter.accountFeedback(AccountNotice.Pending)
        while (isActive) {
            val result = try { approval("status", id) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            ensureActive()
            when (result) {
                "waiting" -> if (!announced) {
                    SoundprintNotificationCenter.accountFeedback(AccountNotice.Pending)
                    announced = true
                }
                "approved" -> {
                    SoundprintNotificationCenter.accountFeedback(null)
                    step = GateStep.Policies
                    break
                }
                "expired" -> {
                    SoundprintNotificationCenter.accountFeedback(null)
                    abandon()
                    step = GateStep.Guardian
                    SoundprintNotificationCenter.info("That link has expired. Send a new email.")
                    break
                }
            }
            delay(8000)
        }
    }
    val (title,description) = when (step) {
        GateStep.Welcome -> "Welcome to SoundPrint" to "You can play music on this device without an account."
        GateStep.Birthday -> "When’s your birthday?" to "We need your birthday to set up your account safely"
        GateStep.Policies -> "One last step" to "Read and accept both policies to create your account."
        GateStep.Guardian -> "Ask a parent or guardian to approve your account." to "We’ll email them a link. They can review your request before you sign up."
        GateStep.Waiting -> "Waiting for approval" to "We’ve sent an email. You can still play music on this device while you wait."
        GateStep.Local -> "Your music is here" to "Accounts aren’t available for your age yet. You can still listen on this device."
    }
    val animate = android.animation.ValueAnimator.areAnimatorsEnabled()
    val fade = remember(step,animate) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(step,animate) { if (animate) fade.animateTo(1f,tween(160)) }
    val scroll = rememberScrollState()
    LaunchedEffect(step) { scroll.scrollTo(0) }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
    val viewport = maxHeight
    val gradientHeight = with(LocalDensity.current) { (viewport * .54f).toPx() }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = viewport).background(colors.background)
        .background(Brush.verticalGradient(listOf(colors.primary.copy(.075f),colors.background),endY=gradientHeight.coerceAtLeast(1f)))
        .padding(horizontal=24.dp),
        horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.SpaceBetween) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment=Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=::back,modifier=Modifier.size(48.dp)) { SoundprintIcon(SoundprintIcons.ArrowLeft,"Back") }
            Text("SoundPrint",Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.Bold,textAlign=TextAlign.Center)
            Spacer(Modifier.width(48.dp))
        }
        Column(Modifier.fillMaxWidth().alpha(fade.value).padding(top=36.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            RecordArt()
            Spacer(Modifier.height(32.dp))
            Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                fontSize=30.sp,lineHeight=35.sp,fontWeight=FontWeight.Bold,textAlign=TextAlign.Center,color=colors.onSurface)
            Spacer(Modifier.height(12.dp))
            Text(description, fontSize=16.sp,lineHeight=23.sp,textAlign=TextAlign.Center,color=colors.onSurfaceVariant)
            Spacer(Modifier.height(28.dp))
            when (step) {
                GateStep.Birthday -> SoundprintButton(SoundprintTabAction(
                    date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) ?: "Choose your birthday",
                    { picker=true }),Modifier.fillMaxWidth().semantics { stateDescription = "Date of birth" },adaptive=true)
                GateStep.Policies -> AccountConfirmations(choices) { choices=it }
                GateStep.Guardian, GateStep.Waiting -> if (step == GateStep.Guardian || resume != null && step == GateStep.Waiting)
                    OutlinedTextField(address,{ address=it.trim() },Modifier.fillMaxWidth(),
                        label={Text("Parent or guardian’s email")},singleLine=true,enabled=!sending,
                        leadingIcon={SoundprintIcon(SoundprintIcons.Mail,null)},
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email),
                        colors=soundprintOutlinedFieldColors())
                else -> Unit
            }
        }
        Spacer(Modifier.height(36.dp))
        }
        Column(Modifier.fillMaxWidth()) {
        fun proceed() {
            if (handedOff) return
            when (step) {
                GateStep.Welcome -> step=GateStep.Birthday
                GateStep.Birthday -> date?.let {
                    step=birthdayRoute(it,LocalDate.now())
                    SoundprintNotificationCenter.accountFeedback(step.birthdayNotice())
                    date=null
                }
                GateStep.Policies -> if (choices.complete && !handedOff) {
                    handedOff=true
                    if (ListeningReturn.pending?.second == request) ListeningReturn.pending=null
                    finish(choices.copy(approval=request))
                }
                GateStep.Guardian -> send()
                GateStep.Waiting -> {
                    if (request != null) ListeningReturn.pending=account to requireNotNull(request)
                    handedOff=true
                    playLocally()
                }
                GateStep.Local -> playLocally()
            }
        }
        val primary = when (step) {
            GateStep.Guardian -> if (sending) "Sending…" else "Send approval email"
            GateStep.Policies -> "Create account"
            GateStep.Local -> "Continue without an account"
            GateStep.Waiting -> "Play without an account"
            else -> "Continue"
        }
        val enabled = when (step) {
            GateStep.Birthday -> date!=null
            GateStep.Policies -> choices.complete
            GateStep.Guardian -> valid && !sending
            else -> true
        }
        SoundprintButton(SoundprintTabAction(primary,::proceed,SoundprintTabActionStyle.PRIMARY,enabled),
            Modifier.fillMaxWidth(),adaptive=true)
        if (step==GateStep.Welcome || step==GateStep.Waiting) {
            val waiting=step==GateStep.Waiting
            TextButton(onClick={ if (waiting) send() else playLocally() },
                enabled=!waiting || (valid && cooldown==0 && !sending),
                modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)) {
                Text(if (!waiting) "Play without an account" else if (cooldown>0) "Resend in ${cooldown}s" else "Resend email")
            }
        }
        if (step!=GateStep.Welcome && step!=GateStep.Waiting) Spacer(Modifier.height(52.dp))
        Spacer(Modifier.height(24.dp))
        }
    }
    }
}
