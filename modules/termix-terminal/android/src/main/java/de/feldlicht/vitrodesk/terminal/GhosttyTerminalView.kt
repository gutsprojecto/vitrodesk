package de.feldlicht.vitrodesk.terminal

import android.content.res.Configuration
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.ActionMode
import android.view.Choreographer
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.TextAttribute
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import de.feldlicht.vitrodesk.pipe.BytePipe
import de.feldlicht.vitrodesk.pipe.PipeSink
import de.feldlicht.vitrodesk.pipe.PipeWriter
import de.feldlicht.vitrodesk.pipe.TermixPipes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Canvas-backed ghostty terminal grid.
 *
 * Owns a libghostty-vt session via [GhosttyVt]. Pty output arrives through a [BytePipe]
 * straight from the SSH engine (see termix-pipe) and is parsed on the view's own thread. A full pipe pauses its producer, so a slow screen holds back the network. The
 * main thread draws dirty-row snapshots once per frame. One lock guards every call on the handle.
 */
internal class GhosttyTerminalView(context: Context) : View(context) {
  var onInputBytes: ((ByteArray) -> Unit)? = null
  var onGridResize: ((cols: Int, rows: Int) -> Unit)? = null
  var onBell: (() -> Unit)? = null
  var onHoverLink: ((over: Boolean) -> Unit)? = null
  var onLink: ((url: String, x: Float, y: Float) -> Unit)? = null
  var onPasteRequest: ((id: Int, text: String) -> Unit)? = null
  var onFontSizeChange: ((dp: Float) -> Unit)? = null
  var onModifiers: ((ctrl: String, alt: String) -> Unit)? = null
  /** The line at the cursor once output settles, while [promptWatch] is on. */
  var onPromptLine: ((line: String) -> Unit)? = null
  var promptWatch = false
    set(value) {
      field = value
      if (!value) {
        removeCallbacks(promptRunnable)
        lastPromptLine = ""
      }
    }
  private var lastPromptLine = ""
  private val promptRunnable = Runnable { reportPromptLine() }

  private val vtLock = Any()
  private var handle: Long = GhosttyVt.nativeCreate(INITIAL_COLS, INITIAL_ROWS, DEFAULT_SCROLLBACK)
  private var destroyed = false

  // ── Parsing ──
  private val vtThread = HandlerThread("termix-vt").also { it.start() }
  private val vtHandler = Handler(vtThread.looper)
  private val mainHandler = Handler(Looper.getMainLooper())
  private val localPipe = BytePipe()
  private var pipe: BytePipe = localPipe
  private var pipeId: String? = null
  private val drainQueued = AtomicBoolean(false)
  private val framePosted = AtomicBoolean(false)
  private val pendingEvents = AtomicInteger(0)
  private val pendingReplies = ArrayList<ByteArray>()
  private val sink = PipeSink {
    if (drainQueued.compareAndSet(false, true)) vtHandler.post(drainRunnable)
  }
  private val drainRunnable = Runnable { drain() }

  // Mode bits read after each parse, used by touch and keys on the main thread.
  @Volatile private var mouseTracking = false
  @Volatile private var altScreen = false
  @Volatile private var altScroll = false
  @Volatile private var focusEvents = false

  // ── Mouse state (a real mouse or touchpad, not a finger) ──
  // The button the program is told is held, or 0; only while it tracks the mouse.
  private var mouseReportButton = 0
  private var mouseLastCol = -1
  private var mouseLastRow = -1
  // A left button drag that selects text here.
  private var mouseSelecting = false
  private var mouseClickCount = 0
  private var mouseLastClickTime = 0L
  private var mouseLastClickCol = -1
  private var mouseLastClickRow = -1
  private var wheelAccum = 0f
  // Where a mouse selection started, in scrollback rows, so it can outgrow the screen.
  private var mouseAnchorCol = 0
  private var mouseAnchorRow = 0
  private var mouseLastX = 0f
  private var mouseLastY = 0f
  // The current selection came from the mouse: no touch handles, and it stays
  // while scrolled away.
  private var mouseSelection = false

  // ── Cell metrics ──
  private var fontFamily = DEFAULT_FONT
  private var fontSizeDp = FONT_SIZE_DP
  private var lineHeight = 1f
  private var regularFace = appFont(Typeface.NORMAL)
  private val textPaint = newTextPaint(regularFace)
  private val boldPaint = newTextPaint(appFont(Typeface.BOLD))
  private val italicPaint = newTextPaint(appFont(Typeface.ITALIC))
  private val boldItalicPaint = newTextPaint(appFont(Typeface.BOLD_ITALIC))
  private val preeditPaint = newTextPaint(regularFace)

  // Nerd Font private-use glyphs (powerline, devicons, …) are absent from the
  // system fallback chain; route those cells to the bundled symbols-only font.
  private val symbolsPaint: Paint? = try {
    newTextPaint(Typeface.createFromAsset(context.assets, SYMBOLS_FONT_ASSET))
  } catch (e: RuntimeException) {
    null
  }
  private val fillPaint = Paint()
  private val cursorPaint = Paint()
  private var cellWidth = 1f
  private var cellHeight = 1
  private var baseline = 0f
  private val underlineThickness = max(1f, resources.displayMetrics.density)

  // ── Grid state ──
  private var cols = INITIAL_COLS
  private var rows = INITIAL_ROWS
  private var bitmap: Bitmap? = null
  private var bitmapCanvas: Canvas? = null
  private var snapshotBuf: ByteBuffer? = null
  private var rowChars = CharArray(0)
  private var cellFg = IntArray(0)
  private var cellBg = IntArray(0)
  private var cellTextOff = IntArray(0)
  private var cellTextLen = IntArray(0)
  private var cellFlags = IntArray(0)
  private var rowSelStart = IntArray(0)
  private var rowSelEnd = IntArray(0)
  private var rowSelEndWide = BooleanArray(0)
  // Visible text per row for links and screen readers: the row string and where each cell starts
  // in it (-1 for the second half of a wide character).
  private var rowText = arrayOfNulls<String>(0)
  private var rowCellStart = arrayOfNulls<IntArray>(0)

