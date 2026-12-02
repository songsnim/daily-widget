package dev.daily.widget

import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.net.Uri
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ColorFilter
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.LocalAppWidgetOptions
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private const val BED_CUTOFF_HOUR = 18
val HABITS = listOf("독서", "운동", "금주")

// 취침 belongs to the next day's note so the dashboard can compute 기상 - 취침 within one note.
fun dateFor(key: String, now: LocalDateTime): LocalDate =
    if (key == "취침" && now.hour >= BED_CUTOFF_HOUR) now.toLocalDate().plusDays(1) else now.toLocalDate()

class DailyWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        Store.refresh(context)
        provideContent {
            val s by Store.state.collectAsState()
            val flash by Store.flash.collectAsState()
            s?.let { Content(it, flash) }
        }
    }
}

class DailyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = DailyWidget()
}

private val KEY = ActionParameters.Key<String>("key")
private val VALUE = ActionParameters.Key<String>("value")
private val PERIOD = ActionParameters.Key<String>("period")
private val INDEX = ActionParameters.Key<Int>("index")
private val CHECKED = ActionParameters.Key<Boolean>("checked")
private val DELTA = ActionParameters.Key<Long>("delta")

class RecordAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[KEY] ?: return
        val now = LocalDateTime.now()
        val value = parameters[VALUE] ?: now.format(DateTimeFormatter.ofPattern("HH:mm"))
        val before = score()
        // Times land in a note that depends on the clock (취침 after 18:00 -> tomorrow), so say where.
        val job = Store.setProp(context, key, value, Store.dateFor(key, now), announce = parameters[VALUE] == null)
        val gain = score() - before
        Haptic.tap(context, gain > 0)
        flash(context, gain)
        job.join()
    }
}

private fun score() = Store.state.value?.score ?: 0.0

// Glance can't animate, so a 평가 gain is a brief blue "+N" flash on the 평가 cell.
private suspend fun flash(context: Context, gain: Double) {
    if (gain <= 0) return
    Store.flash.value = "+${Score.format(gain)}"
    DailyWidget().updateAll(context)
    delay(1500)
    Store.flash.value = null
    DailyWidget().updateAll(context)
}

class ShiftAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Haptic.tap(context, false)
        Store.shift(context, parameters[DELTA] ?: return)
        DailyWidget().updateAll(context)
    }
}

class GoalToggleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val target = parameters[PERIOD] ?: return
        val i = parameters[INDEX] ?: return
        val checked = parameters[CHECKED] ?: return
        val period = Period.entries.firstOrNull { it.name == target }
        val list: Checklist = if (target == GoalSheetActivity.TODAY) Todos else if (period == null) Backlog else Goals
        val toggle = { text: String -> list.parse(text).getOrNull(i)?.let { list.set(text, i, it.check(checked)) } ?: text }
        Haptic.tap(context, checked)
        if (target == GoalSheetActivity.TODAY) {
            val day = Store.state.value?.day ?: return
            val before = score()
            val job = Store.editTodos(context, day, toggle)
            flash(context, score() - before)
            job.join()
            return
        }
        (if (period == null) Store.editBacklog(context, toggle) else Store.editGoals(context, period, toggle)).join()
    }
}

// value == null records the current time.
private fun record(key: String, value: String? = null): Action = actionRunCallback<RecordAction>(
    if (value == null) actionParametersOf(KEY to key) else actionParametersOf(KEY to key, VALUE to value)
)

// target: a Period name, GoalSheetActivity.BACKLOG or GoalSheetActivity.TODAY.
private fun toggleItem(target: String, i: Int, checked: Boolean): Action = actionRunCallback<GoalToggleAction>(
    actionParametersOf(PERIOD to target, INDEX to i, CHECKED to checked)
)

// Completing taps play their reward in FxActivity, which also records them. `cell` is the tapped cell's
// widget-space rect; with the launcher's screen bounds for it, FxActivity maps the habit cells on screen.
private fun fx(ctx: Context, geo: Geo, cell: FloatArray, kind: String, key: String = "", index: Int = -1) =
    Intent(ctx, FxActivity::class.java)
        .setData(Uri.parse("daily://fx/$kind/${Uri.encode(key)}/$index"))
        .putExtra(FxActivity.KIND, kind)
        .putExtra(FxActivity.KEY, key)
        .putExtra(FxActivity.INDEX, index)
        .putExtra(FxActivity.CELL, cell)
        .putExtra(FxActivity.RATIO, geo.ratio)
        .putExtra(FxActivity.HABITS, HABITS.indices.flatMap { geo.habit(it).asList() }.toFloatArray())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

