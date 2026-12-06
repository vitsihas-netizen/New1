package com.example.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SettingsRepository
import com.example.model.Direction
import com.example.model.SolvePlan
import com.example.model.SolverConfig
import com.example.model.SolverState
import com.example.service.FloatingOverlayService
import com.example.service.PuzzleSolverAccessibilityService
import com.example.service.SolverController
import com.example.solver.PuzzleSolverEngine
import com.example.vision.VisionProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.random.Random

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val notificationsGranted: Boolean = true
) {
    val allCoreReady: Boolean get() = overlayGranted && accessibilityEnabled
}

data class PracticeArrow(
    val id: Int,
    val cells: List<Pair<Int, Int>>, // ordered tail -> head
    val direction: Direction,
    val cleared: Boolean = false
)

data class PracticeBoardState(
    val gridSize: Int = 8,
    val levelNumber: Int = 1,
    val arrows: List<PracticeArrow> = emptyList(),
    val hearts: Int = 3,
    val lastFeedback: String = "Tap an unblocked arrow or run the Floating Solver!",
    val solved: Boolean = false
)

class SolverViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val visionProcessor = VisionProcessor()
    private val solverEngine = PuzzleSolverEngine()

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    val config: StateFlow<SolverConfig> = SolverController.config
    val solverState: StateFlow<SolverState> = SolverController.solverState
    val overlayRunning: StateFlow<Boolean> = SolverController.overlayRunning
    val lastLivePlan: StateFlow<SolvePlan?> = SolverController.lastSolvePlan

    private val _labBitmap = MutableStateFlow<Bitmap?>(null)
    val labBitmap: StateFlow<Bitmap?> = _labBitmap.asStateFlow()

    private val _labPlan = MutableStateFlow<SolvePlan?>(null)
    val labPlan: StateFlow<SolvePlan?> = _labPlan.asStateFlow()

    private val _isAnalyzingLab = MutableStateFlow(false)
    val isAnalyzingLab: StateFlow<Boolean> = _isAnalyzingLab.asStateFlow()

    private val _labStepPreview = MutableStateFlow(0)
    val labStepPreview: StateFlow<Int> = _labStepPreview.asStateFlow()

    private val _labError = MutableStateFlow<String?>(null)
    val labError: StateFlow<String?> = _labError.asStateFlow()

    private val _practiceBoard = MutableStateFlow(generatePracticeBoard(level = 1, gridSize = 8))
    val practiceBoard: StateFlow<PracticeBoardState> = _practiceBoard.asStateFlow()

    init {
        refreshPermissions()
        SolverController.registerPersistCallback { updated ->
            viewModelScope.launch {
                settingsRepo.updateConfig { updated }
            }
        }
        viewModelScope.launch {
            settingsRepo.configFlow.collectLatest { saved ->
                SolverController.updateConfig(saved)
            }
        }
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        val overlayOk = Settings.canDrawOverlays(ctx)
        val accessibilityOk = SolverController.accessibilityConnected.value || isAccessibilityServiceEnabled()
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        _permissions.value = PermissionStatus(
            overlayGranted = overlayOk,
            accessibilityEnabled = accessibilityOk,
            notificationsGranted = notifOk
        )
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val ctx = getApplication<Application>()
        val expectedComponent = ComponentName(ctx, PuzzleSolverAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { token ->
            ComponentName.unflattenFromString(token) == expectedComponent
        }
    }

    fun syncOverlayStateOnResume() {
        refreshPermissions()
        val ctx = getApplication<Application>()
        if (SolverController.overlayRunning.value) {
            if (!Settings.canDrawOverlays(ctx)) {
                SolverController.setOverlayRunning(false)
                return
            }
            if (!SolverController.ensureOverlayAliveOrClearFlag()) {
                val intent = Intent(ctx, FloatingOverlayService::class.java)
                    .setAction(FloatingOverlayService.ACTION_ENSURE_VISIBLE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(intent)
                } else {
                    ctx.startService(intent)
                }
            }
        }
    }

    fun recenterOverlay() {
        val ctx = getApplication<Application>()
        if (!Settings.canDrawOverlays(ctx)) return
        if (!SolverController.recenterOrRevealOverlay()) {
            val intent = Intent(ctx, FloatingOverlayService::class.java)
                .setAction(FloatingOverlayService.ACTION_RECENTER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    fun toggleOverlayService() {
        val ctx = getApplication<Application>()
        if (overlayRunning.value) {
            ctx.stopService(Intent(ctx, FloatingOverlayService::class.java))
        } else {
            if (!Settings.canDrawOverlays(ctx)) return
            val intent = Intent(ctx, FloatingOverlayService::class.java)
                .setAction(FloatingOverlayService.ACTION_RECENTER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    fun openBoxEditorOverlay(): Boolean {
        val ctx = getApplication<Application>()
        if (!Settings.canDrawOverlays(ctx)) return false
        if (!overlayRunning.value) {
            val intent = Intent(ctx, FloatingOverlayService::class.java)
                .setAction(FloatingOverlayService.ACTION_ENSURE_VISIBLE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
        SolverController.openBoxEditor()
        return true
    }

    fun updateConfig(transform: (SolverConfig) -> SolverConfig) {
        viewModelScope.launch {
            settingsRepo.updateConfig(transform)
        }
    }

    fun resetConfigDefaults() {
        viewModelScope.launch {
            settingsRepo.updateConfig { SolverConfig() }
        }
    }

    fun analyzePhotoUri(uri: Uri) {
        viewModelScope.launch {
            _isAnalyzingLab.value = true
            _labError.value = null
            try {
                val bitmap = withContext(Dispatchers.IO) { decodeScaledBitmap(uri) }
                if (bitmap == null) {
                    _labError.value = "Could not decode selected image."
                    _isAnalyzingLab.value = false
                    return@launch
                }
                _labBitmap.value = bitmap
                val plan = withContext(Dispatchers.Default) {
                    val analysis = visionProcessor.analyzeBitmap(bitmap, config.value)
                    solverEngine.buildSolvePlan(analysis)
                }
                _labPlan.value = plan
                _labStepPreview.value = 0
            } catch (t: Throwable) {
                _labError.value = t.message ?: "Failed to analyze screenshot"
            } finally {
                _isAnalyzingLab.value = false
            }
        }
    }

    fun reanalyzeCurrentLabBitmap() {
        val bmp = _labBitmap.value ?: return
        viewModelScope.launch {
            _isAnalyzingLab.value = true
            val plan = withContext(Dispatchers.Default) {
                val analysis = visionProcessor.analyzeBitmap(bmp, config.value)
                solverEngine.buildSolvePlan(analysis)
            }
            _labPlan.value = plan
            _labStepPreview.value = 0
            _isAnalyzingLab.value = false
        }
    }

    fun generateAndAnalyzeSyntheticScreenshot() {
        viewModelScope.launch {
            _isAnalyzingLab.value = true
            _labError.value = null
            val bmp = withContext(Dispatchers.Default) { renderSyntheticPuzzleScreenshot() }
            _labBitmap.value = bmp
            val plan = withContext(Dispatchers.Default) {
                val analysis = visionProcessor.analyzeBitmap(bmp, config.value)
                solverEngine.buildSolvePlan(analysis)
            }
            _labPlan.value = plan
            _labStepPreview.value = 0
            _isAnalyzingLab.value = false
        }
    }

    fun setLabStepPreview(step: Int) {
        _labStepPreview.value = step
    }

    // Practice board actions
    fun tapPracticeArrow(arrowId: Int) {
        val board = _practiceBoard.value
        if (board.solved) return
        val target = board.arrows.firstOrNull { it.id == arrowId && !it.cleared } ?: return
        val blocked = isPracticeArrowBlocked(target, board.arrows, board.gridSize)
        if (!blocked) {
            val updatedArrows = board.arrows.map {
                if (it.id == arrowId) it.copy(cleared = true) else it
            }
            val remaining = updatedArrows.count { !it.cleared }
            _practiceBoard.value = board.copy(
                arrows = updatedArrows,
                solved = remaining == 0,
                lastFeedback = if (remaining == 0) {
                    "Level ${board.levelNumber} cleared!"
                } else {
                    "Cleared arrow ${target.direction.symbol} • $remaining left"
                }
            )
        } else {
            val nextHearts = max(0, board.hearts - 1)
            _practiceBoard.value = board.copy(
                hearts = nextHearts,
                lastFeedback = if (nextHearts == 0) {
                    "Out of hearts! Resetting board or retry."
                } else {
                    "Blocked! Another arrow is in front of ${target.direction.symbol}."
                }
            )
        }
    }

    fun nextPracticeBoard(gridSize: Int = _practiceBoard.value.gridSize) {
        val nextLevel = _practiceBoard.value.levelNumber + 1
        _practiceBoard.value = generatePracticeBoard(level = nextLevel, gridSize = gridSize)
    }

    fun resetPracticeBoard(gridSize: Int = _practiceBoard.value.gridSize) {
        _practiceBoard.value = generatePracticeBoard(
            level = _practiceBoard.value.levelNumber,
            gridSize = gridSize
        )
    }

    private fun isPracticeArrowBlocked(
        arrow: PracticeArrow,
        allArrows: List<PracticeArrow>,
        gridSize: Int
    ): Boolean {
        val occupied = HashSet<Pair<Int, Int>>()
        for (other in allArrows) {
            if (!other.cleared && other.id != arrow.id) {
                occupied.addAll(other.cells)
            }
        }
        val head = arrow.cells.last()
        var cx = head.first + arrow.direction.dx
        var cy = head.second + arrow.direction.dy
        while (cx in 0 until gridSize && cy in 0 until gridSize) {
            if ((cx to cy) in occupied) return true
            cx += arrow.direction.dx
            cy += arrow.direction.dy
        }
        return false
    }

    private fun generatePracticeBoard(level: Int, gridSize: Int): PracticeBoardState {
        // Construct guaranteed-solvable interlocking arrow snakes via reverse peeling
        val rng = Random(level * 997 + gridSize * 31)
        val occupied = HashSet<Pair<Int, Int>>()
        val arrows = ArrayList<PracticeArrow>()
        var nextId = 1

        // Greedily place snakes whose exit ray to the edge is currently clear of ALREADY placed snakes?
        // Wait: if we place arrow A FIRST with clear exit, then place arrow B later, B cannot block A's exit!
        // Instead, if we place arrows in REVERSE solve order (last-to-exit placed FIRST, first-to-exit placed LAST):
        // Wait: if we place A first, and later B is placed in front of A's exit, then A is blocked by B, so B must exit before A!
        // And B's own exit ray only needs to be clear of cells occupied by arrows placed AFTER B — Wait: if B is placed LAST,
        // and B's exit ray is clear of ALL existing cells on the board, then B can ALWAYS exit first!!
        // Let's double check that!
        // Suppose we maintain `occupied` of arrows placed so far (which will exit LATER).
        // When we add a new arrow K (which will exit EARLIER than already-placed arrows):
        // K's body cannot overlap `occupied`, AND K's exit ray from head to board edge MUST NOT hit `occupied`?
        // No! If K exits FIRST, K's exit ray cannot hit anything currently on the board!
        // So if K's exit ray is clear of `occupied` at the moment K is added, then K can exit BEFORE all previously placed arrows!
        // That guarantees 100% solvability by construction!
        val attempts = gridSize * gridSize * 4
        for (attempt in 0 until attempts) {
            val hx = rng.nextInt(gridSize)
            val hy = rng.nextInt(gridSize)
            if ((hx to hy) in occupied) continue

            val dirs = Direction.entries.shuffled(rng)
            var chosenDir: Direction? = null
            for (d in dirs) {
                var rx = hx + d.dx
                var ry = hy + d.dy
                var clear = true
                while (rx in 0 until gridSize && ry in 0 until gridSize) {
                    if ((rx to ry) in occupied) {
                        clear = false
                        break
                    }
                    rx += d.dx
                    ry += d.dy
                }
                if (clear) {
                    chosenDir = d
                    break
                }
            }
            if (chosenDir == null) continue

            // Grow snake backward from head (hx, hy) so tail winds cleanly without touching occupied
            val targetLen = rng.nextInt(2, max(3, gridSize))
            val body = ArrayList<Pair<Int, Int>>()
            body.add(hx to hy)
            val localSet = HashSet<Pair<Int, Int>>()
            localSet.add(hx to hy)

            // First step behind head must align with -chosenDir so arrowhead shaft is straight
            val firstBack = (hx - chosenDir.dx) to (hy - chosenDir.dy)
            if (firstBack.first !in 0 until gridSize ||
                firstBack.second !in 0 until gridSize ||
                firstBack in occupied
            ) {
                continue
            }
            body.add(firstBack)
            localSet.add(firstBack)

            var cur = firstBack
            for (step in 2 until targetLen) {
                val neighbors = Direction.entries
                    .map { (cur.first + it.dx) to (cur.second + it.dy) }
                    .filter { (nx, ny) ->
                        nx in 0 until gridSize &&
                            ny in 0 until gridSize &&
                            (nx to ny) !in occupied &&
                            (nx to ny) !in localSet
                    }
                if (neighbors.isEmpty()) break
                val nextCell = neighbors[rng.nextInt(neighbors.size)]
                body.add(nextCell)
                localSet.add(nextCell)
                cur = nextCell
            }

            if (body.size >= 2) {
                occupied.addAll(body)
                arrows.add(
                    PracticeArrow(
                        id = nextId++,
                        cells = body.reversed(), // tail -> head
                        direction = chosenDir
                    )
                )
            }
        }

        return PracticeBoardState(
            gridSize = gridSize,
            levelNumber = level,
            arrows = arrows,
            hearts = 3,
            lastFeedback = "Generated ${arrows.size} interlocking arrows • Tap or auto-solve!",
            solved = arrows.isEmpty()
        )
    }

    private fun decodeScaledBitmap(uri: Uri): Bitmap? {
        val cr = getApplication<Application>().contentResolver
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        val maxDim = 1600
        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDim || boundsOpts.outHeight / sampleSize > maxDim) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun renderSyntheticPuzzleScreenshot(): Bitmap {
        val w = 1080
        val h = 1920
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(android.graphics.Color.WHITE)

        val board = generatePracticeBoard(level = 7, gridSize = 10)
        val boardLeft = 90f
        val boardTop = 420f
        val boardSize = 900f
        val cell = boardSize / board.gridSize

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(12, 24, 56)
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        for (arrow in board.arrows) {
            val pts = arrow.cells
            if (pts.size < 2) continue
            val path = Path()
            fun cx(c: Int) = boardLeft + (c + 0.5f) * cell
            fun cy(r: Int) = boardTop + (r + 0.5f) * cell

            path.moveTo(cx(pts[0].first), cy(pts[0].second))
            for (i in 1 until pts.size) {
                path.lineTo(cx(pts[i].first), cy(pts[i].second))
            }
            val hx = cx(pts.last().first)
            val hy = cy(pts.last().second)
            val tipX = hx + arrow.direction.dx * (cell * 0.25f)
            val tipY = hy + arrow.direction.dy * (cell * 0.25f)
            path.lineTo(tipX, tipY)
            canvas.drawPath(path, linePaint)

            // Draw chevron arrowhead
            val barb = cell * 0.24f
            val dx = arrow.direction.dx.toFloat()
            val dy = arrow.direction.dy.toFloat()
            val px = -dy
            val py = dx
            val headPath = Path().apply {
                moveTo(tipX - dx * barb + px * barb * 0.8f, tipY - dy * barb + py * barb * 0.8f)
                lineTo(tipX, tipY)
                lineTo(tipX - dx * barb - px * barb * 0.8f, tipY - dy * barb - py * barb * 0.8f)
            }
            canvas.drawPath(headPath, linePaint)
        }
        return bmp
    }
}