  // ── Selection state ──
  private var selectionMode = false
  private var actionMode: ActionMode? = null
  private var draggingHandle = HANDLE_NONE
  private var dragAnchorCol = 0
  private var dragAnchorRow = 0
  private var dragBiasRows = 0
  private var lastPressCol = 0
  private var lastPressRow = 0
  private var pressLink: String? = null
  private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val handleRadius = HANDLE_RADIUS_DP * resources.displayMetrics.density
  private val magnifier =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
      android.widget.Magnifier(this)
    } else {
      null
    }

  private var defaultBg = 0xFF000000.toInt()

  private var defaultFg = 0xFFFFFFFF.toInt()
  // Themed selection colors; when unset, selected cells keep the classic
  // fg/bg swap. Cursor color rides the snapshot header (0 = unconfigured).
  private var selectionBg: Int? = null
  private var selectionFg: Int? = null
  private var cursorAccent: Int? = null
  private var cursorColor = 0
  private var cursorX = -1
  private var cursorY = -1
  private var cursorStyle = CURSOR_STYLE_BLOCK
  private var cursorVisible = false
  private var cursorBlinks = false

  // The cursor is an onDraw overlay, so blinking only re-blits the cached
  // bitmap; the grid is untouched.
  private var blinkPhaseOn = true
  private var blinkScheduled = false
  private val blinkRunnable = object : Runnable {
    override fun run() {
      if (!blinkScheduled) return
      blinkPhaseOn = !blinkPhaseOn
      invalidate()
      postDelayed(this, BLINK_INTERVAL_MS)
    }
  }

  private var framePending = false
  private val frameCallback = Choreographer.FrameCallback {
    framePending = false
    if (stillDrawing()) scheduleFrame() else { heldSince = 0L; renderFrame() }
  }

  // A program draws its screen in pieces. Half of it is not shown, or the text breaks in the middle.
  @Volatile private var outputAt = 0L
  @Volatile private var syncOutput = false
  private var heldSince = 0L

  private fun stillDrawing(): Boolean {
    val now = SystemClock.uptimeMillis()
    val most = when {
      // The program says itself when it is done.
      syncOutput -> SYNC_MS
      now < watchUntil && !ownScroll() && now - outputAt < SETTLE_MS -> HOLD_MS
      else -> return false
    }
    if (heldSince == 0L) heldSince = now
    return now - heldSince < most
  }

  /** Something came from the shell already. */
  @Volatile private var fed = false
  private var scrollback = DEFAULT_SCROLLBACK.toInt()

  // ── Bell ──
  private var bellSound = false
  private var haptics = true
  var doubleTapTab = false
  // Programs may write the clipboard through OSC 52 (tmux set-clipboard,
  // vim, Claude Code). Off drops those writes.
  var programClipboard = true

  /** A plain mouse click on a link opens it; off, only Ctrl+click does. */
  var mouseClickLinks = true

  // Accent of a pressed dead key, waiting for the next letter (0 = none).
  private var pendingAccent = 0
  // What was put on the clipboard last and when the user copied, so a
  // program can't silently replace what was just copied by hand.
  private var lastClipText: String? = null
  private var lastUserCopyAt = 0L
  private var lastBellAt = 0L
  private var tone: ToneGenerator? = null

  // ── Keyboard ──
  private val ime = ImeShadow()
  private var cjkKeyboard = false
  private val ctrl = StickyModifier(SystemClock::uptimeMillis)
  private val alt = StickyModifier(SystemClock::uptimeMillis)
  private var nextPasteId = 1
  private val pendingPastes = HashMap<Int, ByteArray>()

  // ── Screen reader ──
  private var announcedLines: List<String> = emptyList()
  private val announceRunnable = Runnable { announceOutput() }

  // ── Scrollback state ──
  private var scrollAccum = 0f
  /** Where the text stands between two rows of the scrollback. */
  private val between = RowOffset()
  /** The row below the screen: it shows while the text stands between two rows. */
  private var tail: Bitmap? = null
  private var tailReady = false
  /** What a turn of the wheel still has to go, in pixels. */
  private var wheelLeft = 0f
  private var wheelAt = 0L
  // A program that scrolls by itself: until when its next picture is watched for what moved.
  private var watchUntil = 0L
  private var watchCol = 0
  private var watchRow = 0
  private var slide: Shift? = null
  /** How far the moved text still is from its place, and how far it is from where it was. */
  private var slideLeft = 0f
  private var slideWay = 0f
  private var slideAt = 0L
  private val scroller = OverScroller(context)
  private var flingLastY = 0
  private var flingX = 0f
  private var scrollbarTotal = 0L
  private var scrollbarOffset = 0L
  private var scrollbarLen = 0L
  private var lastScrollActivityAt = 0L
  private val scrollbarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val flingRunnable = object : Runnable {
    override fun run() {
      if (handle == 0L || !scroller.computeScrollOffset()) return
      val y = scroller.currY
      val more = scrollPixels(flingX, height / 2f, (y - flingLastY).toFloat())
      flingLastY = y
      if (more) postOnAnimation(this) else scroller.abortAnimation()
    }
  }

  private val wheelRunnable = object : Runnable {
    override fun run() {
      if (handle == 0L || wheelLeft == 0f) return
      val now = SystemClock.uptimeMillis()
      val left = ease(wheelLeft, (now - wheelAt).coerceIn(1, 50), WHEEL_TAU * pace)
      val more = scrollPixels(width / 2f, height / 2f, wheelLeft - left)
      wheelAt = now
      wheelLeft = if (more) left else 0f
      if (wheelLeft != 0f) postOnAnimation(this)
    }
  }

  private val slideRunnable = object : Runnable {
    override fun run() {
      if (slide == null) return
      val now = SystemClock.uptimeMillis()
      slideLeft = ease(slideLeft, (now - slideAt).coerceIn(1, 50), SLIDE_TAU * pace)
      slideAt = now
      if (slideLeft == 0f) slide = null else postOnAnimation(this)
      invalidate()
    }
  }

  private val gestureDetector = GestureDetector(
    context,
    object : GestureDetector.SimpleOnGestureListener() {
      override fun onDown(e: MotionEvent) = true

      override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (selectionMode || actionMode != null) {
          clearSelection()
          return true
        }
        // A link opens on tap, also while a program has the mouse (tmux, Claude Code). Other
        // links than web addresses stay with the program.
        val link = tappedLink(e.x, e.y)
        if (link != null) {
          onLink?.invoke(link, e.x, e.y)
          return true
        }
        // A program that takes the click, like tmux, is typed into all the same.
        sendMouseClick(e.x, e.y)
        showKeyboard()
        return true
      }

      // A double tap selects the word, like a long press without the drag, or sends Tab.
      override fun onDoubleTap(e: MotionEvent): Boolean {
        if (doubleTapTab) {
          sendNamedKey("Tab", false)
          return true
        }
        if (handle == 0L || mouseTracking) return false
        lastPressCol = colAt(e.x)
        lastPressRow = rowAt(e.y)
        pressLink = linkAt(e.x, e.y)
        selectionMode = synchronized(vtLock) {
          handle != 0L && GhosttyVt.nativeSelectWord(handle, lastPressCol, lastPressRow)
        }
        scheduleFrame()
        if (selectionMode) startTerminalActionMode()
        return true
      }

      override fun onLongPress(e: MotionEvent) {
        if (handle == 0L || scaleDetector.isInProgress) return
        lastPressCol = colAt(e.x)
        lastPressRow = rowAt(e.y)
        pressLink = linkAt(e.x, e.y)
        if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        selectionMode = synchronized(vtLock) {
          handle != 0L && GhosttyVt.nativeSelectWord(handle, lastPressCol, lastPressRow)
        }
        scheduleFrame()
        if (selectionMode) {
          // Keep dragging without lifting: extend from the pressed cell.
          draggingHandle = HANDLE_END
          dragAnchorCol = lastPressCol
          dragAnchorRow = lastPressRow
          dragBiasRows = 0
        }
        startTerminalActionMode()
      }

      override fun onScroll(
        e1: MotionEvent?,
        e2: MotionEvent,
        distanceX: Float,
        distanceY: Float
      ): Boolean {
        if (handle == 0L || scaleDetector.isInProgress) return false
        scrollPixels(e2.x, e2.y, distanceY)
        return true
      }

      override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
      ): Boolean {
        if (handle == 0L || scaleDetector.isInProgress) return false
        // Finger up (negative velocity) scrolls content down: invert.
        flingLastY = 0
        flingX = e2.x
        scroller.fling(0, 0, 0, -velocityY.toInt(), 0, 0, Int.MIN_VALUE, Int.MAX_VALUE)
        postOnAnimation(flingRunnable)
        return true
      }
    }
  )

  private var twoFingerLastY = 0f

  // Every 0.1 of accumulated scale steps the font size by 1dp.
  private var pinchScale = 1f
  private var pinchLastScale = 1f
  private val scaleDetector = ScaleGestureDetector(
    context,
    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
      override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
        pinchScale = 1f
        pinchLastScale = 1f
        twoFingerLastY = detector.focusY
        return true
      }

      override fun onScale(detector: ScaleGestureDetector): Boolean {
        // Two fingers moving together scroll, also while one finger drives the mouse.
        scrollPixels(detector.focusX, detector.focusY, twoFingerLastY - detector.focusY)
        twoFingerLastY = detector.focusY
        pinchScale *= detector.scaleFactor
        val steps = ((pinchScale - pinchLastScale) / PINCH_SCALE_STEP).toInt()
        if (steps != 0) {
          pinchLastScale += steps * PINCH_SCALE_STEP
          setFontSize(fontSizeDp + steps)
          onFontSizeChange?.invoke(fontSizeDp)
        }
        return true
      }
    }
  )

  init {
    isFocusable = true
    isFocusableInTouchMode = true
    // Android would lay a grey veil over the whole terminal once keys are used.
    defaultFocusHighlightEnabled = false
    contentDescription = "Terminal"
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    updateMetrics()
    pipe.setSink(sink)
  }

  private fun appFont(style: Int): Typeface = TerminalFonts.load(context, fontFamily, style)

  private fun newTextPaint(typeface: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.typeface = typeface
    textSize = fontSizeDp * resources.displayMetrics.density
    fontFeatureSettings = LIGATURES
  }

  private fun textPaints() = arrayOf(textPaint, boldPaint, italicPaint, boldItalicPaint, preeditPaint, symbolsPaint)

  private fun updateMetrics() {
    val density = resources.displayMetrics.density
    val px = fontSizeDp * density
    for (paint in textPaints()) paint?.textSize = px
    val metrics = textPaint.fontMetrics
    val glyphHeight = metrics.descent - metrics.ascent
    cellWidth = textPaint.measureText("M")
    cellHeight = max(1, ceil(glyphHeight * lineHeight).toInt())
    baseline = (cellHeight - glyphHeight) / 2f - metrics.ascent
  }

  /** Base size in dp, clamped to 4-64. Content reflows in place. */
  fun setFontSize(dp: Float) {
    val clamped = dp.coerceIn(MIN_FONT_SIZE_DP, MAX_FONT_SIZE_DP)
    if (clamped == fontSizeDp) return
    fontSizeDp = clamped
    relayout()
  }

  fun setFontFamily(family: String?) {
    val next = family?.takeIf { it.isNotBlank() } ?: DEFAULT_FONT
    if (next == fontFamily) return
    fontFamily = next
    regularFace = appFont(Typeface.NORMAL)
    textPaint.typeface = regularFace
    preeditPaint.typeface = regularFace
    boldPaint.typeface = appFont(Typeface.BOLD)
    italicPaint.typeface = appFont(Typeface.ITALIC)
    boldItalicPaint.typeface = appFont(Typeface.BOLD_ITALIC)
    relayout()
  }

  fun setLineHeight(value: Float) {
    val next = value.coerceIn(0.8f, 2f)
    if (next == lineHeight) return
    lineHeight = next
    relayout()
  }

  /** The display size was changed in Android: letters keep their size in dp. */
  private fun followDensity() { if (textPaint.textSize != fontSizeDp * resources.displayMetrics.density) relayout() }

  override fun onConfigurationChanged(newConfig: Configuration?) {
    super.onConfigurationChanged(newConfig)
    followDensity()
  }

  private fun relayout() {
    updateMetrics()
    // Cell geometry moved under any active selection handles.
    if (selectionMode || actionMode != null) clearSelection()
    updateGridGeometry(force = true)
  }

  /**
   * Apply theme colors. Foreground/background/cursor/palette go into the
   * terminal itself (so OSC 4/10/11/12 queries and resets stay truthful);
   * selection colors are a renderer concern and stay here. Null fields
   * clear back to the defaults.
   */
  fun setTheme(
    foreground: String?,
    background: String?,
    cursorColor: String?,
    cursorAccent: String?,
    selectionBackground: String?,
    selectionForeground: String?,
    palette: Array<String?>?
  ) {
    selectionBg = selectionBackground?.let { parseColor(it) }
    selectionFg = selectionForeground?.let { parseColor(it) }
    this.cursorAccent = cursorAccent?.let { parseColor(it) }
    themeColors = arrayOf(foreground, background, cursorColor)
    themePalette = palette
    applyTheme()
    scheduleFrame()
  }

  private var themeColors: Array<String?>? = null
  private var themePalette: Array<String?>? = null
  private var cursorChoice: Pair<Int, Boolean>? = null

  private fun applyTheme() {
    val colors = themeColors ?: return
    synchronized(vtLock) {
      if (handle == 0L) return
      GhosttyVt.nativeSetTheme(handle, colors[0], colors[1], colors[2], themePalette)
    }
  }

  private fun applyCursor() {
    synchronized(vtLock) {
      if (handle == 0L) return
      val (style, blink) = cursorChoice ?: return
      GhosttyVt.nativeSetDefaultCursor(handle, style, blink)
    }
  }

  private fun parseColor(value: String): Int? = GhosttyVt.nativeParseColor(value).takeIf { it != 0 }

  fun setCursor(style: String?, blink: Boolean) {
    val native = when (style) {
      "bar" -> GhosttyVt.CURSOR_BAR
      "underline" -> GhosttyVt.CURSOR_UNDERLINE
      else -> GhosttyVt.CURSOR_BLOCK
    }
    // Setting it resets the cursor a program chose, and lands in the middle of what it is writing.
    if (cursorChoice == native to blink) return
    cursorChoice = native to blink
    applyCursor()
    scheduleFrame()
  }

  /** Lines kept above the screen. Only takes effect before the first output. */
  fun setScrollback(lines: Int) {
    if (lines == scrollback) return
    synchronized(vtLock) {
      if (handle == 0L || fed) return
      scrollback = lines
      GhosttyVt.nativeFree(handle)
      handle = GhosttyVt.nativeCreate(cols, rows, lines.coerceIn(100, 100_000).toLong())
    }
    applyTheme()
    applyCursor()
    updateGridGeometry(force = true)
  }

  fun setBell(style: String?, haptics: Boolean) {
    bellSound = style == "sound" || style == "both"
    this.haptics = haptics
  }

  // ── Session I/O ──

  /** Takes output from this pipe; null leaves it without any. */
  fun setPipe(id: String?) {
    if (id == pipeId) return
    pipe.detachSink(sink)
    pipeId?.let { TermixPipes.release(it) }
    pipeId = id
    pipe = if (id == null) localPipe else TermixPipes.get(id)
    pipe.setSink(sink)
  }

  /** Takes typed bytes straight to the shell, when the pipe's shell is open. */
  fun shellWriter(): PipeWriter? = pipe.writer()

  private fun drain() {
    drainQueued.set(false)
    val start = SystemClock.uptimeMillis()
    while (!destroyed) {
      val chunk = pipe.read(PARSE_SLICE) ?: break
      synchronized(vtLock) {
        if (handle == 0L) return
        fed = true
        val reply = GhosttyVt.nativeWrite(handle, chunk)
        if (reply != null && reply.isNotEmpty()) synchronized(pendingReplies) { pendingReplies.add(reply) }
        val flags = GhosttyVt.nativeTakeEventFlags(handle) or EVENT_OUTPUT
        pendingEvents.getAndUpdate { it or flags }
        GhosttyVt.nativeModes(handle)?.let { modes ->
          mouseTracking = modes[0] != 0
          altScreen = modes[1] != 0
          altScroll = modes[2] != 0
          focusEvents = modes[3] != 0
          syncOutput = modes[4] != 0
        }
      }
      outputAt = SystemClock.uptimeMillis()
      postToMain()
      // Yield so a flood can't starve other work on this thread, and the screen keeps up.
      if (SystemClock.uptimeMillis() - start > PARSE_BUDGET_MS) {
        if (drainQueued.compareAndSet(false, true)) vtHandler.post(drainRunnable)
        return
      }
    }
  }

  private fun postToMain() {
    if (framePosted.compareAndSet(false, true)) {
      mainHandler.post {
        framePosted.set(false)
        if (destroyed) return@post
        flushReplies()
        drainTerminalEvents(pendingEvents.getAndSet(0))
        holdBlinkSolid()
        scheduleFrame()
      }
    }
  }

  private fun flushReplies() {
    val replies = synchronized(pendingReplies) {
      if (pendingReplies.isEmpty()) return
      val copy = pendingReplies.toList()
      pendingReplies.clear()
      copy
    }
    // Past everything that listens to what is typed: the program asked, not the user.
    for (reply in replies) shellWriter()?.write(reply)
  }

  private fun drainTerminalEvents(flags: Int) {
    if (flags == 0) return
    if (flags and EVENT_OUTPUT != 0) {
      if (promptWatch) {
        removeCallbacks(promptRunnable)
        postDelayed(promptRunnable, PROMPT_DELAY_MS)
      }
      if (screenReaderOn()) {
        removeCallbacks(announceRunnable)
        postDelayed(announceRunnable, ANNOUNCE_DELAY_MS)
      }
    }
    if (flags and GhosttyVt.EVENT_BELL != 0) ringBell()
    if (flags and GhosttyVt.EVENT_CLIPBOARD != 0) {
      val bytes = synchronized(vtLock) { if (handle == 0L) null else GhosttyVt.nativeTakeClipboard(handle) }
      if (bytes != null) {
        val text = String(bytes, Charsets.UTF_8)
        val justCopied = SystemClock.uptimeMillis() - lastUserCopyAt < USER_COPY_GUARD_MS
        // Off, the same text again (tmux echoing a copy), or right after a
        // copy by hand: leave the clipboard and say nothing.
        if (programClipboard && text.isNotEmpty() && text != lastClipText && !justCopied) {
          lastClipText = text
          setClipboard(text)
        }
      }
    }
  }

  private fun ringBell() {
    val now = SystemClock.uptimeMillis()
    if (now - lastBellAt < BELL_MIN_GAP_MS) return
    lastBellAt = now
    onBell?.invoke()
    if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    if (bellSound) {
      try {
        val gen = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, BELL_VOLUME).also { tone = it }
        gen.startTone(ToneGenerator.TONE_PROP_BEEP, BELL_TONE_MS)
      } catch (e: RuntimeException) {
        tone = null
      }
    }
  }

  fun destroy() {
    destroyed = true
    if (framePending) {
      Choreographer.getInstance().removeFrameCallback(frameCallback)
      framePending = false
    }
    blinkScheduled = false
    removeCallbacks(blinkRunnable)
    removeCallbacks(announceRunnable)
    removeCallbacks(promptRunnable)
    stopScrolling()
    removeCallbacks(flingRunnable)
    removeCallbacks(wheelRunnable)
    removeCallbacks(slideRunnable)
    Pictures.forget(this)
    actionMode?.finish()
    magnifier?.dismiss()
    pipe.detachSink(sink)
    pipeId?.let { TermixPipes.release(it) }
    vtThread.quitSafely()
    tone?.release()
    tone = null
    synchronized(vtLock) {
      if (handle != 0L) {
        GhosttyVt.nativeFree(handle)
        handle = 0
      }
    }
  }

  private fun sendBytes(bytes: ByteArray) {
    if (bytes.isNotEmpty()) {
      if (selectionMode) clearSelection()
      // Typing while scrolled into history jumps back to the live view.
      if (scrollbarOffset + scrollbarLen < scrollbarTotal) scrollToBottom()
      holdBlinkSolid()
      onInputBytes?.invoke(accentAfterTyping(bytes))
    }
  }

  // A lone ¨ or ´ just typed, as a character (keyboard app or layout); 0 = none.
  private var typedAccent = 0

  /**
   * Like Android text fields: ¨ then u turns the ¨ into ü. Some layouts and keyboard apps type
   * the accent as a plain character instead of a dead key, so the shell already has it.
   */
  private fun accentAfterTyping(bytes: ByteArray): ByteArray {
    val c = singleCodePoint(bytes)
    val accent = typedAccent
    typedAccent = if (c != 0 && DeadKeys.waitsForLetter(c)) c else 0
    if (accent == 0 || c == 0) return bytes
    val composed = DeadKeys.compose(accent, c)
    if (composed == 0) return bytes
    typedAccent = 0
    val erase = encodeKey(KeyEvent.KEYCODE_DEL, 1, 0, 0, null) ?: byteArrayOf(0x7f)
    return erase + String(Character.toChars(composed)).toByteArray(Charsets.UTF_8)
  }

  private fun singleCodePoint(bytes: ByteArray): Int {
    if (bytes.size > 4) return 0
    val text = String(bytes, Charsets.UTF_8)
    return if (text.isNotEmpty() && text.codePointCount(0, text.length) == 1) text.codePointAt(0) else 0
  }

  private fun markScrollActivity() {
    lastScrollActivityAt = SystemClock.uptimeMillis()
  }

  // ── Keys and text ──

  private fun stickyMeta(): Int {
    var meta = 0
    if (ctrl.engaged) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    if (alt.engaged) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
    return meta
  }

  private fun consumeSticky() {
    val before = ctrl.activation to alt.activation
    ctrl.consume()
    alt.consume()
    if (before != (ctrl.activation to alt.activation)) reportModifiers()
  }

  private fun reportModifiers() {
    onModifiers?.invoke(ctrl.activation.name.lowercase(), alt.activation.name.lowercase())
  }

  /** The key row's Ctrl or Alt: tap arms it for the next key, a quick double tap locks it. */
  fun toggleModifier(name: String) {
    when (name) {
      "ctrl" -> ctrl.tap()
      "alt" -> alt.tap()
      else -> return
    }
    reportModifiers()
  }

  private fun encodeKey(keyCode: Int, action: Int, meta: Int, unshifted: Int, utf8: ByteArray?): ByteArray? =
    synchronized(vtLock) {
      if (handle == 0L) null else GhosttyVt.nativeEncodeKey(handle, keyCode, action, meta, unshifted, utf8)
    }

  private fun sendText(text: CharSequence) {
    if (text.isEmpty()) return
    // A lit sticky modifier turns the next single character into a key chord (Ctrl+C etc.).
    val meta = stickyMeta()
    if (meta != 0 && text.length == 1) {
      val keyCode = charToKeyCode(text[0])
      if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
        consumeSticky()
        val bytes = encodeKey(keyCode, 1, meta, text[0].lowercaseChar().code, null)
        if (bytes != null && bytes.isNotEmpty()) sendBytes(bytes)
        return
      }
    }
    sendBytes(text.toString().toByteArray(Charsets.UTF_8))
  }

  /** Text from the app's key row, with the sticky modifiers. */
  fun typeText(text: String) {
    if (handle == 0L) return
    resetIme()
    sendText(text)
  }

  /** A named key from the app's key row, with the sticky modifiers and [shift]. */
  fun sendNamedKey(name: String, shift: Boolean) {
    if (handle == 0L) return
    val keyCode = NAMED_KEYS[name] ?: return
    var meta = stickyMeta()
    if (shift) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    consumeSticky()
    resetIme()
    val bytes = encodeKey(keyCode, 1, meta, 0, null) ?: return
    if (bytes.isNotEmpty()) sendBytes(bytes)
  }

  private fun sendBackspaces(count: Int) {
    if (count <= 0) return
    val one = encodeKey(KeyEvent.KEYCODE_DEL, 1, 0, 0, null) ?: byteArrayOf(0x7f)
    val out = ByteArray(one.size * count)
    for (i in 0 until count) System.arraycopy(one, 0, out, i * one.size, one.size)
    sendBytes(out)
  }

  private fun sendEnter() {
    val bytes = encodeKey(KeyEvent.KEYCODE_ENTER, 1, stickyMeta(), 0, null) ?: byteArrayOf(0x0d)
    consumeSticky()
    sendBytes(bytes)
  }

  private fun applyEdit(edit: ImeShadow.Edit) {
    sendBackspaces(edit.backspaces)
    if (edit.text.isEmpty()) return
    val parts = edit.text.split('\n')
    for ((i, part) in parts.withIndex()) {
      if (i > 0) sendEnter()
      if (part.isNotEmpty()) sendText(part)
    }
  }

  /** Paste text from the app (bracketed when the program asks for it). Asks first when unsafe. */
  fun pasteText(text: String) {
    if (handle == 0L || text.isEmpty()) return
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (GhosttyVt.nativeIsPasteSafe(bytes) || onPasteRequest == null) {
      sendPaste(bytes)
      return
    }
    val id = nextPasteId++
    pendingPastes[id] = bytes
    onPasteRequest?.invoke(id, text)
  }

  /** The answer to a paste that needed a yes. */
  fun answerPaste(id: Int, allow: Boolean) {
    val bytes = pendingPastes.remove(id) ?: return
    if (allow) sendPaste(bytes)
  }

  fun scrollToBottom() {
    synchronized(vtLock) {
      if (handle == 0L) return
      GhosttyVt.nativeScrollToBottom(handle)
    }
    stopScrolling()
    between.reset()
    scheduleFrame()
  }

  // ── Search ──

  var onSearch: ((total: Int, index: Int) -> Unit)? = null
  private var searchHits: List<SearchHit> = emptyList()
  private var searchIndex = -1

  /** Finds every hit and shows the newest, nearest the prompt. */
  fun search(query: String) {
    val text = synchronized(vtLock) {
      if (handle == 0L) null else GhosttyVt.nativeScreenText(handle)
    }
    val lines = text?.toString(Charsets.UTF_8)?.split('\n') ?: emptyList()
    searchHits = TerminalSearch.find(lines, query)
    searchIndex = searchHits.size - 1
    showSearchHit()
  }

  fun searchStep(forward: Boolean) {
    if (searchHits.isEmpty()) return
    val n = searchHits.size
    searchIndex = (searchIndex + (if (forward) 1 else -1) + n) % n
    showSearchHit()
  }

  fun clearSearch() {
    val had = searchHits.isNotEmpty()
    searchHits = emptyList()
    searchIndex = -1
    if (had) clearSelection()
    onSearch?.invoke(0, -1)
  }

  private fun showSearchHit() {
    val hit = searchHits.getOrNull(searchIndex)
    if (hit == null) {
      onSearch?.invoke(0, -1)
      return
    }
    stopScrolling()
    between.reset()
    synchronized(vtLock) {
      if (handle == 0L) return
      GhosttyVt.nativeSelectScreenRange(handle, hit.row, hit.startCol, hit.endCol)
      // Bring the hit's row near the middle when it is off screen.
      GhosttyVt.nativeScrollbar(handle)?.let { bar ->
        val offset = bar[1].toInt()
        val len = bar[2].toInt()
        if (hit.row < offset || hit.row >= offset + len) {
          GhosttyVt.nativeScroll(handle, hit.row - offset - len / 2)
        }
      }
    }
    scheduleFrame()
    onSearch?.invoke(searchHits.size, searchIndex)
  }

  fun showKeyboard() {
    requestFocus()
    context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
  }

  fun hideKeyboard() {
    context.getSystemService(InputMethodManager::class.java)
      ?.hideSoftInputFromWindow(windowToken, 0)
    // A hidden tab that keeps focus gets the keyboard back when a dialog closes.
    clearFocus()
  }

  // ── Mouse ──

  private fun colAt(x: Float) = (x / cellWidth).toInt().coerceIn(0, cols - 1)

  private fun rowAt(y: Float) = ((y + between.px) / cellHeight).toInt().coerceIn(0, rows - 1)

  /** Taps become clicks while the program has mouse tracking on. */
  private fun sendMouseClick(x: Float, y: Float): Boolean {
    if (handle == 0L || !mouseTracking) return false
    val press = encodeMouse(MOUSE_PRESS, MOUSE_LEFT, x, y) ?: return false
    val release = encodeMouse(MOUSE_RELEASE, MOUSE_LEFT, x, y) ?: ByteArray(0)
    sendBytes(press + release)
    return true
  }

  /** The scrollback is ours to move; otherwise the program scrolls, and only by whole rows. */
  private fun ownScroll() = !mouseTracking && !(altScreen && altScroll)

  /** How slow Android wants animations: 1 is normal, 0 is none at all. */
  private var pace = 1f
  private fun animations(): Boolean {
    pace = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    return pace > 0f
  }

  /** Scrolls by pixels, down is positive. False at an end, where nothing moves any more. */
  private fun scrollPixels(x: Float, y: Float, by: Float): Boolean {
    if (handle == 0L) return false
    if (!ownScroll()) {
      scrollAccum += by
      val deltaRows = (scrollAccum / cellHeight).toInt()
      if (deltaRows != 0) {
        scrollAccum -= deltaRows * cellHeight
        scrollRows(x, y, deltaRows)
      }
      return true
    }
    val before = between.px
    val deltaRows = between.move(by, cellHeight)
    var atEnd = false
    synchronized(vtLock) {
      if (handle == 0L) return false
      val from = GhosttyVt.nativeScrollbar(handle)
      if (deltaRows != 0) GhosttyVt.nativeScroll(handle, deltaRows)
      val to = if (deltaRows != 0) GhosttyVt.nativeScrollbar(handle) else from
      // Past the first row or the last one there is nothing to stand between.
      if (from == null || to == null || to[1] - from[1] != deltaRows.toLong() || (by > 0 && to[1] + to[2] >= to[0])) {
        between.reset()
        atEnd = true
      }
    }
    if (between.px != before || deltaRows != 0) {
      markScrollActivity()
      // Drawn at once: a frame later the old text would stand at the new place.
      if (deltaRows != 0 || (between.px != 0 && !tailReady)) renderFrame() else invalidate()
      if (selectionMode) actionMode?.invalidateContentRect()
    }
    return !atEnd
  }

  private fun stopScrolling() {
    scroller.abortAnimation()
    wheelLeft = 0f
  }

  /** The program is about to scroll: its next pictures are looked at for what moved. */
  private fun watchFor(x: Float, y: Float) {
    if (!animations()) return
    watchUntil = SystemClock.uptimeMillis() + WATCH_MS
    watchCol = colAt(x)
    watchRow = rowAt(y)
  }

  /** Wheel steps for programs that track the mouse, arrows on the alt screen, else scrollback. */
  private fun scrollRows(x: Float, y: Float, deltaRows: Int) {
    if (handle == 0L) return
    if (mouseTracking) {
      val button = if (deltaRows > 0) MOUSE_WHEEL_DOWN else MOUSE_WHEEL_UP
      val step = encodeMouse(MOUSE_PRESS, button, x, y)
      if (step != null) {
        var out = ByteArray(0)
        repeat(abs(deltaRows)) { out += step }
        watchFor(x, y)
        sendBytes(out)
        return
      }
    }
    if (altScreen && altScroll) {
      val key = if (deltaRows > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
      val step = encodeKey(key, 1, 0, 0, null)
      if (step != null) {
        var out = ByteArray(0)
        repeat(abs(deltaRows)) { out += step }
        watchFor(x, y)
        sendBytes(out)
        return
      }
    }
    synchronized(vtLock) {
      if (handle == 0L) return
      GhosttyVt.nativeScroll(handle, deltaRows)
    }
    markScrollActivity()
    scheduleFrame()
  }

  // The encoder takes whole pixel cells, so place the event in the middle of its cell on an
  // integer grid; that keeps far right columns from drifting.
  private fun encodeMouse(action: Int, button: Int, x: Float, y: Float): ByteArray? {
    val cw = max(1, cellWidth.roundToInt())
    val col = colAt(x)
    val row = rowAt(y)
    return synchronized(vtLock) {
      if (handle == 0L) return null
      GhosttyVt.nativeEncodeMouse(
        handle, action, button, col * cw + cw / 2f, row * cellHeight + cellHeight / 2f,
        cols * cw, rows * cellHeight, cw, cellHeight
      )
    }?.takeIf { it.isNotEmpty() }
  }

  // A mouse, or a touchpad moving the pointer. Touchpad gestures (two finger
  // scroll, pinch) keep going through the touch gestures.
  private fun isMouse(event: MotionEvent): Boolean {
    if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return true
    if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
    return android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q ||
      event.classification == MotionEvent.CLASSIFICATION_NONE
  }

  /** The first scrollback row on screen, counted from the top of the scrollback. */
  private fun viewportTop(): Int = synchronized(vtLock) {
    if (handle == 0L) 0 else (GhosttyVt.nativeScrollbar(handle)?.get(1) ?: 0L).toInt()
  }

  // Dragging past the top or bottom edge scrolls and keeps growing the selection.
  private val selectionAutoScroll = object : Runnable {
    override fun run() {
      if (!mouseSelecting || handle == 0L) return
      val over = when {
        mouseLastY < 0 -> mouseLastY
        mouseLastY >= height -> mouseLastY - height + 1
        else -> 0f
      }
      if (over == 0f) return
      val step = (abs(over) / cellHeight).toInt().coerceIn(1, 5)
      synchronized(vtLock) {
        if (handle == 0L) return
        GhosttyVt.nativeScroll(handle, if (over < 0) -step else step)
      }
      markScrollActivity()
      setMouseSelection(colAt(mouseLastX), rowAt(mouseLastY))
      postDelayed(this, AUTO_SCROLL_MS)
    }
  }

  /** The xterm button for the buttons Android reports, left when none is set. */
  private fun mouseButtonOf(buttonState: Int): Int = when {
    buttonState and MotionEvent.BUTTON_SECONDARY != 0 -> MOUSE_RIGHT
    buttonState and MotionEvent.BUTTON_TERTIARY != 0 -> MOUSE_MIDDLE
    else -> MOUSE_LEFT
  }

  private fun handleMouseTouch(event: MotionEvent): Boolean {
    if (handle == 0L) return true
    val x = event.x
    val y = event.y
    val col = colAt(x)
    val row = rowAt(y)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        stopScrolling()
        if (!hasFocus()) requestFocus()
        val button = mouseButtonOf(event.buttonState)
        // Shift lets the app select even while the program has the mouse, like xterm.
        if (mouseTracking && !(event.metaState and KeyEvent.META_SHIFT_ON != 0)) {
          if (selectionMode) clearSelection()
          encodeMouse(MOUSE_PRESS, button, x, y)?.let { sendBytes(it) }
          mouseReportButton = button
          mouseLastCol = col
          mouseLastRow = row
          return true
        }
        when (button) {
          MOUSE_RIGHT -> {
            showMouseMenu(x, y)
            return true
          }
          MOUSE_MIDDLE -> {
            pasteFromClipboard()
            return true
          }
        }
        actionMode?.let { if (!selectionMode) it.finish() }
        val now = event.eventTime
        mouseClickCount = if (now - mouseLastClickTime <= ViewConfiguration.getDoubleTapTimeout() &&
          col == mouseLastClickCol && row == mouseLastClickRow
        ) {
          mouseClickCount % 3 + 1
        } else {
          1
        }
        mouseLastClickTime = now
        mouseLastClickCol = col
        mouseLastClickRow = row
        mouseLastX = x
        mouseLastY = y
        if ((event.metaState and KeyEvent.META_SHIFT_ON != 0) && selectionMode && mouseSelection) {
          // Shift click grows the selection from where it started.
          setMouseSelection(col, row)
          mouseSelecting = true
          return true
        }
        when (mouseClickCount) {
          1 -> {
            if (selectionMode || actionMode != null) clearSelection()
            mouseAnchorCol = col
            mouseAnchorRow = viewportTop() + row
            mouseSelecting = true
          }
          2 -> {
            selectionMode = synchronized(vtLock) {
              handle != 0L && GhosttyVt.nativeSelectWord(handle, col, row)
            }
            mouseAnchorCol = col
            mouseAnchorRow = viewportTop() + row
            mouseSelection = selectionMode
            mouseSelecting = false
            scheduleFrame()
          }
          else -> {
            mouseAnchorCol = 0
            mouseAnchorRow = viewportTop() + row
            selectionMode = synchronized(vtLock) {
              handle != 0L && GhosttyVt.nativeSetSelection(handle, 0, row, cols - 1, row)
            }
            mouseSelection = selectionMode
            mouseSelecting = false
            scheduleFrame()
          }
        }
      }
      MotionEvent.ACTION_MOVE -> {
        mouseLastX = x
        mouseLastY = y
        if (mouseSelecting && (y < 0 || y >= height)) {
          removeCallbacks(selectionAutoScroll)
          post(selectionAutoScroll)
        }
        if (col == mouseLastCol && row == mouseLastRow) return true
        mouseLastCol = col
        mouseLastRow = row
        if (mouseReportButton != 0) {
          // Drags for tmux and vim: pane borders, selections, scrollbars.
          encodeMouse(MOUSE_MOTION, mouseReportButton, x, y)?.let { sendBytes(it) }
        } else if (mouseSelecting) {
          setMouseSelection(col, row)
        }
      }
      MotionEvent.ACTION_UP -> {
        if (mouseReportButton != 0) {
          encodeMouse(MOUSE_RELEASE, mouseReportButton, x, y)?.let { sendBytes(it) }
          mouseReportButton = 0
        } else if (mouseSelecting) {
          mouseSelecting = false
          removeCallbacks(selectionAutoScroll)
          // A click without a drag opens a link: any click, or only Ctrl+click when turned off.
          val ctrl = event.metaState and KeyEvent.META_CTRL_ON != 0
          if (!selectionMode && mouseClickCount == 1 && (mouseClickLinks || ctrl)) {
            linkAt(x, y)?.let { onLink?.invoke(it, x, y) }
          }
        }
        mouseLastCol = -1
        mouseLastRow = -1
      }
      MotionEvent.ACTION_CANCEL -> {
        if (mouseReportButton != 0) {
          encodeMouse(MOUSE_RELEASE, mouseReportButton, x, y)?.let { sendBytes(it) }
        }
        mouseReportButton = 0
        mouseSelecting = false
        removeCallbacks(selectionAutoScroll)
        mouseLastCol = -1
        mouseLastRow = -1
      }
    }
    return true
  }

  /** Selects from the mouse anchor to a viewport cell; both may be off screen. */
  private fun setMouseSelection(col: Int, row: Int) {
    val top = viewportTop()
    selectionMode = synchronized(vtLock) {
      handle != 0L &&
        GhosttyVt.nativeSetScreenSelection(handle, mouseAnchorCol, mouseAnchorRow, col, top + row)
    }
    mouseSelection = selectionMode
    scheduleFrame()
  }

  /** Right click: copy, paste, open link and the rest, at the pointer. */
  private fun showMouseMenu(x: Float, y: Float) {
    lastPressCol = colAt(x)
    lastPressRow = rowAt(y)
    pressLink = linkAt(x, y)
    actionMode?.finish()
    onMenu?.invoke(pressLink, selectionMode) ?: startTerminalActionMode()
  }

  /** The right mouse button: the app shows its own menu. Fingers keep the bar Android has for them. */
  var onMenu: ((link: String?, selected: Boolean) -> Unit)? = null

  fun copySelected() = copySelection()
  fun pasteClipboard() = pasteFromClipboard()
  fun selectEverything() {
    val ok = synchronized(vtLock) { handle != 0L && GhosttyVt.nativeSelectAll(handle) }
    if (!ok) return
    selectionMode = true
    // Like every selection of the mouse: no handles for fingers.
    mouseSelection = true
    scheduleFrame()
  }

  override fun onGenericMotionEvent(event: MotionEvent): Boolean {
    if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) &&
      event.actionMasked == MotionEvent.ACTION_SCROLL && handle != 0L
    ) {
      // Wheel up is positive; rows down are positive here.
      val turned = -event.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_ROWS
      scroller.abortAnimation()
      if (ownScroll()) {
        if (!animations()) scrollPixels(event.x, event.y, turned * cellHeight)
        else {
          // The other way starts right away.
          if (wheelLeft * turned < 0) wheelLeft = 0f
          if (wheelLeft == 0f) wheelAt = SystemClock.uptimeMillis() - 16
          wheelLeft += turned * cellHeight
          removeCallbacks(wheelRunnable)
          postOnAnimation(wheelRunnable)
        }
        return true
      }
      wheelAccum += turned
      val deltaRows = wheelAccum.toInt()
      if (deltaRows != 0) {
        wheelAccum -= deltaRows
        scrollRows(event.x, event.y, deltaRows)
      }
      return true
    }
    return super.onGenericMotionEvent(event)
  }

  // Hover asks on every move, so the link lookup only runs when the cell changes.
  private var iconCol = -1
  private var iconRow = -1

  /** Tells what is under the mouse. The icon itself is up to the owner, who knows what lies over this view. */
  override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
    val x = event.getX(pointerIndex)
    val y = event.getY(pointerIndex)
    val col = colAt(x)
    val row = rowAt(y)
    if (col != iconCol || row != iconRow) {
      iconCol = col
      iconRow = row
      onHoverLink?.invoke(!mouseTracking && linkAt(x, y) != null)
    }
    return null
  }

  private fun charToKeyCode(char: Char): Int {
    val lower = char.lowercaseChar()
    return when (lower) {
      in 'a'..'z' -> KeyEvent.KEYCODE_A + (lower - 'a')
      in '0'..'9' -> KeyEvent.KEYCODE_0 + (lower - '0')
      ' ' -> KeyEvent.KEYCODE_SPACE
      '[' -> KeyEvent.KEYCODE_LEFT_BRACKET
      ']' -> KeyEvent.KEYCODE_RIGHT_BRACKET
      '-' -> KeyEvent.KEYCODE_MINUS
      '=' -> KeyEvent.KEYCODE_EQUALS
      '\\' -> KeyEvent.KEYCODE_BACKSLASH
      '/' -> KeyEvent.KEYCODE_SLASH
      '.' -> KeyEvent.KEYCODE_PERIOD
      ',' -> KeyEvent.KEYCODE_COMMA
      ';' -> KeyEvent.KEYCODE_SEMICOLON
      '\'' -> KeyEvent.KEYCODE_APOSTROPHE
      '`' -> KeyEvent.KEYCODE_GRAVE
      else -> KeyEvent.KEYCODE_UNKNOWN
    }
  }

  // ── Links ──

  /** The link under a finger. Rows are small, so just above or below counts, too. */
  private fun tappedLink(x: Float, y: Float): String? {
    val near = cellHeight * .4f
    val link = linkAt(x, y) ?: linkAt(x, y - near) ?: linkAt(x, y + near) ?: return null
    return link.takeIf { !mouseTracking || it.startsWith("http://", true) || it.startsWith("https://", true) }
  }

  private fun linkAt(x: Float, y: Float): String? {
    val col = colAt(x)
    val row = rowAt(y)
    val osc8 = synchronized(vtLock) {
      if (handle == 0L) null else GhosttyVt.nativeHyperlinkAt(handle, col, row)
    }
    if (osc8 != null) return String(osc8, Charsets.UTF_8)
    if (rowText.getOrNull(row) == null) return null
    return LinkFinder.findWrapped(rowText.size, row, col) { r ->
      val text = rowText[r]
      val starts = rowCellStart.getOrNull(r)
      if (text == null || starts == null) null else cellTexts(text, starts)
    }
  }

  private fun cellTexts(text: String, starts: IntArray): List<String> {
    val cells = ArrayList<String>(starts.size)
    for (i in starts.indices) {
      val start = starts[i]
      if (start < 0) {
        cells.add("")
        continue
      }
      var end = text.length
      for (j in i + 1 until starts.size) {
        if (starts[j] >= 0) {
          end = starts[j]
          break
        }
      }
      cells.add(text.substring(start, end))
    }
    return cells
  }

  // ── Layout / resize ──

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    updateGridGeometry(force = false)
    // The new bitmap is empty. Fill it before this frame is drawn, not in the next one.
    renderFrame()
  }

  private fun updateGridGeometry(force: Boolean) {
    if (width <= 0 || height <= 0) return
    val newCols = max(2, floor(width / cellWidth).toInt())
    val newRows = max(2, height / cellHeight)
    val changed = newCols != cols || newRows != rows
    cols = newCols
    rows = newRows
    if (changed || force || bitmap == null) {
      synchronized(vtLock) {
        if (handle == 0L) return
        GhosttyVt.nativeResize(handle, cols, rows, cellWidth.roundToInt(), cellHeight)
      }
      between.reset()
      slide = null
      allocateGridBuffers()
      onGridResize?.invoke(cols, rows)
    }
    scheduleFrame()
  }

  private fun allocateGridBuffers() {
    val widthPx = max(1, ceil(cols * cellWidth).toInt())
    val heightPx = max(1, rows * cellHeight)
    bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888).also {
      bitmapCanvas = Canvas(it)
      bitmapCanvas?.drawColor(defaultBg)
    }
    tail = null
    tailReady = false
    val capacity = HEADER_BYTES +
      rows * (ROW_HEADER_BYTES + cols * CELL_RECORD_BYTES + cols * MAX_CELL_TEXT_UNITS * 2 + 4)
    snapshotBuf = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
    rowChars = CharArray(cols * MAX_CELL_TEXT_UNITS)
    cellFg = IntArray(cols)
    cellBg = IntArray(cols)
    cellTextOff = IntArray(cols)
    cellTextLen = IntArray(cols)
    cellFlags = IntArray(cols)
    rowSelStart = IntArray(rows) { -1 }
    rowSelEnd = IntArray(rows) { -1 }
    rowSelEndWide = BooleanArray(rows)
    rowText = arrayOfNulls(rows)
    rowCellStart = arrayOfNulls(rows)
  }

  // ── Rendering ──

  /** Whether anybody can see it: hidden tabs and an app in the background draw nothing. */
  private fun seen() = isShown && windowVisibility == VISIBLE

  /** What changed while it was hidden is still marked as changed and comes with the next frame. */
  private fun seenChanged() {
    syncBlinkTimer()
    if (!seen()) return
    scheduleFrame()
    if (promptWatch) {
      removeCallbacks(promptRunnable)
      postDelayed(promptRunnable, PROMPT_DELAY_MS)
    }
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    super.onWindowVisibilityChanged(visibility)
    seenChanged()
  }

  private fun scheduleFrame() {
    if (framePending || destroyed || !seen()) return
    framePending = true
    Choreographer.getInstance().postFrameCallback(frameCallback)
  }

  private fun renderFrame() {
    val buf = snapshotBuf ?: return
    val canvas = bitmapCanvas ?: return

    if (between.px != 0 && !ownScroll()) between.reset()
    val watched = if (SystemClock.uptimeMillis() < watchUntil && !ownScroll()) screenCells() else null
    if (watched != null) keepPicture()

    val rowCount = synchronized(vtLock) {
      if (handle == 0L) return
      tailReady = between.px != 0
      if (tailReady) drawTail(buf)
      buf.position(0)
      val count = GhosttyVt.nativeSnapshot(handle, buf)
      if (count < 0) return
      GhosttyVt.nativeScrollbar(handle)?.let { scrollbar ->
        scrollbarTotal = scrollbar[0]
        scrollbarOffset = scrollbar[1]
        scrollbarLen = scrollbar[2]
      }
      count
    }

    buf.position(0)
    val header = SnapshotHeader.read(buf)
    defaultBg = header.background
    defaultFg = header.foreground
    cursorX = header.cursorX
    cursorY = header.cursorY
    if (tellsCursor) tellCursor()
    cursorStyle = header.cursorStyle
    cursorVisible = header.cursorVisible
    cursorBlinks = header.cursorBlinks
    cursorColor = header.cursorColor
    syncBlinkTimer()

    if (header.dirtyKind == DIRTY_FULL) {
      canvas.drawColor(defaultBg)
    }
    repeat(rowCount) { drawRowRecord(buf, canvas, header.cols) }
    if (watched != null && rowCount > 0) startSlide(watched)
    syncSelectionUi()
    invalidate()
  }

  /** Looks one row further down and draws that row for itself. Needs the lock. */
  private fun drawTail(buf: ByteBuffer) {
    val main = bitmap ?: return
    val into = tail ?: Bitmap.createBitmap(main.width, cellHeight, Bitmap.Config.ARGB_8888).also { tail = it }
    GhosttyVt.nativeScroll(handle, 1)
    val count = GhosttyVt.nativeSnapshot(handle, buf)
    GhosttyVt.nativeScroll(handle, -1)
    val canvas = Canvas(into)
    // Nothing new means that this is what was drawn last: its last row is still in the picture.
    canvas.drawBitmap(main, 0f, -((rows - 1) * cellHeight).toFloat(), null)
    if (count <= 0) return
    buf.position(0)
    val header = SnapshotHeader.read(buf)
    defaultBg = header.background
    defaultFg = header.foreground
    repeat(count) {
      val at = buf.position()
      val row = buf.getInt(at)
      if (row == rows - 1) drawRowRecord(buf, canvas, header.cols, tail = true)
      else {
        val units = buf.getInt(at + 12)
        buf.position(at + ROW_HEADER_BYTES + header.cols * CELL_RECORD_BYTES + units * 2 + if (units % 2 != 0) 2 else 0)
      }
    }
  }

  // ── Text that a program scrolls ──

  private fun screenCells(): List<List<String>> = rowText.indices.map { r ->
    val text = rowText[r]
    val starts = rowCellStart[r]
    if (text == null || starts == null) emptyList() else cellTexts(text, starts)
  }

  /** Keeps what is on screen now, with text that is still on its way where it is. */
  private fun keepPicture() {
    val now = bitmap ?: return
    Canvas(Pictures.spare(now.width, now.height)).let { canvas ->
      canvas.drawBitmap(now, 0f, 0f, null)
      drawSlide(canvas)
    }
    Pictures.keep(this)
    // And without the way, for when the two don't fit together.
    if (slide != null) Canvas(Pictures.spare(now.width, now.height)).drawBitmap(now, 0f, 0f, null)
  }

  private fun startSlide(before: List<List<String>>) {
    val moving = slide
    val after = screenCells()
    val found = findShift(before, after, watchRow, watchCol)
    if (found == null) {
      // Other text is there now: nothing of the way leads to it. Else the kept picture shows the
      // text on its way, so from here on it only has that way to go.
      if (moving != null && isOther(before, after, moving)) slide = null else slideWay = slideLeft
      return
    }
    val step = (found.by * cellHeight).toFloat()
    val all = step + if (moving != null) slideLeft else 0f
    slide = found
    if (moving == null || (moving.sameBlock(found) && abs(all) <= (found.bottom - found.top) * cellHeight)) slideWay = all
    else {
      // Scrolled faster than the old text can fill: what was left of the way is skipped.
      Pictures.swap()
      slideWay = step
    }
    slideLeft = slideWay
    slideAt = SystemClock.uptimeMillis() - 8
    watchUntil = slideAt + WATCH_MS
    removeCallbacks(slideRunnable)
    postOnAnimation(slideRunnable)
  }

  /** The block that moved, between where it was and where it is, with the old text making room. */
  private fun drawSlide(canvas: Canvas) {
    val at = slide ?: return
    val new = bitmap ?: return
    val old = Pictures.kept(this) ?: return
    val top = (at.top * cellHeight).toFloat()
    val bottom = (at.bottom * cellHeight).toFloat()
    val left = at.left * cellWidth
    val right = at.right * cellWidth
    val shift = slideLeft.roundToInt().toFloat()
    val edge = (if (shift > 0) top + shift else bottom + shift).coerceIn(top, bottom)
    canvas.save()
    canvas.clipRect(left, if (shift > 0) top else edge, right, if (shift > 0) edge else bottom)
    canvas.drawBitmap(old, 0f, shift - slideWay.roundToInt(), null)
    canvas.restore()
    canvas.save()
    canvas.clipRect(left, if (shift > 0) edge else top, right, if (shift > 0) bottom else edge)
    canvas.drawBitmap(new, 0f, shift, null)
    canvas.restore()
    if (at.pinned >= at.right) return
    val from = at.pinned * cellWidth
    fun part(y: Float, picture: Bitmap, by: Float) {
      canvas.save()
      canvas.clipRect(from, y.coerceIn(top, bottom), right, (y + cellHeight).coerceIn(top, bottom))
      canvas.drawBitmap(picture, 0f, by, null)
      canvas.restore()
    }
    // What lies over the first row stays there, and the text under it comes from the old picture.
    if (shift > 0) part(top + shift, old, shift - slideWay.roundToInt())
    part(top, new, 0f)
  }

  // ── Selection ──

  /** Top-left / bottom-right cells of the rendered selection, or null. */
  private fun selectionBounds(): IntArray? {
    var top = -1
    var bottom = -1
    for (row in rowSelStart.indices) {
      if (rowSelStart[row] >= 0) {
        if (top < 0) top = row
        bottom = row
      }
    }
    if (top < 0) return null
    return intArrayOf(top, rowSelStart[top], bottom, rowSelEnd[bottom])
  }

  /** Extra columns the end handle shifts right when the last cell is wide. */
  private fun selEndExtraCols(row: Int): Int =
    if (row < rowSelEndWide.size && rowSelEndWide[row]) 1 else 0

  private fun syncSelectionUi() {
    if (!selectionMode) return
    if (selectionBounds() == null && !mouseSelection) {
      // Scrolled out of the viewport (or collapsed): drop the whole selection
      // so the UI and terminal state never disagree.
      clearSelection()
    } else {
      actionMode?.invalidateContentRect()
    }
  }

  private fun clearSelection() {
    synchronized(vtLock) {
      if (handle != 0L) GhosttyVt.nativeClearSelection(handle)
    }
    selectionMode = false
    mouseSelection = false
    draggingHandle = HANDLE_NONE
    pressLink = null
    actionMode?.finish()
    scheduleFrame()
  }

  private fun selectAllContent() {
    val ok = synchronized(vtLock) { handle != 0L && GhosttyVt.nativeSelectAll(handle) }
    if (ok) {
      selectionMode = true
      scheduleFrame()
      if (actionMode == null) startTerminalActionMode() else actionMode?.invalidate()
    }
  }

  /** False when nothing was copied: no text, or too much for the clipboard. */
  private fun setClipboard(text: String): Boolean {
    if (text.isEmpty()) return false
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    return try {
      clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
      true
    } catch (e: RuntimeException) {
      false
    }
  }

  // Copy then give the keyboard back, so typing goes on right away (issue #101).
  private fun copySelection() {
    val bytes = synchronized(vtLock) {
      if (handle == 0L) null else GhosttyVt.nativeSelectionText(handle)
    } ?: return
    val text = String(bytes, Charsets.UTF_8)
    clearSelection()
    lastClipText = text
    lastUserCopyAt = SystemClock.uptimeMillis()
    post {
      setClipboard(text)
      requestFocus()
    }
  }

  private fun pasteFromClipboard() {
    if (handle == 0L) return
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 } ?: return
    val text = clip.getItemAt(0).coerceToText(context)?.toString()
    if (text.isNullOrEmpty()) return
    if (selectionMode) clearSelection() else actionMode?.finish()
    pasteText(text)
  }

  private fun sendPaste(bytes: ByteArray) {
    val encoded = synchronized(vtLock) {
      if (handle == 0L) null else GhosttyVt.nativeEncodePaste(handle, bytes)
    } ?: return
    if (selectionMode) clearSelection() else actionMode?.finish()
    resetIme()
    sendBytes(encoded)
  }

  /** Its menu floats over everything, so it goes when the terminal does. What is selected stays. */
  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (visibility != VISIBLE) {
      actionMode?.finish()
      slide = null
      Pictures.forget(this)
    }
    seenChanged()
  }

  private fun startTerminalActionMode() {
    val current = actionMode
    if (current != null) {
      current.invalidate()
      current.invalidateContentRect()
      return
    }
    actionMode = startActionMode(
      object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
          menu.add(Menu.NONE, MENU_COPY, 0, android.R.string.copy)
          menu.add(Menu.NONE, MENU_PASTE, 1, android.R.string.paste)
          menu.add(Menu.NONE, MENU_SELECT_ALL, 2, android.R.string.selectAll)
          menu.add(Menu.NONE, MENU_OPEN_LINK, 3, R.string.terminal_open_link)
          return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
          menu.findItem(MENU_COPY)?.isVisible = selectionMode
          menu.findItem(MENU_OPEN_LINK)?.isVisible = pressLink != null
          return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
          when (item.itemId) {
            MENU_COPY -> copySelection()
            MENU_PASTE -> pasteFromClipboard()
            MENU_SELECT_ALL -> selectAllContent()
            MENU_OPEN_LINK -> {
              val link = pressLink
              clearSelection()
              if (link != null) onLink?.invoke(link, lastPressCol * cellWidth, (lastPressRow + 1f) * cellHeight)
            }
            else -> return false
          }
          return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
          actionMode = null
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
          outRect.set(selectionContentRect())
          outRect.offset(0, -between.px)
        }
      },
      ActionMode.TYPE_FLOATING
    )
  }

  private fun selectionContentRect(): Rect {
    val bounds = selectionBounds()
    return if (bounds != null) {
      val (top, topCol, bottom, bottomCol) = bounds
      val singleRow = top == bottom
      Rect(
        if (singleRow) (topCol * cellWidth).toInt() else 0,
        top * cellHeight,
        if (singleRow) ((bottomCol + 1 + selEndExtraCols(bottom)) * cellWidth).toInt() else width,
        (bottom + 1) * cellHeight
      )
    } else {
      Rect(
        (lastPressCol * cellWidth).toInt(),
        lastPressRow * cellHeight,
        ((lastPressCol + 1) * cellWidth).toInt(),
        (lastPressRow + 1) * cellHeight
      )
    }
  }

  /** Returns which handle (start/end) is under the touch, arming the drag anchor. */
  private fun hitTestHandle(x: Float, y: Float): Int {
    val bounds = selectionBounds() ?: return HANDLE_NONE
    val (top, topCol, bottom, bottomCol) = bounds
    val slop = HANDLE_HIT_SLOP_DP * resources.displayMetrics.density
    val startX = topCol * cellWidth
    val startY = (top + 1) * cellHeight + handleRadius
    val endX = (bottomCol + 1 + selEndExtraCols(bottom)) * cellWidth
    val endY = (bottom + 1) * cellHeight + handleRadius
    val inText = y + between.px
    val distStart = hypot(x - startX, inText - startY)
    val distEnd = hypot(x - endX, inText - endY)
    return when {
      distEnd <= slop && distEnd <= distStart -> {
        dragAnchorCol = topCol
        dragAnchorRow = top
        dragBiasRows = 1
        HANDLE_END
      }
      distStart <= slop -> {
        dragAnchorCol = bottomCol
        dragAnchorRow = bottom
        dragBiasRows = 1
        HANDLE_START
      }
      else -> HANDLE_NONE
    }
  }

  private fun dragSelection(x: Float, y: Float) {
    val col = colAt(x)
    val row = (((y + between.px) / cellHeight).toInt() - dragBiasRows).coerceIn(0, rows - 1)
    synchronized(vtLock) {
      if (handle == 0L) return
      GhosttyVt.nativeSetSelection(handle, dragAnchorCol, dragAnchorRow, col, row)
    }
    magnifier?.show(x, y)
    scheduleFrame()
  }

  private fun drawSelectionHandles(canvas: Canvas) {
    if (!selectionMode || mouseSelection) return
    val bounds = selectionBounds() ?: return
    val (top, topCol, bottom, bottomCol) = bounds
    handlePaint.color = HANDLE_COLOR
    val stem = max(2f, resources.displayMetrics.density * 2)
    val startX = topCol * cellWidth
    val startTop = ((top + 1) * cellHeight).toFloat()
    canvas.drawRect(startX - stem / 2, startTop - cellHeight / 3f, startX + stem / 2, startTop + handleRadius, handlePaint)
    canvas.drawCircle(startX, startTop + handleRadius, handleRadius, handlePaint)
    val endX = (bottomCol + 1 + selEndExtraCols(bottom)) * cellWidth
    val endTop = ((bottom + 1) * cellHeight).toFloat()
    canvas.drawRect(endX - stem / 2, endTop - cellHeight / 3f, endX + stem / 2, endTop + handleRadius, handlePaint)
    canvas.drawCircle(endX, endTop + handleRadius, handleRadius, handlePaint)
  }

  // ── Cursor blink ──

  private fun wantsBlink(): Boolean {
    return cursorBlinks && cursorVisible && isAttachedToWindow && seen() && hasWindowFocus() &&
      Settings.Global.getFloat(
        context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
      ) != 0f
  }

  private fun syncBlinkTimer() {
    val wants = wantsBlink()
    if (wants && !blinkScheduled) {
      blinkScheduled = true
      postDelayed(blinkRunnable, BLINK_INTERVAL_MS)
    } else if (!wants && blinkScheduled) {
      blinkScheduled = false
      removeCallbacks(blinkRunnable)
      if (!blinkPhaseOn) {
        blinkPhaseOn = true
        invalidate()
      }
    }
  }

  /** Show a solid cursor and restart the blink interval (any input/output). */
  private fun holdBlinkSolid() {
    if (!blinkPhaseOn) {
      blinkPhaseOn = true
      invalidate()
    }
    if (blinkScheduled) {
      removeCallbacks(blinkRunnable)
      postDelayed(blinkRunnable, BLINK_INTERVAL_MS)
    }
  }

  override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
    super.onWindowFocusChanged(hasWindowFocus)
    syncBlinkTimer()
  }

  override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
    super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    if (focusEvents) GhosttyVt.nativeEncodeFocus(gainFocus)?.let { shellWriter()?.write(it) }
    removeCallbacks(letKeyboardGo)
    // Another terminal takes over within a moment, and then the keyboard stays up.
    if (!gainFocus) postDelayed(letKeyboardGo, 150)
    invalidate()
  }

  /** Android leaves the keyboard with a view that is hidden: what is typed on another page would run in the shell. */
  private val letKeyboardGo = Runnable {
    val keyboard = context.getSystemService(InputMethodManager::class.java)
    if (!isFocused && keyboard?.isActive(this) == true) {
      keyboard.hideSoftInputFromWindow(windowToken, 0)
      keyboard.restartInput(this)
    }
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    syncBlinkTimer()
    followDensity()
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    syncBlinkTimer()
  }

  private fun paintFor(flags: Int, codepoint: Int): Paint = when {
    symbolsPaint != null &&
      (codepoint in PUA_BMP_FIRST..PUA_BMP_LAST || codepoint >= PUA_SUPPLEMENTARY_FIRST) &&
      !textPaint.hasGlyph(String(Character.toChars(codepoint))) ->
      symbolsPaint
    flags and FLAG_BOLD != 0 && flags and FLAG_ITALIC != 0 -> boldItalicPaint
    flags and FLAG_BOLD != 0 -> boldPaint
    flags and FLAG_ITALIC != 0 -> italicPaint
    else -> textPaint
  }

  /** Draws one row. The [tail] is not part of the screen, so nothing but its picture is kept. */
  private fun drawRowRecord(buf: ByteBuffer, canvas: Canvas, snapCols: Int, tail: Boolean = false) {
    val rowIndex = buf.int
    val selStart = buf.int
    val selEnd = buf.int
    val textUnits = buf.int
    if (!tail && rowIndex < rowSelStart.size) {
      rowSelStart[rowIndex] = selStart
      rowSelEnd[rowIndex] = selEnd
      rowSelEndWide[rowIndex] = false
    }
    val cellsPos = buf.position()
    val textPos = cellsPos + snapCols * CELL_RECORD_BYTES

    buf.position(textPos)
    if (textUnits > rowChars.size) rowChars = CharArray(textUnits)
    for (i in 0 until textUnits) rowChars[i] = buf.char
    val nextRecord = textPos + textUnits * 2 + if (textUnits % 2 != 0) 2 else 0

    buf.position(cellsPos)
    val colCount = minOf(snapCols, cellFg.size)
    for (col in 0 until snapCols) {
      val fg = buf.int
      val bg = buf.int
      val textOff = buf.short.toInt() and 0xFFFF
      val textLen = buf.short.toInt() and 0xFFFF
      val flags = buf.short.toInt() and 0xFFFF
      buf.short // pad
      if (col >= colCount) continue
      if (!tail && col == selEnd && flags and FLAG_WIDE != 0 && rowIndex < rowSelEndWide.size) {
        rowSelEndWide[rowIndex] = true
      }
      val selected = selStart >= 0 && col >= selStart && col <= selEnd
      val colors = resolveCellColors(fg, bg, flags, selected, defaultFg, defaultBg, selectionFg, selectionBg)
      cellFg[col] = packedFg(colors)
      cellBg[col] = packedBg(colors)
      cellTextOff[col] = textOff
      cellTextLen[col] = textLen
      cellFlags[col] = flags
    }
    buf.position(nextRecord)
    if (!tail && rowIndex < rowText.size) recordRowText(rowIndex, colCount)

    val top = if (tail) 0f else (rowIndex * cellHeight).toFloat()
    val bottom = top + cellHeight

    // Background pass: row clear, then per-cell backgrounds.
    fillPaint.color = defaultBg
    canvas.drawRect(0f, top, canvas.width.toFloat(), bottom, fillPaint)
    for (col in 0 until colCount) {
      val bg = cellBg[col]
      if (bg == defaultBg) continue
      val width = if (cellFlags[col] and FLAG_WIDE != 0) cellWidth * 2 else cellWidth
      val x = col * cellWidth
      fillPaint.color = bg
      canvas.drawRect(x, top, x + width, bottom, fillPaint)
    }

    // Text pass. Runs of plain cells with one style are drawn together so the font can join
    // ligatures, as long as the run still fits the grid; anything else is drawn cell by cell.
    var col = 0
    while (col < colCount) {
      val flags = cellFlags[col]
      val len = cellTextLen[col]
      if (len == 0 || flags and FLAG_SPACER != 0 || flags and FLAG_INVISIBLE != 0) {
        col++
        continue
      }
      val codepoint = Character.codePointAt(rowChars, cellTextOff[col])
      val paint = paintFor(flags, codepoint)
      var end = col + 1
      if (paint !== symbolsPaint && flags and FLAG_WIDE == 0) {
        while (end < colCount && runContinues(col, end, paint)) end++
      }
      paint.color = cellFg[col]
      if (flags and FLAG_FAINT != 0) paint.alpha = 160
      val x = col * cellWidth
      val runChars = cellTextOff[end - 1] + cellTextLen[end - 1] - cellTextOff[col]
      if (end - col > 1 && abs(paint.measureText(rowChars, cellTextOff[col], runChars) - (end - col) * cellWidth) < 0.5f) {
        canvas.drawText(rowChars, cellTextOff[col], runChars, x, top + baseline, paint)
      } else {
        for (c in col until end) {
          canvas.drawText(rowChars, cellTextOff[c], cellTextLen[c], c * cellWidth, top + baseline, paint)
        }
      }
      for (c in col until end) {
        val cFlags = cellFlags[c]
        val cx = c * cellWidth
        val runWidth = if (cFlags and FLAG_WIDE != 0) cellWidth * 2 else cellWidth
        if (cFlags and FLAG_UNDERLINE != 0) {
          canvas.drawRect(cx, bottom - underlineThickness, cx + runWidth, bottom, paint)
        }
        if (cFlags and FLAG_STRIKETHROUGH != 0) {
          val mid = top + cellHeight / 2f
          canvas.drawRect(cx, mid - underlineThickness / 2, cx + runWidth, mid + underlineThickness / 2, paint)
        }
      }
      paint.alpha = 255
      col = end
    }
  }

  private fun runContinues(start: Int, next: Int, paint: Paint): Boolean {
    val flags = cellFlags[next]
    if (cellTextLen[next] != 1 || flags and (FLAG_SPACER or FLAG_INVISIBLE or FLAG_WIDE) != 0) return false
    if (cellFg[next] != cellFg[start] || flags and STYLE_MASK != cellFlags[start] and STYLE_MASK) return false
    // Text of consecutive cells must sit next to each other in the row blob.
    if (cellTextOff[next] != cellTextOff[next - 1] + cellTextLen[next - 1]) return false
    val ch = rowChars[cellTextOff[next]]
    return !Character.isSurrogate(ch) && paintFor(flags, ch.code) === paint
  }

  private fun recordRowText(rowIndex: Int, colCount: Int) {
    val text = StringBuilder(colCount)
    val starts = IntArray(colCount)
    for (col in 0 until colCount) {
      val flags = cellFlags[col]
      if (flags and FLAG_SPACER != 0) {
        starts[col] = -1
        continue
      }
      starts[col] = text.length
      val len = cellTextLen[col]
      if (len == 0 || flags and FLAG_INVISIBLE != 0) text.append(' ') else text.append(rowChars, cellTextOff[col], len)
    }
    rowText[rowIndex] = text.toString()
    rowCellStart[rowIndex] = starts
  }

  private fun viewportLines(): List<String> = rowText.map { it?.trimEnd().orEmpty() }

  override fun onDraw(canvas: Canvas) {
    canvas.drawColor(defaultBg)
    canvas.save()
    canvas.translate(0f, -between.px.toFloat())
    bitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    if (between.px != 0 && tailReady) tail?.let { canvas.drawBitmap(it, 0f, (rows * cellHeight).toFloat(), null) }
    drawSlide(canvas)
    drawCursor(canvas)
    drawPreedit(canvas)
    drawSelectionHandles(canvas)
    canvas.restore()
    drawScrollIndicator(canvas)
  }

  private fun drawScrollIndicator(canvas: Canvas) {
    if (scrollbarTotal <= scrollbarLen) return
    val elapsed = SystemClock.uptimeMillis() - lastScrollActivityAt
    if (elapsed > SCROLLBAR_FADE_END_MS) return
    val alpha = if (elapsed <= SCROLLBAR_FADE_START_MS) {
      255
    } else {
      (255 * (SCROLLBAR_FADE_END_MS - elapsed) / (SCROLLBAR_FADE_END_MS - SCROLLBAR_FADE_START_MS)).toInt()
    }
    val density = resources.displayMetrics.density
    val barWidth = 3 * density
    val right = width - 2 * density
    val trackHeight = height.toFloat()
    val top = trackHeight * scrollbarOffset / scrollbarTotal
    val thumbHeight = max(16 * density, trackHeight * scrollbarLen / scrollbarTotal)
    scrollbarPaint.color = SCROLLBAR_COLOR
    scrollbarPaint.alpha = alpha
    canvas.drawRect(right - barWidth, top, right, (top + thumbHeight).coerceAtMost(trackHeight), scrollbarPaint)
    if (elapsed > SCROLLBAR_FADE_START_MS) invalidate()
  }

  private fun drawCursor(canvas: Canvas) {
    if (!cursorVisible || cursorX < 0 || cursorY < 0) return
    if (cursorBlinks && blinkScheduled && !blinkPhaseOn && hasFocus()) return
    val x = cursorX * cellWidth
    val top = (cursorY * cellHeight).toFloat()
    val bottom = top + cellHeight
    cursorPaint.color = if (cursorColor != 0) cursorColor else defaultFg
    // Without focus the cursor is an outline, like other terminals.
    val style = if (!hasFocus() && cursorStyle == CURSOR_STYLE_BLOCK) CURSOR_STYLE_BLOCK_HOLLOW else cursorStyle
    when (style) {
      CURSOR_STYLE_BAR -> {
        cursorPaint.style = Paint.Style.FILL
        canvas.drawRect(x, top, x + underlineThickness * 2, bottom, cursorPaint)
      }
      CURSOR_STYLE_UNDERLINE -> {
        cursorPaint.style = Paint.Style.FILL
        canvas.drawRect(x, bottom - underlineThickness * 2, x + cellWidth, bottom, cursorPaint)
      }
      CURSOR_STYLE_BLOCK_HOLLOW -> {
        cursorPaint.style = Paint.Style.STROKE
        cursorPaint.strokeWidth = underlineThickness
        canvas.drawRect(x, top, x + cellWidth, bottom, cursorPaint)
      }
      else -> {
        cursorPaint.style = Paint.Style.FILL
        canvas.drawRect(x, top, x + cellWidth, bottom, cursorPaint)
        // Redraw the character under a solid block in the accent color.
        val text = rowText.getOrNull(cursorY)
        val starts = rowCellStart.getOrNull(cursorY)
        if (text != null && starts != null && cursorX < starts.size && starts[cursorX] >= 0) {
          val start = starts[cursorX]
          val end = (cursorX + 1 until starts.size).map { starts[it] }.firstOrNull { it >= 0 } ?: text.length
          val ch = text.substring(start, end)
          if (ch.isNotBlank()) {
            textPaint.color = cursorAccent ?: defaultBg
            canvas.drawText(ch, x, top + baseline, textPaint)
          }
        }
      }
    }
  }

  private fun drawPreedit(canvas: Canvas) {
    val text = ime.preedit
    if (text.isEmpty() || cursorX < 0 || cursorY < 0) return
    val x = cursorX * cellWidth
    val top = (cursorY * cellHeight).toFloat()
    val w = preeditPaint.measureText(text)
    fillPaint.color = defaultBg
    canvas.drawRect(x, top, x + w, top + cellHeight, fillPaint)
    preeditPaint.color = defaultFg
    canvas.drawText(text, x, top + baseline, preeditPaint)
    canvas.drawRect(x, top + cellHeight - underlineThickness, x + w, top + cellHeight, preeditPaint)
  }

  // ── Accessibility ──

  private fun screenReaderOn(): Boolean =
    context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

  // The cursor row, or the last row with text when the cursor is unknown.
  private fun reportPromptLine() {
    if (destroyed || !promptWatch || !seen()) return
    val line = (rowText.getOrNull(cursorY) ?: rowText.lastOrNull { !it.isNullOrBlank() })
      ?.trimEnd().orEmpty()
    if (line == lastPromptLine) return
    lastPromptLine = line
    onPromptLine?.invoke(line)
  }

  private fun announceOutput() {
    val now = viewportLines()
    val fresh = OutputAnnouncer.newLines(announcedLines, now)
    announcedLines = now
    if (fresh.isNotEmpty()) {
      @Suppress("DEPRECATION")
      announceForAccessibility(fresh.joinToString("\n"))
    }
  }

  override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
    super.onInitializeAccessibilityNodeInfo(info)
    info.className = "android.widget.EditText"
    info.isEditable = true
    info.text = viewportLines().joinToString("\n").trimEnd()
  }

  // ── Input ──

  override fun onTouchEvent(event: MotionEvent): Boolean {
    // A mouse is not a finger: clicks, drags and buttons work like on a desktop.
    if (isMouse(event)) return handleMouseTouch(event)
    if (event.actionMasked == MotionEvent.ACTION_DOWN) stopScrolling()
    scaleDetector.onTouchEvent(event)
    if (scaleDetector.isInProgress) {
      if (draggingHandle != HANDLE_NONE) {
        draggingHandle = HANDLE_NONE
        magnifier?.dismiss()
      }
      // Keep the tap/long-press detector's stream consistent; its callbacks
      // are guarded on isInProgress.
      gestureDetector.onTouchEvent(event)
      return true
    }
    if (selectionMode) {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          draggingHandle = hitTestHandle(event.x, event.y)
          if (draggingHandle != HANDLE_NONE) {
            // Hide the toolbar while dragging; it comes back on release.
            actionMode?.finish()
            return true
          }
        }
        MotionEvent.ACTION_MOVE -> if (draggingHandle != HANDLE_NONE) {
          dragSelection(event.x, event.y)
          return true
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
          if (draggingHandle != HANDLE_NONE) {
            draggingHandle = HANDLE_NONE
            magnifier?.dismiss()
            startTerminalActionMode()
            return true
          }
      }
    }
    return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
  }

  override fun onCheckIsTextEditor(): Boolean = isFocused

  override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
    if (!isFocused) return null
    // Plain text with no suggestions: Japanese, Chinese and Korean keyboards and voice typing
    // work (a password field turns them off), and no caps flag means no capital first letter.
    outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
      InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
      InputType.TYPE_TEXT_FLAG_MULTI_LINE
    outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
      EditorInfo.IME_FLAG_NO_FULLSCREEN or
      EditorInfo.IME_FLAG_NO_EXTRACT_UI or
      EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    outAttrs.initialCapsMode = 0
    val before = ime.textBeforeCursor(IME_CONTEXT)
    outAttrs.initialSelStart = before.length
    outAttrs.initialSelEnd = before.length
    cjkKeyboard = isCjkKeyboard()
    tellsCursor = false
    return TerminalInputConnection()
  }

  private fun isCjkKeyboard(): Boolean {
    val imm = context.getSystemService(InputMethodManager::class.java) ?: return false
    val tag = try {
      imm.currentInputMethodSubtype?.languageTag.orEmpty()
    } catch (e: RuntimeException) {
      ""
    }
    return tag.startsWith("ja") || tag.startsWith("zh") || tag.startsWith("ko")
  }

  // The keyboard wants to know where the cursor is, to put its accent picker there.
  private var tellsCursor = false
  private var toldCursor: Triple<Int, Int, Int>? = null

  private fun tellCursor() {
    if (cursorX < 0 || cursorY < 0) return
    val at = IntArray(2)
    getLocationOnScreen(at)
    val now = Triple(cursorX, cursorY, at[0] * 100_000 + at[1])
    if (now == toldCursor) return
    toldCursor = now
    val before = ime.textBeforeCursor(IME_CONTEXT).length
    val x = cursorX * cellWidth
    val top = (cursorY * cellHeight).toFloat()
    context.getSystemService(InputMethodManager::class.java)?.updateCursorAnchorInfo(
      this,
      CursorAnchorInfo.Builder()
        .setMatrix(Matrix().apply { setTranslate(at[0].toFloat(), at[1].toFloat()) })
        .setSelectionRange(before, before)
        .setInsertionMarkerLocation(x, top, top + cellHeight, top + cellHeight, CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
        .build(),
    )
  }

  private fun syncImeSelection() {
    val imm = context.getSystemService(InputMethodManager::class.java) ?: return
    val before = ime.textBeforeCursor(IME_CONTEXT).length
    // Without the composing range the keyboard thinks its word is gone and starts over.
    val composing = ime.composingRange(IME_CONTEXT)
    val marked = ime.markedText(IME_CONTEXT)
    imm.updateSelection(this, marked?.first ?: before, marked?.last ?: before, composing?.first ?: -1, composing?.last ?: -1)
  }

  /** Forgets the line, and has the keyboard drop its open word or it types it again. */
  private fun resetIme() {
    val composing = ime.hasComposing()
    ime.reset()
    if (composing) {
      context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
    } else {
      syncImeSelection()
    }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    return handleKeyEvent(event) || super.onKeyDown(keyCode, event)
  }

  override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
    return handleKeyEvent(event) || super.onKeyUp(keyCode, event)
  }

  internal fun handleKeyEvent(event: KeyEvent): Boolean {
    if (handle == 0L) return false
    @Suppress("DEPRECATION")
    if (event.action == KeyEvent.ACTION_MULTIPLE && event.characters != null) {
      sendText(event.characters)
      return true
    }
    val action = when (event.action) {
      KeyEvent.ACTION_DOWN -> if (event.repeatCount > 0) 2 else 1
      KeyEvent.ACTION_UP -> 0
      else -> return false
    }
    if (action == 1 && event.isCtrlPressed && event.isShiftPressed) {
      when (event.keyCode) {
        KeyEvent.KEYCODE_C -> {
          copySelection()
          return true
        }
        KeyEvent.KEYCODE_V -> {
          pasteFromClipboard()
          return true
        }
      }
    }
    // Sticky key row modifiers apply to hardware keys too.
    val stickyMeta = if (action == 1) stickyMeta() else 0
    if (stickyMeta != 0) consumeSticky()
    var metaState = event.metaState or stickyMeta
    // AltGr types symbols on many layouts, so it is not Alt for the shell.
    val altGr = metaState and KeyEvent.META_ALT_RIGHT_ON != 0 && metaState and KeyEvent.META_ALT_LEFT_ON == 0
    if (altGr) metaState = metaState and (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON).inv()
    val charMeta = if (altGr) {
      event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK).inv()
    } else {
      metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK or KeyEvent.META_ALT_MASK).inv()
    }
    val unicode = event.getUnicodeChar(charMeta)
    // Dead keys, like AltGr+2 then u for ü: the accent waits for the next letter.
    if (unicode != 0 && unicode and KeyCharacterMap.COMBINING_ACCENT != 0) {
      if (action == 1) pendingAccent = unicode and KeyCharacterMap.COMBINING_ACCENT_MASK
      return true
    }
    var typed = unicode
    if (pendingAccent != 0 && action == 1 && !KeyEvent.isModifierKey(event.keyCode)) {
      val accent = pendingAccent
      pendingAccent = 0
      val composed = if (unicode != 0) DeadKeys.compose(accent, unicode) else 0
      if (composed != 0) {
        typed = composed
      } else if (unicode != 0) {
        // No such letter: type the accent on its own, then the key.
        sendText(String(Character.toChars(DeadKeys.spacing(accent))))
      }
    }
    val utf8 = if (typed != 0) String(Character.toChars(typed)).toByteArray(Charsets.UTF_8) else null
    // A typed letter stays in the keyboard's context, so its long press accent picker can replace
    // it. Any other key forgets the line.
    val printable = typed != 0 && !Character.isISOControl(typed) &&
      metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK or KeyEvent.META_ALT_MASK) == 0
    if (action == 1 && !printable && !KeyEvent.isModifierKey(event.keyCode)) ime.reset()
    val unshifted = event.getUnicodeChar(0)
    val bytes = encodeKey(event.keyCode, action, metaState, unshifted, utf8) ?: return false
    if (bytes.isEmpty()) return false
    sendBytes(bytes)
    if (printable && action != 0) {
      if (ime.hasComposing()) ime.reset()
      ime.commit(String(Character.toChars(typed)))
      syncImeSelection()
    }
    return true
  }

  private inner class TerminalInputConnection :
    BaseInputConnection(this@GhosttyTerminalView, false) {
    private fun apply(edit: ImeShadow.Edit) {
      applyEdit(edit)
      syncImeSelection()
      invalidate()
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ime.textBeforeCursor(n)

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""

    override fun getSelectedText(flags: Int): CharSequence? = ime.markedText(IME_CONTEXT)?.let { ime.textBeforeCursor(IME_CONTEXT).substring(it.first, it.last) }

    override fun requestCursorUpdates(mode: Int): Boolean {
      tellsCursor = mode and InputConnection.CURSOR_UPDATE_MONITOR != 0
      if (tellsCursor || mode and InputConnection.CURSOR_UPDATE_IMMEDIATE != 0) {
        toldCursor = null
        tellCursor()
      }
      return true
    }

    override fun requestCursorUpdates(mode: Int, filter: Int): Boolean = requestCursorUpdates(mode)

    // Holding a key and picking an accented letter replaces the plain one in either of these ways.
    override fun setSelection(start: Int, end: Int): Boolean {
      ime.mark(start, end, IME_CONTEXT)
      syncImeSelection()
      return true
    }

    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
      apply(ime.replace(start, end, text.toString(), IME_CONTEXT))
      return true
    }

    // Never ask the keyboard for a capital letter (issue #93).
    override fun getCursorCapsMode(reqModes: Int): Int = 0

    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
      if (!ime.hasComposing()) cjkKeyboard = isCjkKeyboard()
      val value = text.toString()
      apply(ime.setComposing(value, ImeShadow.needsPreedit(value, cjkKeyboard)))
      return true
    }

    // A suggestion for the word just typed replaces it, instead of landing after it.
    override fun setComposingRegion(start: Int, end: Int): Boolean {
      ime.composeRegion(start, end, IME_CONTEXT)
      syncImeSelection()
      return true
    }

    override fun finishComposingText(): Boolean {
      apply(ime.finishComposing())
      return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
      val value = text.toString()
      if (value == "\n" && !ime.hasComposing()) {
        ime.commit(value)
        sendEnter()
        syncImeSelection()
        return true
      }
      // Several lines at once are not typed but pasted, from the keyboard's clipboard.
      if ('\n' in value && !ime.hasComposing()) {
        pasteText(value)
        return true
      }
      apply(ime.commit(value))
      return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
      val before = ime.textBeforeCursor(beforeLength)
      val known = ImeShadow.codePoints(before)
      // Units the keyboard counted beyond what it knows are one character each.
      apply(ime.deleteBefore(known + max(0, beforeLength - before.length)))
      return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
      apply(ime.deleteBefore(beforeLength))
      return true
    }

    override fun performEditorAction(actionCode: Int): Boolean {
      apply(ime.finishComposing())
      ime.reset()
      sendEnter()
      return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
      // Keyboards that look at every key hand it on here, past the window. The app's shortcuts are there.
      if (Shortcuts.idFor(event) != null && rootView.dispatchKeyEvent(event)) return true
      if (handleKeyEvent(event)) return true
      return super.sendKeyEvent(event)
    }
  }

  private companion object {
    const val FONT_SIZE_DP = 14f
    const val MIN_FONT_SIZE_DP = 4f
    const val MAX_FONT_SIZE_DP = 64f
    const val PINCH_SCALE_STEP = 0.1f
    const val INITIAL_COLS = 80
    const val INITIAL_ROWS = 24
    const val DEFAULT_SCROLLBACK = 10_000L
    const val BLINK_INTERVAL_MS = 600L
    const val SYMBOLS_FONT_ASSET = "SymbolsNerdFontMono-Regular.ttf"
    const val DEFAULT_FONT = "CaskaydiaCove NFM"
    const val LIGATURES = "'liga' on, 'calt' on"
    const val IME_CONTEXT = 256

    const val PARSE_SLICE = 64 * 1024
    const val PARSE_BUDGET_MS = 12L
    // Set on our side after a parse, next to ghostty's own event bits.
    const val EVENT_OUTPUT = 1 shl 16

    const val ANNOUNCE_DELAY_MS = 500L
    const val PROMPT_DELAY_MS = 150L
    const val BELL_MIN_GAP_MS = 150L
    // A program's clipboard write this soon after a copy by hand is dropped.
    const val USER_COPY_GUARD_MS = 3000L
    const val BELL_TONE_MS = 80
    const val BELL_VOLUME = 40

    // Nerd Font glyph ranges: BMP private-use area plus the supplementary
    // private-use planes (material icons live at U+F0000+ since v3).
    const val PUA_BMP_FIRST = 0xE000
    const val PUA_BMP_LAST = 0xF8FF
    const val PUA_SUPPLEMENTARY_FIRST = 0xF0000

    const val STYLE_MASK = FLAG_BOLD or FLAG_ITALIC or FLAG_FAINT or FLAG_UNDERLINE or FLAG_STRIKETHROUGH

    const val HANDLE_NONE = 0
    const val HANDLE_START = 1
    const val HANDLE_END = 2
    const val HANDLE_RADIUS_DP = 8f
    const val HANDLE_HIT_SLOP_DP = 24f
    const val HANDLE_COLOR = 0xFF4C8DF5.toInt()

    const val MOUSE_PRESS = 0
    const val MOUSE_RELEASE = 1
    const val MOUSE_MOTION = 2
    const val MOUSE_LEFT = 1
    const val MOUSE_RIGHT = 2
    const val MOUSE_MIDDLE = 3
    // Rows per wheel notch, as most desktop terminals scroll.
    const val WHEEL_ROWS = 3f
    // How slowly a turn of the wheel and scrolled text come to rest, in ms.
    const val WHEEL_TAU = 55f
    const val SLIDE_TAU = 40f
    // How long after a wheel step a program may take to draw.
    const val WATCH_MS = 300L
    /** So long nothing may come before a screen counts as drawn, and so long it is waited for. */
    const val SETTLE_MS = 6L
    const val HOLD_MS = 45L
    const val SYNC_MS = 150L
    const val AUTO_SCROLL_MS = 40L
    const val MOUSE_WHEEL_UP = 4
    const val MOUSE_WHEEL_DOWN = 5

    const val MENU_COPY = 1
    const val MENU_PASTE = 2
    const val MENU_SELECT_ALL = 3
    const val MENU_OPEN_LINK = 4

    const val SCROLLBAR_FADE_START_MS = 800L
    const val SCROLLBAR_FADE_END_MS = 1400L
    const val SCROLLBAR_COLOR = 0xB3AAAAAA.toInt()

    val NAMED_KEYS = mapOf(
      "Escape" to KeyEvent.KEYCODE_ESCAPE,
      "Tab" to KeyEvent.KEYCODE_TAB,
      "Enter" to KeyEvent.KEYCODE_ENTER,
      "Backspace" to KeyEvent.KEYCODE_DEL,
      "Delete" to KeyEvent.KEYCODE_FORWARD_DEL,
      "Insert" to KeyEvent.KEYCODE_INSERT,
      "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP,
      "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN,
      "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
      "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
      "Home" to KeyEvent.KEYCODE_MOVE_HOME,
      "End" to KeyEvent.KEYCODE_MOVE_END,
      "PageUp" to KeyEvent.KEYCODE_PAGE_UP,
      "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN,
    ) + (1..12).associate { "F$it" to KeyEvent.KEYCODE_F1 + it - 1 }
  }
}

/** The last picture of the terminal that scrolls. One pair for all of them: only one does at a time. */
private object Pictures {
  private var kept: Bitmap? = null
  private var spare: Bitmap? = null
  private var owner: GhosttyTerminalView? = null

  fun spare(width: Int, height: Int): Bitmap =
    spare?.takeIf { it.width == width && it.height == height } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { spare = it }

  fun keep(by: GhosttyTerminalView) { swap(); owner = by }
  fun swap() { val old = kept; kept = spare; spare = old }
  fun kept(by: GhosttyTerminalView): Bitmap? = kept.takeIf { owner === by }
  fun forget(by: GhosttyTerminalView) { if (owner === by) { owner = null; kept = null; spare = null } }
}