// Tap target for fx intents, laid over the cell. Glance only makes immutable PendingIntents, and the launcher
// can stamp the tapped view's screen rect (Intent.sourceBounds) only onto mutable ones, so these taps go
// through a raw RemoteViews with our own mutable PendingIntent (explicit component, so that's allowed).
@Composable
private fun FxHit(intent: Intent, cell: Boolean) {
    val ctx = LocalContext.current
    val rv = RemoteViews(ctx.packageName, if (cell) R.layout.fx_hit_cell else R.layout.fx_hit)
    rv.setOnClickPendingIntent(R.id.hit, PendingIntent.getActivity(ctx, 0, intent,
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    AndroidRemoteViews(rv, GlanceModifier.fillMaxSize())
}

private fun obsidian(path: String) = Intent(
    Intent.ACTION_VIEW, Uri.parse("obsidian://open?vault=${Uri.encode(Vault.NAME)}&file=${Uri.encode(path)}"),
).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

// day: the date for TODAY's list.
private fun listSheet(ctx: Context, target: String, focusAdd: Boolean = false, day: LocalDate? = null): Action = actionStartActivity(
    Intent(ctx, GoalSheetActivity::class.java)
        .setData(Uri.parse("daily://list/$target/$focusAdd/$day"))
        .putExtra(GoalSheetActivity.PERIOD, target)
        .putExtra(GoalSheetActivity.FOCUS_ADD, focusAdd)
        .putExtra(GoalSheetActivity.DAY, day?.toString())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
)

private fun open(ctx: Context, cls: Class<*>, extra: String, value: String, date: LocalDate? = null): Action = actionStartActivity(
    Intent(ctx, cls)
        .setData(Uri.parse("daily://${cls.simpleName}/${Uri.encode(value)}/$date"))
        .putExtra(extra, value)
        .putExtra(SheetActivity.DATE, date?.toString())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
)

// Dark palette in the spirit of Toss: near-black base, grey surfaces, one blue accent.
private val BASE = Color(0xFF17171C)
private val SURFACE = Color(0xFF2C2C35)
private val BLUE = ColorProvider(Color(0xFF3182F6))
private val BOX = Color(0xFF4E4E57)
private val TEXT = ColorProvider(Color(0xFFFFFFFF))
private val SUB = ColorProvider(Color(0xFF9E9EA4))
private val FAINT = ColorProvider(Color(0xFF6B6B73))
private val METER = ColorProvider(Color(0x14FFFFFF))
private val BUBBLE = ColorProvider(Color(0xFFDCE8FF))

private enum class Tone { VALUE, CTA, EMPTY }

// One UI lays a widget out larger than it shows it and scales it down (hsResizeRatio ~0.71 for 5x3),
// so plain dp/sp come out small. Sizes here are written for the 362dp-wide mockup and scaled to the real
// width, which keeps the proportions tuned on the comparison page. A shorter-than-mockup widget scales
// by height instead so everything still fits; extra height goes to the goals box.
private const val MOCK_WIDTH = 362f
private const val MOCK_MIN_HEIGHT = 260f

// Widget-space rects (x, y, w, h in dp) mirroring Scaled's layout, for the cells that open FxActivity
// and for placing the "+N" bubbles. Keep in step with the layout below.
// `ratio`: One UI's hsResizeRatio, how much the launcher shrinks the laid-out widget on screen. sourceBounds
// carries the cell's on-screen corner but its unscaled width, so FxActivity needs this to get the real scale.
private class Geo(private val w: Float, h: Float, val ratio: Float = 1f) {
    val s = minOf(w / MOCK_WIDTH, h / MOCK_MIN_HEIGHT)
    private val bottomY = h - 109 * s // padding 6 + bottom row 103
    fun value(i: Int): FloatArray { val cw = (w - 28 * s) / 5; return floatArrayOf(6 * s + i * (cw + 4 * s), 6 * s, cw, 53 * s) }
    fun habit(i: Int): FloatArray { val hh = 95 * s / 3; return floatArrayOf(6 * s, bottomY + i * (hh + 4 * s), 40 * s, hh) }
    fun goal(k: Int): FloatArray { val rh = (bottomY - 71 * s) / 3; return floatArrayOf(50 * s, 65 * s + k * rh, 37 * s, rh) }
    // Row k of today's list: the cell spans x 50..w-48 and two habit rows plus a gap, inset 1dp top and bottom.
    fun todo(k: Int): FloatArray { val rh = (95 * s / 3 * 2 + 2 * s) / 3; return floatArrayOf(50 * s, bottomY + s + k * rh, w - 98 * s, rh) }
}

private val LocalGeo = staticCompositionLocalOf { Geo(MOCK_WIDTH, MOCK_MIN_HEIGHT) }
private val Int.d: Dp @Composable get() = (this * LocalGeo.current.s).dp
private val Int.s: TextUnit @Composable get() = (this * LocalGeo.current.s).sp

@Composable
private fun Content(s: State, flash: String?) {
    val size = LocalSize.current
    val ratio = (LocalAppWidgetOptions.current.get("hsResizeRatio") as? Number)?.toFloat()?.takeIf { it > 0f } ?: 1f
    CompositionLocalProvider(LocalGeo provides Geo(size.width.value, size.height.value, ratio)) {
        Box(GlanceModifier.fillMaxSize()) {
            Scaled(s, flash)
            Bubbles(s)
        }
    }
}

@Composable
private fun Scaled(s: State, flash: String?) {
    val ctx = LocalContext.current
    val opacity = 1f - s.transparency / 100f
    val base = ColorProvider(BASE.copy(alpha = opacity))
    // Fully transparent means no fill at all, like One UI's own widgets; blue fills stay for done states.
    val surface = ColorProvider(SURFACE.copy(alpha = opacity))
    // Dark grey boxes vanish on the wallpaper once their surface is gone; lighten them toward a white veil.
    val box = ColorProvider(lerp(BOX, Color.White.copy(alpha = 0.35f), 1f - opacity))

    Column(GlanceModifier.fillMaxSize().background(base).cornerRadius(20.d).padding(6.d)) {
        if (s.problem != null) {
            Cell("설정", s.problem, Tone.VALUE, actionStartActivity<MainActivity>(), surface, GlanceModifier.fillMaxSize())
            return@Column
        }
        // 5x3 (~271dp): values 53 | goals (rest, ~95) | habits + today + backlog 103.
        Row(GlanceModifier.fillMaxWidth().height(53.d)) { Values(ctx, s, flash, surface) }
        Spacer(GlanceModifier.height(4.d))
        Bordered(surface, GlanceModifier.fillMaxWidth().defaultWeight()) {
            Column(GlanceModifier.fillMaxSize().padding(horizontal = 4.d, vertical = 2.d)) {
                Period.entries.forEachIndexed { k, p -> GoalRow(ctx, k, p, s.goals(p), s.today, box, GlanceModifier.defaultWeight()) }
            }
        }
        Spacer(GlanceModifier.height(4.d))
        Row(GlanceModifier.fillMaxWidth().height(103.d)) {
            // Three equal rows: habits down the left (40dp, as narrow as two 15sp letters allow), today's todos
            // over two rows beside the journal button, the backlog line and day arrows on the third. Every checkbox
            // centre sits at x=68dp.
            Column(GlanceModifier.width(40.d).fillMaxHeight()) { Habits(ctx, s, surface) }
            Spacer(GlanceModifier.width(4.d))
            val row = (95f / 3 * LocalGeo.current.s).dp
            Column(GlanceModifier.defaultWeight().fillMaxHeight()) {
                Row(GlanceModifier.fillMaxWidth().height(row * 2 + 4.d)) {
                    TodayList(ctx, s, box, surface, GlanceModifier.defaultWeight().fillMaxHeight())
                    Spacer(GlanceModifier.width(4.d))
                    // Journal on top (blue once the day has an entry), fleeting note capture below.
                    val written = Journal.get(s.note(Vault.daily(s.day))).isNotEmpty()
                    Column(GlanceModifier.width(38.d).fillMaxHeight()) {
                        Bordered(surface, GlanceModifier.fillMaxWidth().defaultWeight(),
                            open(ctx, JournalSheetActivity::class.java, JournalSheetActivity.DATE, s.day.toString(), s.day)) {
                            Text("✎", style = TextStyle(color = if (written) BLUE else SUB, fontSize = 16.s, fontWeight = FontWeight.Bold))
                        }
                        Spacer(GlanceModifier.height(4.d))
                        Bordered(surface, GlanceModifier.fillMaxWidth().defaultWeight(),
                            open(ctx, FleetingSheetActivity::class.java, "", "")) {
                            Image(ImageProvider(R.drawable.ic_memo), "Fleeting note", GlanceModifier.size(16.d),
                                colorFilter = ColorFilter.tint(SUB))
                        }
                    }
                }
                Spacer(GlanceModifier.height(4.d))
                Row(GlanceModifier.fillMaxWidth().height(row)) {
                    BacklogRow(ctx, s.backlog, box, surface, GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.d))
                    DayNav(surface)
                }
            }
        }
    }
}

// "+N" bubbles: what tapping an open habit, 기상 or Big3 would add to today's 평가 right now. They float on their
// own layer over the cell's corner, spilling past its edge, and take no clicks, so taps reach the cells below.
@Composable
private fun Bubbles(s: State) {
    if (s.problem != null || s.day != s.today) return
    val geo = LocalGeo.current
    val sc = geo.s
    // Over a cell's top-right corner, as in Geo's cell rects.
    fun corner(r: FloatArray) = r[0] + r[2] - 21 * sc to maxOf(0f, r[1] - 7 * sc)
    val at = mutableListOf<Pair<Pair<Float, Float>, Double>>()
    HABITS.forEachIndexed { i, key -> at += corner(geo.habit(i)) to s.gain(key) }
    if (Frontmatter.time(s.props["기상"]) == null) at += corner(geo.value(1)) to s.gain("기상")
    // Big3 rows: at the list's right end, poking out over the journal button.
    shownTodos(s).forEachIndexed { k, (_, item) ->
        if (item.big && !item.checked) geo.todo(k).let { r -> at += (r[0] + r[2] - 20 * sc to r[1] + r[3] / 2 - 8 * sc) to s.gain("Big3") }
    }
    at.filter { it.second > 0 }.forEach { (xy, gain) ->
        Box(GlanceModifier.fillMaxSize().padding(start = xy.first.dp, top = xy.second.dp)) {
            Box(GlanceModifier.width(32.d).height(19.d).background(ImageProvider(R.drawable.bubble))) {
                Box(GlanceModifier.width(32.d).height(16.d), contentAlignment = Alignment.Center) {
                    Text("+${Score.format(gain)}", maxLines = 1,
                        style = TextStyle(color = BUBBLE, fontSize = 10.s, fontWeight = FontWeight.Bold))
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Habits(ctx: Context, s: State, surface: ColorProvider) {
    val props = s.props
    // Fill colour alone says done; no value text, so the label gets the space.
    HABITS.forEachIndexed { i, key ->
        if (i > 0) Spacer(GlanceModifier.height(4.d))
        val done = props[key] == "true"
        val geo = LocalGeo.current
        Toggle(key, done, if (done) record(key, "false") else null, surface, GlanceModifier.fillMaxWidth().defaultWeight(),
            hit = if (done) null else fx(ctx, geo, geo.habit(i), FxActivity.HABIT, key))
    }
}

@Composable
private fun RowScope.Values(ctx: Context, s: State, flash: String?, surface: ColorProvider) {
    val props = s.props
    val geo = LocalGeo.current
    // Empty time cell: one tap records now, so it says "기록". Recorded: open the sheet so a stray tap never overwrites.
    // Browsing another day: "now" means nothing there, so always the sheet, and the first caption names the day.
    val browsing = s.day != s.today
    val sheetDate = if (browsing) s.day else null
    // Night in order: 취침, then 기상 (browsing names the day on its caption), then 수면 between the two.
    val bed = s.bed
    Cell("취침", bed ?: "기록", if (bed != null) Tone.VALUE else Tone.CTA,
        if (bed == null && !browsing) null else open(ctx, SheetActivity::class.java, SheetActivity.KEY, "취침", sheetDate),
        surface, GlanceModifier.defaultWeight(),
        hit = if (bed == null && !browsing) fx(ctx, geo, geo.value(0), FxActivity.BED) else null)
    Spacer(GlanceModifier.width(4.d))
    val wake = Frontmatter.time(props["기상"])
    Cell(if (browsing) "${s.day.monthValue}/${s.day.dayOfMonth} 기상" else "오늘 기상", wake ?: "기록",
        if (wake != null) Tone.VALUE else Tone.CTA,
        if (wake == null && !browsing) null else open(ctx, SheetActivity::class.java, SheetActivity.KEY, "기상", sheetDate),
        surface, GlanceModifier.defaultWeight(), captionColor = if (browsing) BLUE else SUB,
        hit = if (wake == null && !browsing) fx(ctx, geo, geo.value(1), FxActivity.WAKE) else null)
    Spacer(GlanceModifier.width(4.d))
    // 수면 = last night's 취침 to this morning's 기상; fills in the moment 기상 is recorded.
    val sleep = Score.sleep(props)
    Cell("수면", sleep?.let { "${it / 60}:%02d".format(it % 60) } ?: "—",
        if (sleep != null) Tone.VALUE else Tone.EMPTY, null, surface, GlanceModifier.defaultWeight())
    Spacer(GlanceModifier.width(4.d))
    // Opens Digital Wellbeing's dashboard; the note is the fallback where it isn't installed.
    val wellbeing = ctx.packageManager.getLaunchIntentForPackage(ScreenTime.WELLBEING) ?: obsidian("${Vault.DAYS}/${Vault.name(s.day)}")
    val screen = s.screenMinutes
    Cell("스크린", screen?.let { "${it / 60}:%02d".format(it % 60) } ?: "권한", if (screen != null) Tone.VALUE else Tone.CTA,
        if (screen != null) actionStartActivity(wellbeing) else actionStartActivity<MainActivity>(), surface,
        GlanceModifier.defaultWeight())
    Spacer(GlanceModifier.width(4.d))
    // Computed live (today's screen time so far); tapping opens the breakdown.
    Cell(flash ?: "평가", Score.format(s.score), Tone.VALUE,
        open(ctx, ScoreSheetActivity::class.java, ScoreSheetActivity.DATE, s.day.toString()), surface,
        GlanceModifier.defaultWeight(), captionColor = if (flash != null) TEXT else SUB, lit = flash != null,
        meter = (s.score / Score.MAX).toFloat())
}

// One period per row, like life-dashboard's collapsed mobile preview: the first non-blank goal with a live checkbox.
@Composable
private fun GoalRow(ctx: Context, k: Int, p: Period, goals: List<Goal>?, today: LocalDate, box: ColorProvider, modifier: GlanceModifier) {
    val sheet = listSheet(ctx, p.name)
    // Same split as the backlog: box toggles, text edits. The label opens the note itself once it exists.
    val label = if (goals != null) actionStartActivity(obsidian("${p.folder}/${p.name(today)}")) else sheet
    // The top unfinished goal; the top finished one only once every goal is done, checked and struck through.
    val i = goals?.indexOfFirst { it.text.isNotEmpty() && !it.checked }?.takeIf { it >= 0 }
        ?: goals?.indexOfFirst { it.text.isNotEmpty() } ?: -1
    val goal = goals?.getOrNull(i)
    val real = goals.orEmpty().filter { it.text.isNotEmpty() }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(GlanceModifier.fillMaxHeight().clickable(label), verticalAlignment = Alignment.CenterVertically) { Label(p) }
        if (goal == null) {
            Row(GlanceModifier.fillMaxSize().clickable(sheet), verticalAlignment = Alignment.CenterVertically) {
                Text("목표를 추가해 보세요", maxLines = 1, style = TextStyle(color = FAINT, fontSize = 12.s))
            }
            return@Row
        }
        val geo = LocalGeo.current
        // Box pushed in 9dp so its centre lines up with the todo and backlog circles below (x=68dp).
        CheckArea(37.d, 9.d, if (goal.checked) toggleItem(p.name, i, false) else null,
            if (goal.checked) null else fx(ctx, geo, geo.goal(k), FxActivity.GOAL, p.name, i)) {
            Box(GlanceModifier.size(18.d).background(if (goal.checked) BLUE else box).cornerRadius(5.d)) {}
        }
        Row(GlanceModifier.defaultWeight().fillMaxHeight().clickable(sheet), verticalAlignment = Alignment.CenterVertically) {
            Text(goal.text, maxLines = 1, modifier = GlanceModifier.defaultWeight(), style = TextStyle(
                color = if (goal.checked) SUB else TEXT, fontSize = 12.s,
                textDecoration = if (goal.checked) TextDecoration.LineThrough else TextDecoration.None))
            Text("${real.count { it.checked }}/${real.size}", maxLines = 1,
                modifier = GlanceModifier.padding(start = 8.d, end = 8.d),
                style = TextStyle(color = SUB, fontSize = 12.s))
        }
    }
}

// A checkbox's tap area, `width` wide (Geo.goal/task) with the box `start` in: the area itself takes a Glance
// `action`, or an FxHit is laid over it. Fixed width, since a fill-size FxHit would otherwise widen it.
@Composable
private fun CheckArea(width: Dp, start: Dp, action: Action?, hit: Intent?, content: @Composable () -> Unit) {
    Box(GlanceModifier.width(width).fillMaxHeight()) {
        val area = GlanceModifier.fillMaxSize().padding(start = start)
        Box(if (action != null) area.clickable(action) else area, contentAlignment = Alignment.CenterStart) { content() }
        if (hit != null) FxHit(hit, cell = false)
    }
}

@Composable
private fun Label(p: Period) {
    Text(p.label, maxLines = 1, modifier = GlanceModifier.width(40.d).padding(start = 8.d),
        style = TextStyle(color = SUB, fontSize = 12.s))
}

// The day's next three undone todos, unfinished Big3 first. Done ones leave the widget (the sheet keeps them),
// letting the next todo up. Big3 (0.5 평가 each) get a square box, other todos a circle.
@Composable
private fun TodayList(ctx: Context, s: State, box: ColorProvider, surface: ColorProvider, modifier: GlanceModifier) {
    val open = listSheet(ctx, GoalSheetActivity.TODAY, day = s.day)
    val add = listSheet(ctx, GoalSheetActivity.TODAY, focusAdd = true, day = s.day)
    val shown = shownTodos(s)
    Bordered(surface, modifier) {
        Column(GlanceModifier.fillMaxSize().padding(vertical = 1.d)) {
            if (shown.isEmpty()) {
                Row(GlanceModifier.fillMaxSize().clickable(add), verticalAlignment = Alignment.CenterVertically) {
                    Text("오늘 할 일을 정해 보세요", maxLines = 1,
                        modifier = GlanceModifier.padding(start = 12.d), style = TextStyle(color = FAINT, fontSize = 13.s))
                }
                return@Column
            }
            shown.forEach { (i, item) ->
                Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    CheckArea(34.d, 10.d, toggleItem(GoalSheetActivity.TODAY, i, !item.checked), null) {
                        Box(GlanceModifier.size(16.d).background(if (item.checked) BLUE else box)
                            .cornerRadius(if (item.big) 4.d else 8.d)) {}
                    }
                    Text(item.text, maxLines = 1, modifier = GlanceModifier.defaultWeight().clickable(open), style = TextStyle(
                        color = if (item.checked) SUB else TEXT, fontSize = 13.s,
                        fontWeight = if (item.big && !item.checked) FontWeight.Bold else FontWeight.Normal,
                        textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None))
                }
            }
            // Free rows keep their height and add a todo when tapped.
            repeat(Score.TODOS - shown.size) { Box(GlanceModifier.fillMaxWidth().defaultWeight().clickable(add)) {} }
        }
    }
}

// Done ones only fill rows nothing undone needs, checked and struck through.
private fun shownTodos(s: State): List<IndexedValue<Goal>> {
    val real = s.todos.withIndex().filter { it.value.text.isNotEmpty() }
    return (real.filter { !it.value.checked }.bigFirst() + real.filter { it.value.checked }).take(Score.TODOS)
}

// The backlog as one line: its top undone item (checked off quietly, no reward) and how many wait behind it.
@Composable
private fun BacklogRow(ctx: Context, items: List<Goal>, box: ColorProvider, surface: ColorProvider, modifier: GlanceModifier) {
    val open = listSheet(ctx, GoalSheetActivity.BACKLOG)
    val undone = items.withIndex().filter { !it.value.checked && it.value.text.isNotEmpty() }
    val first = undone.firstOrNull()
    Bordered(surface, modifier.fillMaxHeight()) {
        Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (first == null) {
                Row(GlanceModifier.fillMaxSize().clickable(listSheet(ctx, GoalSheetActivity.BACKLOG, focusAdd = true)),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("백로그 비어 있음", maxLines = 1, modifier = GlanceModifier.padding(start = 12.d),
                        style = TextStyle(color = FAINT, fontSize = 12.s))
                }
                return@Row
            }
            CheckArea(34.d, 10.d, toggleItem(GoalSheetActivity.BACKLOG, first.index, true), null) {
                Box(GlanceModifier.size(16.d).background(box).cornerRadius(8.d)) {}
            }
            Text(first.value.text, maxLines = 1, modifier = GlanceModifier.defaultWeight().clickable(open),
                style = TextStyle(color = SUB, fontSize = 12.s))
            if (undone.size > 1) Text("+${undone.size - 1}", maxLines = 1,
                modifier = GlanceModifier.padding(start = 6.d, end = 10.d).clickable(open),
                style = TextStyle(color = FAINT, fontSize = 12.s))
        }
    }
}

// Previous / next day as the two halves of one small cell; the shown day is named on the 기상 caption.
@Composable
private fun DayNav(surface: ColorProvider) {
    Bordered(surface, GlanceModifier.width(38.d).fillMaxHeight()) {
        Row(GlanceModifier.fillMaxSize()) {
            listOf("‹" to -1L, "›" to 1L).forEach { (arrow, delta) ->
                Box(GlanceModifier.defaultWeight().fillMaxHeight()
                    .clickable(actionRunCallback<ShiftAction>(actionParametersOf(DELTA to delta))),
                    contentAlignment = Alignment.Center) {
                    Text(arrow, style = TextStyle(color = SUB, fontSize = 15.s, fontWeight = FontWeight.Bold))
                }
            }
        }
    }
}

// Glance has no border modifier: a hollow stroke drawable (so a transparent `bg` stays see-through, One UI-style)
// laid over the fill. Fill, ring and the press ripple share this one box and its 14dp outline, so their
// corners always agree. A filled (done) cell drops the ring; the fill alone carries state.
@Composable
// `hit` (an fx intent) replaces `action` for reward taps; see FxHit.
private fun Bordered(bg: ColorProvider, modifier: GlanceModifier, action: Action? = null, ring: Boolean = true,
                     hit: Intent? = null, content: @Composable () -> Unit) {
    val box = modifier.background(bg).cornerRadius(CELL_RADIUS)
    Box(if (action != null) box.clickable(action) else box) {
        Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
        if (ring) Box(GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.cell_ring))) {}
        if (hit != null) FxHit(hit, cell = true)
    }
}

// Unscaled on purpose: must equal cell_ring.xml's radius.
private val CELL_RADIUS = 14.dp

@Composable
private fun Toggle(label: String, done: Boolean, action: Action?, surface: ColorProvider,
                   modifier: GlanceModifier, hit: Intent? = null) {
    Box(modifier) {
        Bordered(if (done) BLUE else surface, GlanceModifier.fillMaxSize(), action, ring = !done, hit = hit) {
            Text(label, maxLines = 1, style = TextStyle(
                color = if (done) TEXT else SUB, fontSize = 15.s, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
        }
    }
}

@Composable
private fun Cell(caption: String, value: String, tone: Tone, action: Action?, surface: ColorProvider,
                 modifier: GlanceModifier, captionColor: ColorProvider = SUB, lit: Boolean = false, hit: Intent? = null,
                 meter: Float? = null) {
    val valueStyle = when (tone) {
        Tone.VALUE -> TextStyle(color = TEXT, fontSize = 14.s, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Tone.CTA -> TextStyle(color = BLUE, fontSize = 14.s, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Tone.EMPTY -> TextStyle(color = FAINT, fontSize = 14.s, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
    Box(modifier.fillMaxHeight()) {
        Bordered(if (lit) BLUE else surface, GlanceModifier.fillMaxSize(), action, ring = !lit, hit = hit) {
            Column(verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(caption, maxLines = 1, style = TextStyle(color = captionColor, fontSize = 13.s, textAlign = TextAlign.Center))
                Text(value, maxLines = 1, style = valueStyle)
            }
            // 평가 out of 5 as a thin bar along the cell's bottom.
            if (meter != null) Box(GlanceModifier.fillMaxSize().padding(start = 10.d, end = 10.d, bottom = 6.d),
                contentAlignment = Alignment.BottomCenter) {
                LinearProgressIndicator(meter, GlanceModifier.fillMaxWidth().height(3.d).cornerRadius(2.d), TEXT, METER)
            }
        }
    }
}
