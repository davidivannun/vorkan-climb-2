package com.vorkan.climb2

import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap.CompressFormat
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Region
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.net.Uri
import androidx.core.content.FileProvider
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.ToneGenerator
import android.media.AudioManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.PopupMenu
import android.app.Dialog
import android.widget.FrameLayout
import android.view.WindowManager
import android.text.TextWatcher
import android.text.Editable
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.max
import kotlin.math.atan2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private val googleLogin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val account = try {
            GoogleSignIn.getSignedInAccountFromIntent(result.data).getResult(ApiException::class.java)
        } catch (error: Exception) {
            Toast.makeText(this, "Acceso con Google cancelado o fallido: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            null
        }
        if (account != null) {
            val token = account.idToken
            if (token.isNullOrBlank()) {
                Toast.makeText(this, "Google no ha devuelto una credencial válida.", Toast.LENGTH_LONG).show()
            } else {
                FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                    .addOnCompleteListener(this) { task ->
                        if (task.isSuccessful) {
                            showGymsHome()
                        } else {
                            Toast.makeText(this, "No se pudo iniciar sesión: ${task.exception?.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                    }
            }
        }
    }

    private fun signInWithGoogle() {
        if (FirebaseApp.getApps(this).isEmpty()) {
            Toast.makeText(this, "Firebase no está configurado en esta instalación.", Toast.LENGTH_LONG).show()
            return
        }
        val resourceId = resources.getIdentifier("default_web_client_id", "string", packageName)
        if (resourceId == 0) {
            AlertDialog.Builder(this)
                .setTitle("Configuración de Google pendiente")
                .setMessage("La configuración OAuth de Google aún no está incluida en esta compilación. Puedes continuar en modo local de pruebas.")
                .setPositiveButton("Entendido", null).show()
            return
        }
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(resourceId)).requestEmail().build()
        googleLogin.launch(GoogleSignIn.getClient(this, options).signInIntent)
    }

    private lateinit var editor: HoldView
    private lateinit var status: TextView
    private var currentId: String? = null
    private var currentPhotoFile: String? = null
    private var currentName: String = ""
    private var currentGrade: String = ""
    private var activeGymId: String? = null
    private var activeCloudGymId: String? = null
    private var activeCloudGymOwner = false
    private var cloudOwnerId: String? = null
    private lateinit var editorScreen: View
    private val gymsFile by lazy { File(filesDir, "gyms-local.json") }
    private val storage: File
        get() = File(filesDir, "gyms/${activeGymId ?: "no-gym"}/problems").apply { mkdirs() }

    private fun localGyms(): JSONArray = runCatching {
        JSONArray(gymsFile.readText())
    }.getOrElse { JSONArray() }

    private val screenHistory = ArrayDeque<View>()
    private var trainingTimerStop: (() -> Unit)? = null
    private var currentScreen: View? = null
    private var restoringBackNavigation = false

    private fun navigateTo(screen: View) {
        trainingTimerStop?.invoke()
        trainingTimerStop = null
        currentScreen?.let { previous ->
            if (!restoringBackNavigation && previous !== screen && previous.tag != screen.tag) screenHistory.addLast(previous)
        }
        restoringBackNavigation = false
        currentScreen = screen
        setContentView(screen)
    }

    private fun navigateBackInApp() {
        trainingTimerStop?.invoke()
        trainingTimerStop = null
        libraryDialog?.let { dialog ->
            if (dialog.isShowing) {
                dialog.dismiss()
                return
            }
        }
        if (screenHistory.isNotEmpty()) {
            val previous = screenHistory.removeLast()
            currentScreen = previous
            // Rebuild lists without pushing the screen being left back onto history.
            restoringBackNavigation = true
            when (previous.tag as? String) {
                "MIS ENTRENAMIENTOS" -> showSavedTrainingPlans()
                "PDF IMPORTADOS" -> showImportedTrainingPdfs()
                "MIS PLANES Y SEMANAS" -> showTrainingCycles()
                "ENTRENAMIENTOS" -> showTrainingHome()
                else -> {
                    restoringBackNavigation = false
                    setContentView(previous)
                }
            }
        } else {
            finish()
        }
    }

    private fun showWelcome() {
        screenHistory.clear()
        currentScreen = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(backgroundColor)
            setPadding(dp(28), dp(32), dp(28), dp(32))
        }
        root.addView(ImageView(this).apply { setImageResource(R.drawable.vorkan_logo); scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(175), dp(175)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(24)
        })
        root.addView(TextView(this).apply {
            text = "VORKAN CLIMB 2.0"
            textSize = 29f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "TU PRÓXIMO MOVIMIENTO"
            textSize = 12f
            letterSpacing = 0.13f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            setPadding(0, dp(10), 0, dp(40))
        })
        root.addView(action("G  ENTRAR CON GOOGLE", accentColor, backgroundColor) {
            signInWithGoogle()
        }, LinearLayout.LayoutParams(-1, dp(62)))
        val configured = FirebaseApp.getApps(this).isNotEmpty() &&
            resources.getIdentifier("default_web_client_id", "string", packageName) != 0
        if (!configured) {
            root.addView(TextView(this).apply {
                text = "Estamos terminando la conexión con Google. Mientras tanto puedes seguir probando tus bloques en este móvil."
                setTextColor(mutedColor)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(24), dp(6), dp(12))
            })
            root.addView(action("CONTINUAR EN MODO LOCAL (PRUEBAS)") { showGymsHome() },
                LinearLayout.LayoutParams(-1, dp(54)))
        }
        navigateTo(root)
    }

    private fun showGymsHome() {
        screenHistory.clear()
        currentScreen = null
        val background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(13, 20, 27), Color.rgb(24, 31, 37), Color.rgb(12, 17, 23))
        )
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
        }
        val layered = FrameLayout(this)
        val scenery = ImageView(this).apply {
            setImageResource(R.drawable.file_00000000fa5081f4b5e8a14e380b09a6)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        layered.addView(scenery, FrameLayout.LayoutParams(-1, -1))
        layered.addView(View(this).apply {
            setBackgroundColor(Color.argb(105, 8, 12, 17))
        }, FrameLayout.LayoutParams(-1, -1))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(30), dp(24), dp(36))
        }
        scroll.addView(root)
        layered.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.vorkan_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        root.addView(logo, LinearLayout.LayoutParams(-1, dp(215)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(20)
        })
        root.addView(TextView(this).apply {
            text = "¿Qué vamos a hacer hoy?"
            setTextColor(Color.WHITE)
            textSize = 26f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = "Escala. Entrena. Progresa."
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(mutedColor)
            setPadding(0, 0, 0, dp(32))
        })
        fun homeAction(label: String, highlighted: Boolean, height: Int, onTap: () -> Unit): TextView {
            return action(label, if (highlighted) accentColor else panelColor,
                if (highlighted) backgroundColor else Color.WHITE, onTap).apply {
                textSize = 18f
                setBackground(GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    if (highlighted) intArrayOf(Color.rgb(255, 177, 52), Color.rgb(240, 129, 13))
                    else intArrayOf(Color.rgb(45, 57, 68), Color.rgb(29, 38, 47))
                ).apply {
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), if (highlighted) Color.rgb(255, 185, 68) else Color.rgb(59, 72, 82))
                })
                elevation = dp(5).toFloat()
                minimumHeight = dp(height)
            }
        }
        root.addView(homeAction("⌁    ROCÓDROMOS", false, 76) { showGymsMenu() },
            LinearLayout.LayoutParams(-1, dp(76)).apply { bottomMargin = dp(15) })
        root.addView(homeAction("▣    ENTRENAMIENTOS", true, 76) { showTrainingHome() },
            LinearLayout.LayoutParams(-1, dp(76)).apply { bottomMargin = dp(18) })
        root.addView(homeAction("⇥    CERRAR SESIÓN", false, 62) {
            FirebaseAuth.getInstance().signOut()
            GoogleSignIn.getClient(this, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut()
            showWelcome()
        }, LinearLayout.LayoutParams(-1, dp(62)))
        navigateTo(layered)
    }

    private fun showGymsMenu() {
        val root = cloudPage("ROCÓDROMOS", true)
        root.addView(action("☁  MIS ROCÓDROMOS") {
            showCloudGyms()
        }, LinearLayout.LayoutParams(-1, dp(68)).apply { topMargin = dp(28); bottomMargin = dp(14) })
        root.addView(action("＋  CREAR ROCÓDROMO", accentColor, backgroundColor) {
            showCreateCloudGym()
        }, LinearLayout.LayoutParams(-1, dp(68)).apply { bottomMargin = dp(14) })
        root.addView(action("⌕  BUSCAR ROCÓDROMOS") {
            showCloudDirectory()
        }, LinearLayout.LayoutParams(-1, dp(68)))
        navigateTo(root)
    }

    // Entrada independiente para el futuro módulo de entrenamientos.
    private val trainingExercises = listOf(
        "Dominadas", "Dominadas lastradas", "Dominadas asistidas", "Dominadas EMOM",
        "Suspensiones en regleta", "Suspensiones máximas", "Suspensiones intermitentes",
        "Bloque en plafón", "Bloque límite", "Bloque duro autogestionado", "Bloques por repeticiones", "Circuito de bloques",
        "Escalada continua", "Continuidad larga por movimientos", "Vías de resistencia", "Intervalos en muro",
        "Campus board", "Tracciones en anillas", "Remo en anillas",
        "Flexiones", "Fondos", "Sentadillas", "Peso muerto",
        "Plancha abdominal", "Core autogestionado", "Elevaciones de piernas", "Elevaciones de piernas colgado", "Movilidad de hombros",
        "Movilidad de cadera", "Calentamiento general", "Otro ejercicio"
    )

    private fun trainingStore(): File = File(filesDir, "vorkan-training-plans.json")

    private fun readTrainingPlans(): JSONArray = runCatching {
        JSONArray(trainingStore().readText())
    }.getOrElse { JSONArray() }

    // Los mesociclos se guardan aparte: no modifican entrenamientos manuales.
    private fun cycleStore(): File = File(filesDir, "vorkan-training-cycles.json")

    private fun readCycles(): JSONArray = runCatching {
        JSONArray(cycleStore().readText())
    }.getOrElse { JSONArray() }

    private fun showTrainingCycles() {
        val root = cloudPage("MIS PLANES Y SEMANAS")
        val cycles = readCycles()
        val manual = readTrainingPlans()
        root.addView(action("＋  CREAR PLAN DESDE ENTRENAMIENTOS GUARDADOS", accentColor, backgroundColor) {
            if (manual.length() == 0) {
                Toast.makeText(this, "Primero guarda algún entrenamiento manual", Toast.LENGTH_LONG).show()
                return@action
            }
            val names = Array(manual.length()) { manual.getJSONObject(it).optString("name") }
            val selected = BooleanArray(names.size)
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Selecciona las sesiones en orden")
                .setMultiChoiceItems(names, selected) { _, index, checked -> selected[index] = checked }
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Continuar") { _, _ ->
                    val sessions = JSONArray()
                    for (i in selected.indices) if (selected[i]) {
                        val workout = manual.getJSONObject(i)
                        sessions.put(JSONObject().put("name", workout.optString("name"))
                            .put("workoutId", workout.optString("id"))
                            .put("completed", false))
                    }
                    if (sessions.length() == 0) {
                        Toast.makeText(this, "Selecciona al menos una sesión", Toast.LENGTH_SHORT).show()
                    } else {
                        val input = EditText(this).apply {
                            hint = "Nombre del mesociclo"
                            setText("Mi plan")
                            setSingleLine(true)
                        }
                        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                            .setTitle("Nombre del plan")
                            .setView(input)
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Guardar") { _, _ ->
                                val all = readCycles()
                                all.put(JSONObject().put("id", UUID.randomUUID().toString())
                                    .put("name", input.text.toString().trim().ifBlank { "Mi plan" })
                                    .put("week", 1).put("sessions", sessions))
                                cycleStore().writeText(all.toString())
                                showTrainingCycles()
                            }.show()
                    }
                }.show()
        }, LinearLayout.LayoutParams(-1, dp(66)).apply { bottomMargin = dp(18) })
        if (cycles.length() == 0) root.addView(TextView(this).apply {
            text = "Aún no hay planes. Puedes agrupar entrenamientos guardados sin configurar fechas."
            setTextColor(mutedColor)
            textSize = 16f
        })
        for (i in 0 until cycles.length()) {
            val cycle = cycles.getJSONObject(i)
            val sessions = cycle.optJSONArray("sessions") ?: JSONArray()
            val done = (0 until sessions.length()).count { sessions.getJSONObject(it).optBoolean("completed") }
            root.addView(action("▣  ${cycle.optString("name")} · $done/${sessions.length()} sesiones") {
                showCycleDetails(cycle.optString("id"))
            }, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(10) })
        }
        navigateTo(root)
    }

    private fun showCycleDetails(id: String) {
        val all = readCycles()
        var index = -1
        for (i in 0 until all.length()) if (all.getJSONObject(i).optString("id") == id) index = i
        if (index < 0) return showTrainingCycles()
        val cycle = all.getJSONObject(index)
        val sessions = cycle.optJSONArray("sessions") ?: JSONArray()
        val root = cloudPage("PLAN · ${cycle.optString("name")}")
        val pending = (0 until sessions.length()).firstOrNull { !sessions.getJSONObject(it).optBoolean("completed") }
        root.addView(TextView(this).apply {
            text = "Semana ${cycle.optInt("week", 1)} · ${sessions.length()} sesiones\n" +
                if (pending == null) "Semana completada" else "Siguiente: ${sessions.getJSONObject(pending).optString("name")}"
            textSize = 19f
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(22))
        })
        for (j in 0 until sessions.length()) {
            val session = sessions.getJSONObject(j)
            val complete = session.optBoolean("completed")
            root.addView(action((if (complete) "✓  " else "○  ") + session.optString("name")) {
                val choices = arrayOf("Abrir entrenamiento", if (complete) "Marcar pendiente" else "Marcar completado")
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(session.optString("name"))
                    .setItems(choices) { _, option ->
                        if (option == 0) {
                            val workouts = readTrainingPlans()
                            val workout = (0 until workouts.length()).map { workouts.getJSONObject(it) }
                                .firstOrNull { it.optString("id") == session.optString("workoutId") }
                            if (workout != null) showGuidedTraining(workout)
                            else Toast.makeText(this, "No se encuentra el entrenamiento original", Toast.LENGTH_LONG).show()
                        } else {
                            session.put("completed", !complete)
                            cycleStore().writeText(all.toString())
                            showCycleDetails(id)
                        }
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(60)).apply { bottomMargin = dp(9) })
        }
        if (pending == null && sessions.length() > 0) {
            root.addView(action("SIGUIENTE SEMANA") {
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("Repetir sesiones en otra semana")
                    .setMessage("Se conservará el historial de la semana anterior solo como número de semana. Úsalo únicamente si tu entrenador mantiene las mismas sesiones.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Continuar") { _, _ ->
                        cycle.put("week", cycle.optInt("week", 1) + 1)
                        for (j in 0 until sessions.length()) sessions.getJSONObject(j).put("completed", false)
                        cycleStore().writeText(all.toString())
                        showCycleDetails(id)
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(60)))
        }
        navigateTo(root)
    }

    private val selectTrainingPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importTrainingPdf(uri)
    }

    private val selectCoachPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCoachPdf(uri)
    }

    private fun importCoachPdf(uri: Uri) {
        try {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("No se pudo abrir el PDF")
            require(bytes.size <= 15_000_000) { "PDF demasiado grande" }
            val incoming = JSONArray()
            val document = com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes)
            try {
                for (pageIndex in 0 until document.numberOfPages) {
                    val page = document.getPage(pageIndex)
                    val w = page.cropBox.width
                    val h = page.cropBox.height
                    require(page.rotation == 0) { "La plantilla debe estar en orientación original" }
                    val stripper = com.tom_roush.pdfbox.text.PDFTextStripperByArea()
                    stripper.sortByPosition = true
                    // Coordinates normalized to the coach's reference page, not exercise values.
                    val xs = floatArrayOf(42f,121f,207f,292f,378f,470f,565f)
                    val ys = floatArrayOf(185f,222f,296f,349f,417f,492f,528f,565f)
                    fun region(name: String, x: Float, y: Float, right: Float, bottom: Float) {
                        stripper.addRegion(name, android.graphics.RectF(x*w/595.2f,y*h/841.8f,right*w/595.2f,bottom*h/841.8f))
                    }
                    region("header",0f,0f,595.2f,100f)
                    region("warmup",0f,575f,595.2f,841.8f)
                    for (r in 0..6) for (c in 0..5) region("r"+r+"c"+c,xs[c],ys[r],xs[c+1],ys[r+1])
                    stripper.extractRegions(page)
                    fun cell(name: String) = stripper.getTextForRegion(name).replace(Regex("""\s+""")," ").trim()
                    val header = cell("header")
                    val month = Regex("""(?i)(ENERO|FEBRERO|MARZO|ABRIL|MAYO|JUNIO|JULIO|AGOSTO|SEPTIEMBRE|OCTUBRE|NOVIEMBRE|DICIEMBRE)\s+(\d{4})""").find(header)?.value ?: error("No se reconoce mes y año")
                    val between = Regex("""(?i)(\d+)\s*MIN\s+ENTRE\s+EJERCICIOS""").find(header)?.groupValues?.get(1)?.toInt()?.times(60) ?: error("No se reconoce descanso entre ejercicios")
                    val seriesPattern = Regex("""(?i)(\d+)\s*SER\s*/\s*(?:(\d+)\s*(MOV|DOM|REP|SEG|["”″])\s*/\s*)?(\d+)\s*MIN""")
                    val blockPattern = Regex("""(?i)\(\s*X\s*(\d+)\s*/\s*(\d+)\s*MIN\s*\)""")
                    val orderPattern = Regex("""\(\s*(\d+)\s*[º°o]\s*\)""", RegexOption.IGNORE_CASE)
                    fun parse(raw: String, order: Int): JSONObject {
                        val m = seriesPattern.find(raw) ?: error("No se reconocen las series: "+raw)
                        val blocks = blockPattern.find(raw)
                        val name = orderPattern.replace(raw.substring(0,m.range.first),"").trim(' ','-')
                        require(name.isNotBlank()) { "Ejercicio sin nombre" }
                        val unit = m.groupValues[3].uppercase()
                        val amount = m.groupValues[2].toIntOrNull()
                        val timed = unit in listOf("SEG","\"","”","″")
                        return JSONObject().put("name",name).put("order",order)
                            .put("sets",m.groupValues[1].toInt()).put("amount",amount ?: 1)
                            .put("mode",if(timed) "Tiempo" else "Repeticiones")
                            .put("rest",m.groupValues[4].toInt()*60).put("between",between)
                            .put("blocks",blocks?.groupValues?.get(1)?.toInt() ?: 1)
                            .put("blockRest",(blocks?.groupValues?.get(2)?.toInt() ?: 0)*60)
                            .put("instructions",raw).put("requiresReview",amount == null || name.contains("CONTRASTES",true) || (raw.contains(Regex("""(?i)\bX\s*\d+""")) && blocks == null))
                    }
                    fun add(name: String, items: List<JSONObject>) {
                        if(items.isEmpty()) return
                        val sorted = items.sortedBy { it.optInt("order") }
                        require(sorted.map { it.optInt("order") } == (1..sorted.size).toList()) { "Orden incompleto o duplicado: "+name }
                        incoming.put(JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("name",month+" · "+name).put("exercises",JSONArray(sorted)).put("sourceTemplate","coach-table"))
                    }
                    for(r in 0..6) {
                        val day = cell("r"+r+"c0")
                        val items = mutableListOf<JSONObject>()
                        for(c in 1..5) {
                            val raw = cell("r"+r+"c"+c)
                            if(raw.isBlank()) continue
                            val markers = orderPattern.findAll(raw).toList()
                            require(markers.isNotEmpty()) { "Celda no reconocida: "+raw }
                            for(i in markers.indices) {
                                val end = if(i+1<markers.size) markers[i+1].range.first else raw.length
                                items.add(parse(raw.substring(markers[i].range.first,end),markers[i].groupValues[1].toInt()))
                            }
                        }
                        if(items.isNotEmpty()) {
                            require(day.contains(Regex("""\d+"""))) { "Fecha no reconocida: "+day }
                            add(day,items)
                        }
                    }
                    val warm = cell("warmup")
                    if(warm.contains("CALENTAMIENTO",true)) {
                        val body = warm.substringAfter(":")
                        val items = mutableListOf<JSONObject>()
                        var start = 0
                        for(m in seriesPattern.findAll(body)) {
                            items.add(parse(body.substring(start,m.range.last+1),items.size+1))
                            start = m.range.last+1
                        }
                        require(items.isNotEmpty()) { "Calentamiento no reconocido" }
                        add("CALENTAMIENTO OPCIONAL · "+(pageIndex+1),items)
                    }
                }
            } finally { document.close() }
            require(incoming.length()>0) { "No se detectaron sesiones en la tabla" }
            val preview = (0 until incoming.length()).joinToString("\n\n") { i ->
                val p = incoming.getJSONObject(i)
                val items = p.getJSONArray("exercises")
                p.optString("name")+"\n"+(0 until items.length()).joinToString("\n\n") { j -> trainingExerciseSummary(items.getJSONObject(j)) }
            }
            AlertDialog.Builder(this,AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle("Revisar PDF del entrenador")
                .setMessage(preview).setNegativeButton("Cancelar",null).setPositiveButton("Guardar") { _,_ ->
                    runCatching {
                        val file = trainingStore()
                        val existing = if(file.exists()) JSONArray(file.readText()) else JSONArray()
                        if(file.exists()) file.copyTo(File(filesDir,"vorkan-training-backup-"+System.currentTimeMillis()+".json"))
                        for(i in 0 until incoming.length()) {
                            val p = incoming.getJSONObject(i)
                            if((0 until existing.length()).none { j -> existing.getJSONObject(j).optString("name")==p.optString("name") && existing.getJSONObject(j).optJSONArray("exercises")?.toString()==p.optJSONArray("exercises")?.toString() }) existing.put(p)
                        }
                        val atomic = android.util.AtomicFile(file)
                        val stream = atomic.startWrite()
                        try { stream.write(existing.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) } catch(e: Exception) { atomic.failWrite(stream); throw e }
                        showSavedTrainingPlans()
                    }.onFailure { Toast.makeText(this,"No se guardó: "+it.message,Toast.LENGTH_LONG).show() }
                }.show()
        } catch(e: Exception) {
            AlertDialog.Builder(this,AlertDialog.THEME_DEVICE_DEFAULT_DARK).setTitle("Revisar plantilla del entrenador").setMessage(e.message ?: "No se pudo leer el PDF").setPositiveButton("Cerrar",null).show()
        }
    }

    private fun importTrainingPdf(uri: Uri) {
        try {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("No se pudo abrir el archivo")
            if (bytes.size > 15_000_000) throw IllegalArgumentException("El PDF supera 15 MB")
            val document = com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes)
            val text = try {
                com.tom_roush.pdfbox.text.PDFTextStripper().apply { sortByPosition = true }.getText(document)
            } finally { document.close() }
            if (text.isBlank()) {
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("PDF sin texto reconocible")
                    .setMessage("Este PDF parece escaneado o no contiene texto extraíble. Aún no se admite OCR.")
                    .setPositiveButton("Cerrar", null).show()
                return
            }
            // Explicitly labeled narrative PDFs (Mesociclo 2): preserve each numbered
            // exercise as a single row, including wrapped lines and all six fields.
            // Keep this branch independent of all table importers.
            val labeledHeading = Regex("""(?i)^SEMANA\s+\d+\s*[^\p{L}\p{N}]*\s*D[IÍ]A\s+\d+.*""")
            val labeledNumber = Regex("""^\d{1,2}[.)]\s+(?!(?:Indicaciones|Intensidad|Descanso|Duraci[oó]n(?:\s+asignada)?|Series|Repeticiones)\s*:)\S.*""", RegexOption.IGNORE_CASE)
            if (text.contains(Regex("""(?i)Duraci[oó]n\s*:""")) &&
                text.contains(Regex("""(?i)Repeticiones\s*/\s*tiempo\s*:""")) &&
                text.lines().any { labeledHeading.matches(it.trim()) }) {
                val labeledSessions = JSONArray()
                var active: JSONObject? = null
                var paragraph = StringBuilder()
                fun flushLabeled() {
                    if (paragraph.isNotEmpty()) {
                        val source = paragraph.toString().trim()
                        val parsed = labeledPdfRow(source)
                        if (parsed != null) {
                            active?.getJSONArray("items")?.put(source)
                        } else if (active != null) {
                            val notes = active!!.optJSONArray("notes") ?: JSONArray().also { active!!.put("notes", it) }
                            notes.put("Ejercicio no reconocido: " + source)
                        }
                        paragraph = StringBuilder()
                    }
                }
                for (raw in text.lines()) {
                    val line = raw.trim()
                    when {
                        labeledHeading.matches(line) -> {
                            flushLabeled()
                            active = JSONObject().put("name", line).put("items", JSONArray())
                            labeledSessions.put(active)
                        }
                        active == null -> Unit
                        labeledNumber.matches(line) -> {
                            flushLabeled()
                            paragraph.append(line.replaceFirst(Regex("""^\d{1,2}[.)]\s+"""), ""))
                        }
                        paragraph.isNotEmpty() && line.isNotBlank() ->
                            paragraph.append(' ').append(line)
                    }
                }
                flushLabeled()
                if (labeledSessions.length() > 0 &&
                    (0 until labeledSessions.length()).all {
                        labeledSessions.getJSONObject(it).getJSONArray("items").length() > 0
                    }) {
                    showPdfTrainingPreview(uri, text, labeledSessions)
                    return
                }
            }
            // Alternate numeric-minute table layout (Mesociclo 2 and similar).
            // Isolated from the legacy "10 min" table parser to prevent regressions.
            if (Regex("""(?im)^Ejercicio\s+Min\s+Serie\b""").containsMatchIn(text)) {
                val numericSessions = JSONArray()
                val heading = Regex("""(?i)^SEMANA\s+\d+\s*[^\p{L}\p{N}]*\s*D[IÍ]A\s+\d+.*""")
                val rowPattern = Regex("""^(.+?)\s+(\d{1,3})\s+(\d{1,2})\s+(.+)$""")
                val rpePattern = Regex("""\s+(\d+(?:[–-]\d+)?)\s+(.+)$""")
                val restPattern = Regex("""(?i)(\d+\s*(?:[–-]\s*\d+\s*)?min(?:\s+\d+\s*s)?|\d+\s*s|libre|descanso libre|—)\s*$""")
                var active: JSONObject? = null
                var last: JSONObject? = null
                var inTable = false
                for (raw in text.lines()) {
                    val line = raw.trim().replace(Regex("""\s+"""), " ")
                    if (heading.matches(line)) {
                        active = JSONObject().put("name", line).put("items", JSONArray()).put("tableRows", JSONArray())
                        numericSessions.put(active)
                        last = null
                        inTable = false
                        continue
                    }
                    if (active == null || line.isEmpty()) continue
                    if (line.matches(Regex("""(?i)^Ejercicio\s+Min\s+Serie.*"""))) {
                        inTable = true
                        last = null
                        continue
                    }
                    if (!inTable || line == "s" || line.startsWith("MESOCICLO", true)) continue
                    val match = rowPattern.matchEntire(line)
                    if (match != null) {
                        val name = match.groupValues[1]
                        val minutes = match.groupValues[2]
                        val sets = match.groupValues[3]
                        val tail = match.groupValues[4]
                        val rpe = rpePattern.findAll(tail).firstOrNull { m ->
                            m.groupValues[1].substringBefore('–').substringBefore('-').toIntOrNull() in 1..10
                        }
                        val beforeRpe = if (rpe != null) tail.substring(0, rpe.range.first).trim() else tail
                        val rest = restPattern.find(beforeRpe)
                        val work = if (rest != null) beforeRpe.substring(0, rest.range.first).trim() else beforeRpe
                        val restText = rest?.value?.trim() ?: ""
                        last = JSONObject().put("name", name).put("duration", "$minutes min")
                            .put("sets", sets).put("work", work).put("rest", restText)
                            .put("rpe", rpe?.groupValues?.get(1) ?: "")
                            .put("indications", rpe?.groupValues?.get(2) ?: "")
                        active.getJSONArray("tableRows").put(last)
                    } else if (last != null && !line.startsWith("Duración total:", true)) {
                        // Wrapped cells may continue the name, work, rest or indications.
                        val current = last
                        val n = current.optString("name")
                        val w = current.optString("work")
                        val indications = current.optString("indications")
                        when {
                            n.endsWith(" con", true) || n.endsWith(" muy", true) ||
                                n.endsWith(" y", true) || n.endsWith(" de", true) ||
                                n.endsWith(" o", true) || n.endsWith(" peso", true) ->
                                current.put("name", "$n $line")
                            w.endsWith(" por", true) || w.endsWith("por bloque", true) ->
                                current.put("work", "$w $line")
                            else -> current.put("indications", "$indications $line".trim())
                        }
                    }
                }
                if ((0 until numericSessions.length()).any {
                    numericSessions.getJSONObject(it).getJSONArray("tableRows").length() > 0
                }) {
                    showPdfTrainingPreview(uri, text, numericSessions)
                    return
                }
            }
            // Generic five-column training tables: Exercise | Prescription | Rest | Intensity | Min.
            // Preserve column spacing to avoid confusing work with rest or RPE.
            if (Regex("""(?im)^\s*Ejercicio\s+Prescripci[oó]n\s+Descanso\s+Intensidad\s+Min\s*$""").containsMatchIn(text)) {
                val sessions = JSONArray()
                val header = Regex("""(?i)^SEMANA\s+\d+\s*[-–—]\s*D[IÍ]A\s+\d+\s*[|].*""")
                val columns = Regex("""\s{2,}""")
                val headerRow = Regex("""(?i)^Ejercicio\s+Prescripci[oó]n\s+Descanso\s+Intensidad\s+Min$""")
                var active: JSONObject? = null
                var previous: JSONObject? = null
                var inside = false
                for (raw in text.lines()) {
                    val line = raw.trim()
                    if (header.matches(line)) {
                        active = JSONObject().put("name", line).put("items", JSONArray()).put("tableRows", JSONArray())
                        sessions.put(active)
                        previous = null
                        inside = false
                        continue
                    }
                    if (headerRow.matches(line)) { inside = active != null; previous = null; continue }
                    if (!inside || active == null || line.isBlank()) continue
                    val cells = raw.trim().split(columns).filter { it.isNotBlank() }
                    if (cells.size >= 5 && cells.last().matches(Regex("""\d{1,3}""")) &&
                        cells[cells.size - 2].matches(Regex("""(?i)(?:RPE\s*)?\d+(?:\s*[-–]\s*\d+)?(?:\s*\(.*\))?|muy suave|suave"""))) {
                        val name = cells.first()
                        val prescription = cells.subList(1, cells.size - 3).joinToString(" ")
                        val rest = cells[cells.size - 3]
                        val rpe = cells[cells.size - 2]
                        val duration = cells.last()
                        previous = JSONObject().put("name", name).put("work", prescription)
                            .put("rest", rest).put("rpe", rpe)
                            .put("duration", "$duration min")
                            .put("source", raw.trim())
                        active.getJSONArray("tableRows").put(previous)
                    } else if (previous != null && cells.isNotEmpty() &&
                        !line.matches(Regex("""\d+""")) && !line.startsWith("SEMANA", true)) {
                        // Continuation lines belong to the previous row, never a new exercise.
                        val row = previous
                        if (cells.size == 1) {
                            val fragment = cells[0]
                            if (fragment.matches(Regex("""(?i)(mm|banda|controlada|asistidas|\d+\s*mm)"""))) {
                                row.put("name", row.optString("name") + " " + fragment)
                            } else {
                                row.put("work", (row.optString("work") + " " + fragment).trim())
                            }
                        } else {
                            row.put("work", (row.optString("work") + " " + cells.joinToString(" ")).trim())
                        }
                    }
                }
                if ((0 until sessions.length()).any {
                    sessions.getJSONObject(it).getJSONArray("tableRows").length() > 0
                }) {
                    showPdfTrainingPreview(uri, text, sessions)
                    return
                }
            }
            // Detect structured daily tables before the legacy prose parser.
            // Preserve whitespace: column boundaries disappear if lines are trimmed first.
            val tableSessions = JSONArray()
            var tableSession: JSONObject? = null
            val dailyHeader = Regex("""(?i)^SEMANA\s+\d+\s*[^\p{L}\p{N}]*\s*D[IÍ]A\s+\d+.*""")
            val durationMarker = Regex("""\s+(\d+)\s*min\s+""", RegexOption.IGNORE_CASE)
            val rpeMarker = Regex("""\s+(\d+(?:-\d+)?)$""")
            val seriesMarker = Regex("""^(\d+(?:\s*/\s*\d+)*(?:\s+por\s+ejercicio|\s+rotaci[oó]n)?)\s+(.+)$""", RegexOption.IGNORE_CASE)
            val restMarker = Regex("""(?i)(sin pausa|libre|(?:descansos?|pausas?)\s+incluid[oa]s?|al menos\s+\d+\s*min|\d+(?:\s*-\s*\d+)?\s*(?:min|s)\s*(?:entre|tras|aprox)|\d+(?:\s*-\s*\d+)?\s*s\b)""")
            var pending: JSONObject? = null
            fun parseTableRow(line: String): JSONObject? {
                val duration = durationMarker.find(line) ?: return null
                val name = line.substring(0, duration.range.first).trim()
                if (name.isBlank()) return null
                val suffix = line.substring(duration.range.last + 1).trim()
                val rpe = rpeMarker.find(suffix) ?: return null
                val body = suffix.substring(0, rpe.range.first).trim()
                val series = seriesMarker.find(body) ?: return null
                val remaining = series.groupValues[2]
                val rest = restMarker.find(remaining)
                return JSONObject().put("name", name)
                    .put("duration", duration.groupValues[1] + " min")
                    .put("sets", series.groupValues[1].trim())
                    .put("work", if (rest == null) remaining else remaining.substring(0, rest.range.first).trim())
                    .put("rest", if (rest == null) "" else remaining.substring(rest.range.first).trim())
                    .put("rpe", rpe.groupValues[1])
            }
            fun flushTableRow() {
                pending?.let { tableSession?.getJSONArray("tableRows")?.put(it) }
                pending = null
            }
            for (raw in text.lines()) {
                val line = raw.trim()
                if (dailyHeader.matches(line)) {
                    flushTableRow()
                    tableSession = JSONObject().put("name", line).put("items", JSONArray()).put("tableRows", JSONArray())
                    tableSessions.put(tableSession)
                    continue
                }
                if (tableSession == null || line.isBlank() || line.startsWith("Ejercicio /", true)) continue
                if (line.startsWith("Duración total:", true) || line.startsWith("Seguridad:", true)) {
                    flushTableRow()
                    continue
                }
                val parsed = parseTableRow(line)
                if (parsed != null) {
                    flushTableRow()
                    pending = parsed
                } else if (pending != null && !line.startsWith("RPE:", true) &&
                    !line.startsWith("bloque de trabajo", true)) {
                    // PDFBox wraps the name and sometimes the rest into the next physical line.
                    val current = pending!!
                    val remainder = line.replace(Regex("""\s+"""), " ").trim()
                    val rest = current.optString("rest")
                    if (remainder.equals("incluye pausas", true) ||
                        remainder.startsWith("sobrante", true) ||
                        remainder.startsWith("incluida", true)) {
                        current.put("rest", (rest + " " + remainder).trim())
                    } else if (remainder == "externa ejercicio" || remainder == "flexiones + plancha lateral 2" ||
                        remainder == "antebrazos" || remainder == "banda" ||
                        remainder == "intentos exigente" || remainder == "intensos" ||
                        remainder == "registrar grado y sensaciones" || remainder == "externa" ||
                        remainder == "recuperación") {
                        current.put("name", (current.optString("name") + " " + remainder).trim())
                    } else {
                        current.put("continuation", (current.optString("continuation") + " " + remainder).trim())
                    }
                }
            }
            flushTableRow()
            if (tableSessions.length() > 0 &&
                (0 until tableSessions.length()).any { tableSessions.getJSONObject(it).getJSONArray("tableRows").length() > 0 }) {
                showPdfTrainingPreview(uri, text, tableSessions)
                return
            }
            // Numbered narrative training documents: one numbered paragraph per exercise.
            // Join wrapped PDF lines before parsing; never split exercise instructions on semicolons.
            val numberedSessionHeader = Regex("""(?i)^SEMANA\s+\d+\s*[-–—]\s*D[IÍ]A\s+\d+\s*[|].*""")
            val numberedExercise = Regex("""^\d{1,2}[.)]\s+(?!(?:Indicaciones|Intensidad|Descanso|Duraci[oó]n|Series|Repeticiones)\s*:)\S.*""", RegexOption.IGNORE_CASE)
            if (text.lines().any { numberedSessionHeader.matches(it.trim()) } &&
                text.lines().count { numberedExercise.matches(it.trim()) } >= 5 &&
                !Regex("""(?im)^\s*Ejercicio\s+Prescripci[oó]n\s+Descanso\s+Intensidad\s+Min\s*$""").containsMatchIn(text)) {
                val narrativeSessions = JSONArray()
                var active: JSONObject? = null
                var paragraph = StringBuilder()
                fun flushNarrative() {
                    if (paragraph.isNotEmpty()) {
                        active?.getJSONArray("items")?.put(paragraph.toString().trim())
                        paragraph = StringBuilder()
                    }
                }
                for (raw in text.lines()) {
                    val line = raw.trim()
                    when {
                        numberedSessionHeader.matches(line) -> {
                            flushNarrative()
                            active = JSONObject().put("name", line).put("items", JSONArray())
                            narrativeSessions.put(active)
                        }
                        active == null || line.isBlank() -> Unit
                        numberedExercise.matches(line) -> {
                            flushNarrative()
                            paragraph.append(line.replaceFirst(Regex("""^\d{1,2}[.)]\s+"""), ""))
                        }
                        paragraph.isNotEmpty() && !line.matches(Regex("""\d+""")) ->
                            paragraph.append(' ').append(line)
                    }
                }
                flushNarrative()
                if (narrativeSessions.length() > 0) {
                    showPdfTrainingPreview(uri, text, narrativeSessions)
                    return
                }
            }
            val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
            val sections = JSONArray()
            var current: JSONObject? = null
            var week = ""
            val weekHeading = Regex("""^SEMANA(?:S)?\s+\d+(?:\s*[–—-]\s*\d+)?\b.*$""", RegexOption.IGNORE_CASE)
            val dayHeading = Regex("""^(?:D[IÍ]A\s+(?:[A-Z]|\d+)\b|OPCI[OÓ]N\s+D[IÍ]A\b).*$""", RegexOption.IGNORE_CASE)
            val sessionHeading = Regex("""^SESI[OÓ]N\s+\d+\b.*$""", RegexOption.IGNORE_CASE)
            val bullet = Regex("""^(?:[•●▪]\s*|[-–]\s+|\d+[.)]\s+)""")
            val exerciseWords = Regex("""\b(calentamiento|escalada|bloques?|v[ií]as?|suspensiones?|repeaters|dominadas?|flexiones?|remo|sentadillas?|split squat|dead bug|rotaci[oó]n externa|plancha|core|movilidad|antagonistas?|continuidad|arc|emom|tracci[oó]n|campus|estiramientos?|vuelta a la calma|fuerza general)\b""", RegexOption.IGNORE_CASE)
            val prescription = Regex("""\b\d+\s*(?:[x×]\s*\d+|(?:[–—-]\s*\d+\s*)?(?:min(?:utos?)?|s(?:eg(?:undos?)?)?|repeticiones?|rondas?|bloques?|movimientos?))\b""", RegexOption.IGNORE_CASE)
            val noteStart = Regex("""^(?:objetivo|nota|reglas?|control semanal|si aparece|si la fatiga|evita |deja |ajusta |reduce |termina |registra |no aumentes|al terminar|plan de |rpe\s+\d|intensidad)\b""", RegexOption.IGNORE_CASE)
            // Common exercise taxonomy: recognize names even without numeric parameters.
            val knownExerciseFamilies = listOf(
                "suspensiones" to Regex("""(?i)\b(suspensi[oó]n(?:es)?|hangboard|fingerboard|repeaters?|dead\s*hangs?)\b"""),
                "dominadas" to Regex("""(?i)\b(dominadas?|pull[\s-]?ups?|tracci[oó]n(?:es)?)\b"""),
                "bloques" to Regex("""(?i)\b(bloques?|boulder|búlder)\b"""),
                "travesía" to Regex("""(?i)\b(traves[ií]as?|traverses?)\b"""),
                "continuidad" to Regex("""(?i)\b(continuidad|resistencia|arc|circuitos?)\b"""),
                "escalada" to Regex("""(?i)\b(escalada|v[ií]as?|roc[oó]dromo)\b"""),
                "campus" to Regex("""(?i)\b(campus(?:\s+board)?)\b"""),
                "remo" to Regex("""(?i)\b(remo|rows?|trx)\b"""),
                "flexiones" to Regex("""(?i)\b(flexiones?|push[\s-]?ups?)\b"""),
                "rotación externa" to Regex("""(?i)\b(rotaci[oó]n(?:es)?\s+externas?)\b"""),
                "sentadillas" to Regex("""(?i)\b(sentadillas?|squats?)\b"""),
                "core" to Regex("""(?i)\b(core|plancha|dead\s*bug|abdominales?)\b"""),
                "movilidad" to Regex("""(?i)\b(movilidad|activaci[oó]n|calentamiento|estiramientos?|vuelta\s+a\s+la\s+calma)\b""")
            )
            fun classifyExercise(value: String): String? =
                knownExerciseFamilies.firstOrNull { it.second.containsMatchIn(value) }?.first
            fun isExerciseInstruction(value: String): Boolean {
                val t = value.trim()
                return t.length in 5..320 && !noteStart.containsMatchIn(t) &&
                    (classifyExercise(t) != null || exerciseWords.containsMatchIn(t)) &&
                    (prescription.containsMatchIn(t) || t.contains("4x4", true) || classifyExercise(t) != null)
            }
            // Los verbos de transición permiten separar varios ejercicios dentro de un párrafo.
            val transition = Regex("""(?i)(?:\.\s*|\s+)(?=(?:despu[eé]s\s+realiza|termina\s+con|finaliza\s+con|a continuaci[oó]n\s+realiza)\s+\d+\s*(?:minutos?|min|bloques?|series?))""")
            fun addPdfItem(raw: String) {
                val target = current ?: JSONObject().put("name", if (week.isBlank()) "Sesión sin título" else week).put("items", JSONArray()).also {
                    sections.put(it)
                    current = it
                }
                val pieces = raw.split(Regex(""";\s*(?=[^\s])""")).flatMap { it.split(transition) }
                    .map { it.trim() }.filter { it.isNotBlank() }
                for (piece in pieces) {
                    if (isExerciseInstruction(piece)) target.getJSONArray("items").put(piece)
                    else target.optJSONArray("notes")?.put(piece)
                        ?: run { target.put("notes", JSONArray().put(piece)) }
                }
            }
            val tableSection = Regex("""(?i)^.*(?:calentamiento y estiramiento|escalada.entrenamiento de fuerza.resistencia|ejercicios espec[ií]ficos|ejercicios complementarios).*""")
            val tableRow = Regex("""^\d+(?:\s*[-–]\s*\d+)?\s+.+""")
            for (line in lines) {
                when {
                    tableSection.matches(line) -> {
                        current = JSONObject().put("name", line).put("items", JSONArray())
                        sections.put(current)
                    }
                    current != null && tableRow.matches(line) -> {
                        // Structured table rows are exercises even when the name is not
                        // in the keyword dictionary (e.g. Frenchies, Superman).
                        current!!.getJSONArray("items").put(line)
                    }
                    line.startsWith("Tiempo ", true) || line.startsWith("Repeticiones ", true) || line.startsWith("Sets", true) -> Unit

                    weekHeading.matches(line) -> {
                        week = line
                        current = null
                    }
                    dayHeading.matches(line) || sessionHeading.matches(line) -> {
                        val title = if (week.isBlank()) line else "$week · $line"
                        current = JSONObject().put("name", title).put("items", JSONArray())
                        sections.put(current)
                    }
                    bullet.containsMatchIn(line) -> addPdfItem(line.replaceFirst(bullet, "").trim())
                    current != null && Regex("""(?i)^(?:hasta|descanso|pausa|recuperaci[oó]n|entre\s+(?:series|bloques|intentos))\b""").containsMatchIn(line) &&
                        current!!.getJSONArray("items").length() > 0 -> {
                        val entries = current!!.getJSONArray("items")
                        val last = entries.length() - 1
                        entries.put(last, entries.getString(last) + ". " + line)
                    }
                    current != null && isExerciseInstruction(line) -> addPdfItem(line)
                    current != null && current!!.getJSONArray("items").length() > 0 && !noteStart.containsMatchIn(line) -> {
                        // Never concatenate arbitrary table rows or headings into one exercise.
                        current!!.optJSONArray("notes")?.put(line)
                            ?: current!!.put("notes", JSONArray().put(line))
                    }
                }
            }
            // Do not present a successful import if no training sessions were identified.
            if (sections.length() == 0) {
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("No se identificaron sesiones")
                     .setMessage("Se extrajeron ${text.length} caracteres y ${lines.size} líneas, pero no se detectaron sesiones. Puedes compartir el texto extraído para diagnosticar el formato.")
                    .setNeutralButton("Compartir diagnóstico") { _, _ ->
                        val diagnostic = "VORKAN PDF diagnóstico\\nCaracteres: ${text.length}\\nLíneas: ${lines.size}\\n\\n" + text.take(18000)
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, diagnostic)
                        }, "Compartir diagnóstico PDF"))
                    }
                    .setPositiveButton("Cerrar", null).show()
                return
            }
            showPdfTrainingPreview(uri, text, sections)
        } catch (error: Exception) {
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("No se pudo leer el PDF")
                .setMessage(error.localizedMessage ?: "Archivo incompatible")
                .setPositiveButton("Cerrar", null).show()
        }
    }


    // Label-aware extraction for narrative PDFs. Keeps field boundaries intact.
    private fun labeledPdfRow(source: String): JSONObject? {
        // Use the first labeled field as the boundary. Some PDFs use a colon,
        // not a period, after the exercise name.
        val fields = Regex("""(?i)(Duraci[oó]n|Series|Repeticiones\s*/\s*tiempo|Descanso|Intensidad|Indicaciones)\s*:\s*""")
            .findAll(source).toList()
        val first = fields.firstOrNull() ?: return null
        if (!first.groupValues[1].startsWith("Duraci", true)) return null
        val name = source.substring(0, first.range.first).trim().trimEnd('.', ':', '—', '-').trim()
        if (name.isEmpty()) return null
        val row = JSONObject().put("name", name).put("source", source)
        for (i in fields.indices) {
            val key = fields[i].groupValues[1].lowercase().replace(Regex("""\s+"""), "")
            val value = source.substring(fields[i].range.last + 1,
                if (i + 1 < fields.size) fields[i + 1].range.first else source.length)
                .trim().trimEnd('.').trim()
            when {
                key.startsWith("duraci") -> row.put("duration", value)
                key == "series" -> row.put("sets", value)
                key.startsWith("repeticiones") -> row.put("work", value)
                key == "descanso" -> row.put("rest", value)
                key == "intensidad" -> row.put("rpe", value.replace(Regex("""(?i)^RPE\s*"""), ""))
                key == "indicaciones" -> row.put("indications", value)
            }
        }
        return row
    }


    private fun interpretPdfLine(source: String): String {
        val labeled = labeledPdfRow(source)
        if (labeled != null) return labeled.optString("name") + "\n" +
            "Duración: " + labeled.optString("duration") +
            " · Series: " + labeled.optString("sets") +
            " · Trabajo: " + labeled.optString("work") +
            " · Descanso: " + labeled.optString("rest") +
            " · RPE: " + labeled.optString("rpe") +
            "\nOriginal: " + source
        val details = mutableListOf<String>()
        val name = source.substringBefore(":").take(55)
        val kind = when {
            source.contains("repeaters", true) -> "Suspensiones intermitentes"
            source.contains("emom", true) -> "EMOM"
            else -> ""
        }
        if (kind.isNotEmpty()) details.add("Tipo: $kind")
        val number = "[0-9]+(?:[.,][0-9]+)?"
        val range = "$number(?:\\s*[–—-]\\s*$number)?"
        fun add(label: String, pattern: String) {
            val match = Regex(pattern, RegexOption.IGNORE_CASE).find(source)
            if (match != null) details.add("$label: ${match.groupValues[1].trim()}")
        }
        add("Regleta", "regleta\\s*($range\\s*mm)")
        add("Carga", "([+]\\s*$range\\s*kg)")
        add("Descanso", "descanso\\s+($range\\s*min(?:\\s*$number\\s*s)?|$range\\s*s)")
        add("Duración", "\\(($range\\s*min)\\)")
        add("Series", "($number)\\s*series")
        add("Repeticiones", "($range)\\s*repeticiones")
        add("Movimientos", "($range)\\s*movimientos")
        if (source.contains("suspensi", true)) {
            val match = Regex("($number)\\s*[×x]\\s*($number)\\s*s\\b", RegexOption.IGNORE_CASE).find(source)
            if (match != null) {
                details.add("Series: ${match.groupValues[1]}")
                details.add("Trabajo: ${match.groupValues[2]} s")
            }
        }
        if (kind == "Suspensiones intermitentes") {
            add("ON", "($number)\\s*(?:s\\s*)?ON")
            add("OFF", "($number)\\s*(?:s\\s*)?OFF")
        }
        if (kind == "EMOM") add("Duración EMOM", "($range\\s*min)")
        val summary = if (details.isEmpty()) "Parámetros por revisar" else details.joinToString(" · ")
        return "$name\n$summary\nOriginal: $source"
    }


    // Shared duration normalization for all PDF exercise formats.
    // Explicit units only: never guess whether a bare number means minutes or seconds.
    private fun pdfTimeSeconds(value: String): Int? {
        val pattern = Regex("""(?i)(\d+)\s*(minutos?|mins?|min\b|segundos?|segs?|s\b|['′’]|["″])""")
        val matches = pattern.findAll(value).toList()
        if (matches.isEmpty()) return null
        fun inSeconds(match: MatchResult): Int? {
            val count = match.groupValues[1].toIntOrNull() ?: return null
            val unit = match.groupValues[2].lowercase()
            return if (unit.startsWith("min") || unit in listOf("'", "′", "’")) count * 60 else count
        }
        val first = matches.first()
        val initial = inSeconds(first) ?: return null
        // "2 min 40 s" is a single duration, not 2 minutes.
        // Do not combine separate prescriptions such as "5 min + 3 min".
        val second = matches.getOrNull(1)
        if (second != null) {
            val gap = value.substring(first.range.last + 1, second.range.first)
            val firstUnit = first.groupValues[2].lowercase()
            val secondUnit = second.groupValues[2].lowercase()
            if (gap.isBlank() &&
                (firstUnit.startsWith("min") || firstUnit in listOf("'", "′", "’")) &&
                (secondUnit.startsWith("s") || secondUnit in listOf("\"", "″"))) {
                return initial + (inSeconds(second) ?: 0)
            }
        }
        return initial
    }

    private fun savePdfGuidedSession(section: JSONObject) {
        val tableRows = section.optJSONArray("tableRows")
        if (tableRows != null && tableRows.length() > 0) {
            val converted = JSONArray()
            val manual = mutableListOf<String>()
            fun seconds(value: String): Int? = pdfTimeSeconds(value)
            for (index in 0 until tableRows.length()) {
                val row = tableRows.getJSONObject(index)
                val name = row.optString("name").replace(" externa ejercicio", " externa")
                val work = row.optString("work")
                val restText = row.optString("rest")
                val duration = seconds(row.optString("duration"))
                // Compound PDF rows are one time budget, but multiple editable exercises.
                val components = name.split(Regex("""(?<=\p{L})\s+\+\s+(?=\p{L})""")).map { it.trim() }.filter { it.isNotBlank() }
                if (components.size > 1) {
                    val setText = row.optString("sets")
                    val setNumbers = Regex("""\d+""").findAll(setText).map { it.value.toInt() }.toList()
                    val uniformSets = setText.contains("por", true) && setNumbers.size == 1
                    val restValue = seconds(restText)
                    for ((componentIndex, component) in components.withIndex()) {
                        val assignedSets = when {
                            uniformSets -> setNumbers.first()
                            setNumbers.size == components.size -> setNumbers[componentIndex]
                            else -> null
                        }
                        val exercise = JSONObject()
                            .put("name", component)
                            .put("mode", "Tiempo")
                            .put("sets", assignedSets ?: 1)
                            .put("amount", duration ?: 60)
                            .put("rest", restValue ?: 0).put("between", 0)
                            .put("weight", "").put("edge", "")
                            .put("rpe", row.optString("rpe"))
                            .put("requiresReview", true).put("selfManaged", true)
                            .put("source", row.toString())
                            .put("instructions", "Ejercicio " + (componentIndex + 1) + "/" + components.size +
                                " del grupo. Series: " + (assignedSets?.toString() ?: "por revisar") +
                                " · Trabajo original: " + work +
                                " · Descanso original: " + restText +
                                " · Duración TOTAL del grupo: " + row.optString("duration"))
                            .put("sharedGroupDurationSeconds", duration ?: 0)
                        converted.put(exercise)
                        manual.add(component)
                    }
                    continue
                }
                val sets = row.optString("sets").toIntOrNull()
                val timed = seconds(work)
                val reps = Regex("""(?i)^(\d+)\s*(?:rep(?:eticiones?)?|/lado)?$""").find(work)?.groupValues?.get(1)?.toIntOrNull()
                val restIncluded = restText.contains("incluid", true) ||
                    restText.contains("incluye", true) || restText.contains("libre", true) ||
                    restText.contains("sin pausa", true)
                val rest = if (restIncluded) 0 else seconds(restText)
                // A range such as "30–40 s" or "2-3 min" is not a fixed
                // prescription. Parsing only its first number would silently
                // change the training plan.
                val rangedPrescription = Regex("""(?i)\d+\s*[-–—]\s*\d+\s*(?:min(?:utos?)?|s|seg(?:undos?)?|rep(?:eticiones?)?)\b""")
                    .containsMatchIn(work) ||
                    Regex("""(?i)\d+\s*[-–—]\s*\d+\s*(?:min(?:utos?)?|s|seg(?:undos?)?)\b""")
                        .containsMatchIn(restText)
                val variablePrescription = Regex("""(?i)\b(hasta|por bloque|seg[uú]n|a elegir|m[aá]ximo)\b""")
                    .containsMatchIn(work)
                val safeGuided = !rangedPrescription && !variablePrescription &&
                    sets != null && sets > 0 && (timed != null || reps != null) &&
                    (rest != null || restIncluded) &&
                    !work.contains("hasta", true) && !work.contains("por bloque", true) &&
                    !restText.contains("tiempo total", true) &&
                    !restText.contains("transici", true) &&
                    (duration == null || timed == null ||
                        (sets * timed + (sets - 1) * (rest ?: 0) <= duration))
                val exercise = if (safeGuided) {
                    JSONObject().put("name", name)
                        .put("mode", if (timed != null) "Tiempo" else "Repeticiones")
                        .put("sets", sets).put("amount", timed ?: reps)
                        .put("rest", rest ?: 0).put("between", 0)
                } else {
                    manual.add(name)
                    JSONObject().put("name", name + " · AUTOGESTIONADO")
                        .put("mode", "Tiempo").put("sets", 1)
                        .put("amount", duration ?: 60).put("rest", 0).put("between", 0)
                        .put("selfManaged", true).put("requiresReview", true)
                }
                exercise.put("weight", "").put("edge", "")
                    .put("rpe", row.optString("rpe"))
                    .put("source", row.toString())
                    .put("instructions", "Series: " + row.optString("sets") +
                        " · Trabajo: " + work + " · Descanso: " + restText +
                        " · RPE: " + row.optString("rpe"))
                    .put("totalDurationSeconds", duration ?: 0)
                converted.put(exercise)
            }
            if (converted.length() > 0) {
                val plans = runCatching { JSONArray(trainingStore().readText()) }.getOrElse { JSONArray() }
                plans.put(JSONObject().put("id", UUID.randomUUID().toString())
                    .put("name", "PDF · " + section.optString("name")).put("exercises", converted))
                trainingStore().writeText(plans.toString())
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle("Sesión importada")
                    .setMessage("Se han conservado los " + converted.length() + " ejercicios en orden. " +
                        manual.size + " requieren gestión manual o revisión de parámetros. " +
                        "Los bloques autogestionados conservan su duración total; no automatizan series ni descansos internos.")
                    .setPositiveButton("Ver entrenamientos") { _, _ -> showSavedTrainingPlans() }
                    .show()
            }
            return
        }
        val items = section.optJSONArray("items") ?: JSONArray()
        val exercises = JSONArray()
        val skipped = mutableListOf<String>()
        val decisions = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val rawSource = items.getString(i)
            val textLine = rawSource.trim()
            val labeled = labeledPdfRow(textLine)
            if (labeled != null) {
                val sets = labeled.optString("sets").toIntOrNull()
                val work = labeled.optString("work")
                val restText = labeled.optString("rest")
                val timed = pdfTimeSeconds(work)
                val repetitions = Regex("""(?i)^(\d+)\s*repeticiones?(?:\s+por\s+lado)?$""")
                    .find(work)?.groupValues?.get(1)?.toIntOrNull()
                val rest = pdfTimeSeconds(restText)
                val flexibleRest = restText.equals("libre", true) || restText == "—" || restText == "-"
                val ambiguousRange = Regex("""(?i)\d+\s*[–—-]\s*\d+\s*(?:min|s|seg)""")
                    .containsMatchIn(work) || Regex("""(?i)\d+\s*[–—-]\s*\d+\s*(?:min|s|seg)""")
                    .containsMatchIn(restText)
                val nonFixedWork = Regex("""(?i)\b(hasta|m[aá]ximo|por bloque|a elegir|seg[uú]n)\b""")
                    .containsMatchIn(work)
                val safe = sets != null && sets > 0 && (timed != null || repetitions != null) &&
                    (rest != null || flexibleRest) && !ambiguousRange && !nonFixedWork
                val duration = pdfTimeSeconds(labeled.optString("duration"))
                val exercise = JSONObject().put("name", labeled.optString("name"))
                    .put("mode", if (timed != null) "Tiempo" else "Repeticiones")
                    .put("sets", sets ?: 1)
                    .put("amount", timed ?: repetitions ?: duration ?: 1)
                    .put("rest", rest ?: 0).put("between", 0)
                    .put("weight", "").put("edge", "")
                    .put("rpe", labeled.optString("rpe"))
                    .put("totalDurationSeconds", duration ?: 0)
                    .put("source", rawSource)
                    .put("instructions", "Trabajo: $work · Descanso: $restText · " +
                        labeled.optString("indications"))
                if (!safe) {
                    // Never auto-run a guessed interval when the PDF specifies a
                    // range, an open-ended target, or an unrecognized rest.
                    exercise.put("requiresReview", true).put("selfManaged", true)
                        .put("mode", "Tiempo").put("sets", 1)
                        .put("amount", duration ?: 60).put("rest", 0)
                        .put("instructions", "AUTOGESTIONADO · Revisar parámetros antes de ejecutar. " +
                            "Series: " + labeled.optString("sets") +
                            " · Trabajo: " + work + " · Descanso: " + restText +
                            " · RPE: " + labeled.optString("rpe") +
                            " · " + labeled.optString("indications"))
                    decisions.add(labeled.optString("name"))
                }
                exercises.put(exercise)
                continue
            }

            // Text-only: recover multiple exercises from prose without touching table rows.
            val compound = Regex("""(?i)(remo\s*TRX|flexiones|rotaci[oó]n\s*externa|dominadas|sentadillas|plancha(?:\s+frontal)?)\s*(\d+)\s*[x×]\s*(\d+)""")
                .findAll(rawSource).toList()
            if (compound.size >= 2) {
                val groupRest = Regex("""(?i)\\(\\s*(\\d+)\\s*s\\s*descanso\\s*\\)""").find(rawSource)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                for (match in compound) {
                    val label = match.groupValues[1].trim()
                    val timed = label.contains("plancha", true) && Regex("""(?i)\\d+\\s*s(?:egundos?)?""").containsMatchIn(match.value)
                    exercises.put(JSONObject().put("name", label)
                        .put("mode", if (timed) "Tiempo" else "Repeticiones")
                        .put("sets", match.groupValues[2].toInt())
                        .put("amount", match.groupValues[3].toInt())
                        .put("rest", groupRest).put("between", 0).put("weight", "").put("edge", "")
                        .put("source", rawSource).put("requiresReview", true))
                }
                continue
            }
            val totalMinutes = Regex("""(?i)\b(\d+)\s*(?:min(?:utos?)?|[\u0027′’])""").find(textLine)?.groupValues?.get(1)?.toIntOrNull()
            val textSeries = Regex("""(?i)\b(\d+)\s*series?\s*de\s*(\d+)\s*min""").find(textLine)
            val blockCount = Regex("""(?i)\b(\d+)\s*bloques?\b""").find(textLine)?.groupValues?.get(1)?.toIntOrNull()
            if (textSeries != null && (textLine.contains("escalada", true) || textLine.contains("travesía", true) || textLine.contains("continuidad", true))) {
                val sets = textSeries.groupValues[1].toInt()
                val seconds = textSeries.groupValues[2].toInt() * 60
                val explicitRest = Regex("""(?i)(?:descanso|recuperaci[oó]n|pausa)\\s*(?:de\\s*)?(\\d+)\\s*(min|s|segundos?)""").find(textLine)
                val restSeconds = explicitRest?.let { it.groupValues[1].toInt() * if (it.groupValues[2].startsWith("min", true)) 60 else 1 } ?: 0
                exercises.put(JSONObject().put("name", textLine.substringBefore("—").trim())
                    .put("mode", "Tiempo").put("sets", sets).put("amount", seconds)
                    .put("rest", restSeconds).put("between", 0).put("weight", "").put("edge", "")
                    .put("requiresReview", explicitRest == null).put("source", rawSource)
                    .put("instructions", "Descanso por revisar. Texto original: " + rawSource))
                continue
            }
            if (blockCount != null && textLine.contains("bloque", true)) {
                exercises.put(JSONObject().put("name", textLine.substringBefore("—").trim())
                    .put("mode", "Tiempo").put("sets", 1)
                    .put("amount", (totalMinutes ?: 1) * 60).put("rest", 0).put("between", 0)
                    .put("weight", "").put("edge", "").put("selfManaged", true)
                    .put("requiresReview", true).put("source", rawSource)
                    .put("instructions", "$" + "{blockCount} bloques; duración total y pausas por revisar. " + rawSource))
                continue
            }
            if (totalMinutes != null && (textLine.contains("calentamiento", true) || textLine.contains("movilidad", true) || textLine.contains("estiramiento", true))) {
                exercises.put(JSONObject().put("name", textLine.substringBefore("—").trim())
                    .put("mode", "Tiempo").put("sets", 1).put("amount", totalMinutes * 60)
                    .put("rest", 0).put("between", 0).put("weight", "").put("edge", "")
                    .put("source", rawSource))
                continue
            }
            // Normalize common coach shorthand before applying existing conversion rules.
            val source = rawSource
                .replace(Regex("""(?i)\bD\s*[:=]?\s*(\d+)\s*['′]"""), "descanso $1 min")
                .replace(Regex("""(?i)\bD\s*[:=]?\s*(\d+)\s*["″]"""), "descanso $1 s")
                .replace(Regex("""(\d+)\s*['′]"""), "$1 min")
                .replace(Regex("""(\d+)\s*["″]"""), "$1 s")
            val name = source.substringBefore(":").substringBefore(" explicación").substringBefore(" NO es un ejercicio").trim()
            val hang = Regex("""(\d+)\s*[×x]\s*(\d+)\s*s\b""", RegexOption.IGNORE_CASE).find(source)
            val reps = Regex("""(\d+)\s*repeticiones\s*[×x]\s*(\d+)\s*series""", RegexOption.IGNORE_CASE).find(source)
            val restMatch = Regex("""(?:descans(?:o|ando)|entre\s+series)\s*(?:de\s+)?(\d+)\s*(min(?:utos?)?|s(?:egundos?)?)\b|(\d+)\s*(min(?:utos?)?|s(?:egundos?)?)\s*(?:de\s+descanso|entre\s+bloques)""", RegexOption.IGNORE_CASE).find(source)
            val rest = if (restMatch == null) 0 else {
                val quantity = (restMatch.groupValues[1].ifBlank { restMatch.groupValues[3] }).toInt()
                val unit = restMatch.groupValues[2].ifBlank { restMatch.groupValues[4] }
                quantity * (if (unit.startsWith("s", true)) 1 else 60)
            }
            val minutes = Regex("""\((\d+)(?:\s*[–—-]\s*(\d+))?\s*min\)""", RegexOption.IGNORE_CASE).find(source)
            val weightRange = Regex("""([+]\s*\d+\s*[–—-]\s*\d+\s*kg)""", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)
            val repeaters = Regex("""(\d+)\s*(?:s\s*)?ON\s*/\s*(\d+)\s*(?:s\s*)?OFF\s*[×x]\s*(\d+)\s*repeticiones""", RegexOption.IGNORE_CASE).find(source)
            val repeaterSets = Regex("""(\d+)\s*series""", RegexOption.IGNORE_CASE).find(source)
            // Patrones generales: distintas redacciones de una misma carga de entrenamiento.
            val genericSetsReps = Regex("""(\d+)\s*(?:[x×]\s*(\d+)\s*(?:reps?|repeticiones|dominadas|flexiones)?|series?\s*(?:de|x|×)\s*(\d+)\s*(?:reps?|repeticiones|dominadas|flexiones))""", RegexOption.IGNORE_CASE).find(source)
            val verbalInterval = Regex("""(\d+)\s*(?:s|segundos?)\s*(?:colgado|trabajo)\s*[,;/]\s*(\d+)\s*(?:s|segundos?)\s*(?:suelto|descanso)""", RegexOption.IGNORE_CASE).find(source)
            val verbalReps = Regex("""(\d+)\s*repeticiones?\s*(?:por|cada)\s*serie""", RegexOption.IGNORE_CASE).find(source)
            val genericInterval = Regex("""(\d+)\s*(?:s|seg|segundos?)?\s*(?:on|colgado|trabajo)\s*[/\-]\s*(\d+)\s*(?:s|seg|segundos?)?\s*(?:off|suelto|descanso)""", RegexOption.IGNORE_CASE).find(source)
            val genericEmom = Regex("""\bEMOM\b\s*(?:de\s*)?(\d+)\s*(?:min|minutos?)""", RegexOption.IGNORE_CASE).find(source)
            val genericDuration = Regex("""\b(\d+)\s*(?:min|minutos?)\b""", RegexOption.IGNORE_CASE).find(source)
            val emomMinutes = minutes?.groupValues?.get(1)?.toIntOrNull() ?: genericEmom?.groupValues?.get(1)?.toIntOrNull()
            val intervalOn = repeaters?.groupValues?.get(1)?.toIntOrNull() ?: genericInterval?.groupValues?.get(1)?.toIntOrNull() ?: verbalInterval?.groupValues?.get(1)?.toIntOrNull()
            val intervalOff = repeaters?.groupValues?.get(2)?.toIntOrNull() ?: genericInterval?.groupValues?.get(2)?.toIntOrNull() ?: verbalInterval?.groupValues?.get(2)?.toIntOrNull()
            val intervalReps = repeaters?.groupValues?.get(3)?.toIntOrNull() ?: verbalReps?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(?:[×x]\s*|(?:por|de)\s+)(\d+)\s*(?:reps?|repeticiones|veces)""", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.toIntOrNull()
            val suspensionContext = listOf("repeaters", "suspensi", "hangboard", "fingerboard", "colgado", "dead hang").any { source.contains(it, true) }
            val genericStrengthContext = listOf("dominadas", "flexiones", "tracción", "pull-ups", "pull ups").any { source.contains(it, true) }
            val genericStrengthSets = genericSetsReps?.groupValues?.get(1)?.toIntOrNull()
            val genericStrengthReps = genericSetsReps?.groupValues?.get(2)?.toIntOrNull()
                ?: genericSetsReps?.groupValues?.get(3)?.toIntOrNull()
            val durationMinutes = minutes?.groupValues?.get(1)?.toIntOrNull()
                ?: genericDuration?.groupValues?.get(1)?.toIntOrNull()
            val compactTimed = Regex("""(?i)\b(\d+)\s*[x×]\s*(\d+)\s*(?:s|seg|segundos?)\b""").find(source)
            val compactReps = Regex("""(?i)\b(\d+)\s*[x×]\s*(\d+)\b""").find(source)
            val warmupOrMobility = listOf("calentamiento", "movilidad", "escalada continua", "arc", "bloque duro").any { source.contains(it, true) }
            val plankContext = source.contains("plancha", true)
            val exercise = when {
                suspensionContext && intervalOn != null && intervalOff != null && intervalReps != null &&
                    repeaterSets != null && intervalOn > 0 && intervalOff > 0 && intervalReps > 0 ->
                    JSONObject().put("name", "Suspensiones intermitentes").put("mode", "Tiempo").put("type", "Repeaters")
                        .put("sets", repeaterSets.groupValues[1].toInt())
                        .put("amount", intervalOn).put("offSeconds", intervalOff)
                        .put("repeats", intervalReps).put("rest", rest).put("between", 0)
                        .put("weight", "").put("edge", Regex("""regleta\s*(\d+)\s*mm""", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.plus(" mm") ?: "")
                        .put("source", source)
                source.contains("bloques de escalada", true) && Regex("""(\d+)\s*bloques""", RegexOption.IGNORE_CASE).containsMatchIn(source) &&
                    Regex("""(\d+)\s*min(?:utos?)?""", RegexOption.IGNORE_CASE).containsMatchIn(source) -> {
                    val blocks = Regex("""(\d+)\s*bloques""", RegexOption.IGNORE_CASE).find(source)!!.groupValues[1].toInt()
                    val duration = Regex("""(\d+)\s*min(?:utos?)?""", RegexOption.IGNORE_CASE).findAll(source).map { it.groupValues[1].toInt() }.firstOrNull() ?: 0
                    if (blocks > 0 && duration > 0) JSONObject().put("name", "Escalada continua")
                        .put("mode", "Tiempo").put("sets", blocks).put("amount", duration * 60)
                        .put("rest", rest).put("between", 0).put("weight", "").put("edge", "")
                        .put("source", source)
                    else null
                }
                source.contains("continuidad larga", true) -> {
                    val movementRange = Regex("""(\d+)\s*[–—-]\s*(\d+)\s*movimientos""", RegexOption.IGNORE_CASE).find(source)
                    val movementSets = Regex("""(\d+)\s*series""", RegexOption.IGNORE_CASE).find(source)
                    if (movementRange != null && movementSets != null) {
                        JSONObject().put("name", name + " (" + movementRange.groupValues[1] + "–" + movementRange.groupValues[2] + " movimientos)")
                            .put("mode", "Repeticiones")
                            .put("sets", movementSets.groupValues[1].toInt())
                            .put("amount", movementRange.groupValues[1].toInt())
                            .put("movementRangeMax", movementRange.groupValues[2].toInt())
                            .put("rest", rest).put("between", 0)
                            .put("weight", "").put("edge", "").put("source", source)
                    } else null
                }
                source.contains("core", true) && minutes != null -> {
                    val lower = minutes.groupValues[1].toInt()
                    val upper = minutes.groupValues[2].toIntOrNull() ?: lower
                    JSONObject().put("name", "Core: planchas y elevaciones de piernas colgado")
                        .put("mode", "Tiempo").put("sets", 1).put("amount", lower * 60)
                        .put("durationRangeMax", upper).put("selfManaged", true)
                        .put("rest", 0).put("between", 0).put("weight", "").put("edge", "")
                        .put("source", source)
                }
                source.contains("emom", true) && emomMinutes != null -> {
                    val lower = emomMinutes
                    val upper = minutes?.groupValues?.get(2)?.toIntOrNull() ?: lower
                    JSONObject().put("name", name).put("mode", "Tiempo").put("type", "EMOM")
                        .put("sets", 1).put("amount", lower * 60).put("durationRangeMax", upper)
                        .put("rest", 0).put("between", 0).put("weight", "").put("edge", "")
                        .put("source", source)
                }
                (source.contains("calentamiento", true) || source.contains("bloque duro", true)) && minutes != null -> {
                    val lower = minutes.groupValues[1].toInt()
                    val upper = minutes.groupValues[2].toIntOrNull()
                    if (upper != null) decisions.add(name + ": temporizador inicial " + lower + " min; rango original " + lower + "–" + upper + " min")
                    JSONObject().put("name", name + if (upper != null) " (" + lower + "–" + upper + " min)" else "")
                        .put("mode", "Tiempo").put("sets", 1).put("amount", lower * 60)
                        .put("rest", 0).put("between", rest).put("edge", "").put("weight", "")
                        .put("source", source).put("durationRangeMax", upper ?: lower).put("selfManaged", true)
                }
                warmupOrMobility && durationMinutes != null -> JSONObject()
                    .put("name", name).put("mode", "Tiempo").put("sets", 1)
                    .put("amount", durationMinutes * 60).put("rest", 0).put("between", rest)
                    .put("edge", "").put("weight", "").put("selfManaged", true).put("source", source)
                plankContext && Regex("""(\d+)\s*series?\s*de\s*(\d+)\s*(?:s|segundos?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(source) -> {
                    val timed = Regex("""(\d+)\s*series?\s*de\s*(\d+)\s*(?:s|segundos?)\b""", RegexOption.IGNORE_CASE).find(source)!!
                    JSONObject().put("name", "Plancha frontal").put("mode", "Tiempo")
                        .put("sets", timed.groupValues[1].toInt()).put("amount", timed.groupValues[2].toInt())
                        .put("rest", rest).put("between", 0).put("edge", "").put("weight", "").put("source", source)
                }
                suspensionContext && Regex("""(\d+)\s*series?\s*de\s*(\d+)\s*segundos?\s*colgado\s*[,;]\s*(\d+)\s*segundos?\s*suelto""", RegexOption.IGNORE_CASE).containsMatchIn(source) -> {
                    val timed = Regex("""(\d+)\s*series?\s*de\s*(\d+)\s*segundos?\s*colgado\s*[,;]\s*(\d+)\s*segundos?\s*suelto""", RegexOption.IGNORE_CASE).find(source)!!
                    JSONObject().put("name", name).put("mode", "Tiempo")
                        .put("sets", timed.groupValues[1].toInt()).put("amount", timed.groupValues[2].toInt())
                        .put("rest", timed.groupValues[3].toInt()).put("between", rest)
                        .put("edge", Regex("""regleta\s*(\d+)\s*mm""", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.plus(" mm") ?: "")
                        .put("weight", "").put("source", source)
                }
                plankContext && compactTimed != null -> JSONObject()
                    .put("name", "Plancha").put("mode", "Tiempo")
                    .put("sets", compactTimed.groupValues[1].toInt())
                    .put("amount", compactTimed.groupValues[2].toInt())
                    .put("rest", rest).put("between", 0).put("edge", "").put("weight", "").put("source", source)
                source.contains("suspensi", true) && hang != null ->
                    JSONObject().put("name", name + if (weightRange != null) " (lastre " + weightRange + ")" else "").put("mode", "Tiempo")
                        .put("sets", hang.groupValues[1].toInt()).put("amount", hang.groupValues[2].toInt())
                        .put("rest", rest).put("between", 0)
                        .put("edge", Regex("""regleta\s*(\d+)\s*mm""", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.plus(" mm") ?: "")
                        .put("weight", "").put("source", source)
                genericStrengthContext && (genericStrengthSets != null || compactReps != null) && (genericStrengthReps != null || compactReps != null) &&
                    (genericStrengthSets ?: compactReps!!.groupValues[1].toInt()) > 0 && (genericStrengthReps ?: compactReps!!.groupValues[2].toInt()) > 0 ->
                    JSONObject().put("name", name).put("mode", "Repeticiones")
                        .put("sets", genericStrengthSets ?: compactReps!!.groupValues[1].toInt()).put("amount", genericStrengthReps ?: compactReps!!.groupValues[2].toInt())
                        .put("rest", rest).put("between", 0).put("edge", "").put("weight", "").put("source", source)
                reps != null -> JSONObject().put("name", name).put("mode", "Repeticiones")
                    .put("sets", reps.groupValues[2].toInt()).put("amount", reps.groupValues[1].toInt())
                    .put("rest", rest).put("between", 0).put("edge", "").put("weight", "")
                else -> null
            }
            if (weightRange != null && exercise != null) decisions.add(name + ": lastre " + weightRange + " (sin valor único fijado)")
            if (exercise == null) skipped.add(name) else exercises.put(exercise)
        }
        if (exercises.length() == 0) {
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Sin ejercicios compatibles")
                .setMessage("Esta sesión todavía no se puede convertir con seguridad.")
                .setPositiveButton("Cerrar", null).show()
            return
        }
        val durationChoices = mutableListOf<Pair<JSONObject, Int>>()
        for (j in 0 until exercises.length()) {
            val e = exercises.getJSONObject(j)
            if ((e.optBoolean("selfManaged") || e.optString("type") == "EMOM") && e.optInt("durationRangeMax") * 60 > e.optInt("amount"))
                durationChoices.add(e to e.optInt("durationRangeMax"))
        }
        val message = "Se convertirán " + exercises.length() + " ejercicios.\n" +
            (if (decisions.isEmpty()) "" else "Intervalos conservados (revisa antes de empezar):\n" + decisions.joinToString("\n") + "\n") +
            if (skipped.isEmpty()) "No hay omisiones." else
                "No se convertirán:\n" + skipped.joinToString("\n") + "\nNo se inventarán valores."
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Guardar sesión guiada")
            .setMessage(message)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                if (durationChoices.isNotEmpty()) {
                    val (target, maxMinutes) = durationChoices.first()
                    val minMinutes = target.optInt("amount") / 60
                    AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("Duración de " + target.optString("name"))
                        .setItems(arrayOf("$minMinutes minutos", "$maxMinutes minutos")) { _, which ->
                            target.put("amount", (if (which == 0) minMinutes else maxMinutes) * 60)
                            persistPdfGuidedSession(section, exercises)
                        }.show()
                } else persistPdfGuidedSession(section, exercises)
            }.show()
    }

    private fun persistPdfGuidedSession(section: JSONObject, exercises: JSONArray) {
                val plans = readTrainingPlans()
                plans.put(JSONObject().put("id", UUID.randomUUID().toString())
                    .put("name", "PDF · " + section.optString("name"))
                    .put("exercises", exercises))
                trainingStore().writeText(plans.toString())
                showSavedTrainingPlans()
    }

    private fun showPdfTrainingPreview(uri: Uri, text: String, sections: JSONArray, allowSave: Boolean = true) {
        val root = cloudPage("REVISAR PDF IMPORTADO")
        root.addView(TextView(this).apply {
            this.text = "Detectadas ${sections.length()} secciones. Revisa los parámetros antes de guardar cada sesión guiada."
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, dp(14), 0, dp(16))
        })
        for (i in 0 until sections.length()) {
            val section = sections.getJSONObject(i)
            val items = section.optJSONArray("tableRows") ?: section.getJSONArray("items")
            root.addView(action("▤  ${section.optString("name")} · ${items.length()} entradas") {
                val list = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                }
                for (n in 0 until items.length()) {
                    val original = if (section.has("tableRows")) items.getJSONObject(n).toString() else items.getString(n)
                    val interpreted = if (section.has("tableRows")) { val r = items.getJSONObject(n); r.optString("name") + "\n" + "Duración: " + r.optString("duration") + " · Series: " + r.optString("sets") + " · Trabajo: " + r.optString("work") + " · Descanso: " + r.optString("rest") + " · RPE: " + r.optString("rpe") } else interpretPdfLine(original)
                    val parts = interpreted.split("\n")
                    val titleText = parts.firstOrNull().orEmpty()
                    val parameters = parts.getOrNull(1).orEmpty()
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16), dp(15), dp(16), dp(15))
                        background = shape(Color.rgb(29, 33, 39), 16)
                    }
                    card.addView(TextView(this).apply {
                        this.text = "%02d".format(n + 1) + "   " + titleText
                        textSize = 17f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.WHITE)
                    })
                    card.addView(TextView(this).apply {
                        this.text = parameters
                        textSize = 14f
                        setTextColor(accentColor)
                        setPadding(0, dp(7), 0, dp(3))
                    })
                    val originalView = TextView(this).apply {
                        this.text = "TEXTO ORIGINAL\n" + original
                        textSize = 14f
                        setTextColor(mutedColor)
                        setPadding(0, dp(12), 0, dp(4))
                        visibility = View.GONE
                    }
                    card.addView(originalView)
                    card.setOnClickListener {
                        originalView.visibility = if (originalView.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                    list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
                }
                val scroll = ScrollView(this).apply { addView(list) }
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(section.optString("name"))
                    .setView(scroll)
                    .setPositiveButton("Cerrar", null).show()
            }, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(10) })
        }
        for (i in 0 until sections.length()) {
            val section = sections.getJSONObject(i)
            root.addView(action("▶ GUARDAR SESIÓN GUIADA · " + section.optString("name")) {
                savePdfGuidedSession(section)
            }, LinearLayout.LayoutParams(-1, dp(62)).apply { bottomMargin = dp(8) })
        }
        if (allowSave) root.addView(action("GUARDAR PDF Y SESIONES DETECTADAS", accentColor, backgroundColor) {
            val id = UUID.randomUUID().toString()
            val saved = JSONObject().put("id", id)
                .put("name", "Plan importado · " + java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date()))
                .put("rawText", text).put("sections", sections)
                .put("status", "pendiente_de_revision")
            val file = File(filesDir, "vorkan-imported-pdfs.json")
            val existing = runCatching { JSONArray(file.readText()) }.getOrElse { JSONArray() }
            val duplicate = (0 until existing.length()).any { index ->
                existing.optJSONObject(index)?.optString("rawText") == text
            }
            if (duplicate) {
                Toast.makeText(this, "Este PDF ya está importado; no se ha duplicado", Toast.LENGTH_LONG).show()
                showImportedTrainingPdfs()
                return@action
            }
            existing.put(saved)
            file.writeText(existing.toString())
            Toast.makeText(this, "PDF guardado para revisión", Toast.LENGTH_LONG).show()
            showImportedTrainingPdfs()
        }, LinearLayout.LayoutParams(-1, dp(65)).apply { topMargin = dp(12); bottomMargin = dp(30) })
        val pageScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        navigateTo(pageScroll)
    }

    private fun importedPdfStore(): File = File(filesDir, "vorkan-imported-pdfs.json")

    private fun showImportedTrainingPdfs() {
        val root = cloudPage("PDF IMPORTADOS")
        val file = importedPdfStore()
        val saved = runCatching { JSONArray(file.readText()) }.getOrElse { JSONArray() }
        if (saved.length() == 0) root.addView(TextView(this).apply {
            text = "Todavía no hay PDF importados"
            setTextColor(mutedColor)
        })
        for (i in 0 until saved.length()) {
            val item = saved.getJSONObject(i)
            root.addView(action("▤  " + item.optString("name")) {
                val options = arrayOf("Ver sesiones y ejercicios", "Cambiar nombre", "Borrar PDF importado")
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(item.optString("name"))
                    .setItems(options) { _, choice ->
                        when (choice) {
                            0 -> showPdfTrainingPreview(Uri.EMPTY, item.optString("rawText"),
                                item.optJSONArray("sections") ?: JSONArray(), false)
                            1 -> {
                                val field = EditText(this).apply {
                                    setText(item.optString("name"))
                                    setSingleLine(true)
                                }
                                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                    .setTitle("Nombre del plan importado")
                                    .setView(field)
                                    .setNegativeButton("Cancelar", null)
                                    .setPositiveButton("Guardar") { _, _ ->
                                        item.put("name", field.text.toString().trim().ifBlank { item.optString("name") })
                                        file.writeText(saved.toString())
                                        showImportedTrainingPdfs()
                                    }.show()
                            }
                            2 -> AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                .setTitle("¿Borrar este PDF importado?")
                                .setMessage("Se eliminarán sus sesiones detectadas. Los entrenamientos manuales no se tocarán.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Borrar") { _, _ ->
                                    saved.remove(i)
                                    file.writeText(saved.toString())
                                    showImportedTrainingPdfs()
                                }.show()
                        }
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(10) })
        }
        navigateTo(root)
    }

    private fun showTrainingHome() {
        val root = cloudPage("ENTRENAMIENTOS", true)
        root.addView(TextView(this).apply {
            text = "TU ZONA DE ENTRENAMIENTO\nElige cómo quieres entrenar"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, dp(28), 0, dp(24))
        })
        root.addView(TextView(this).apply {
            text = "VERSIÓN " + packageManager.getPackageInfo(packageName, 0).versionName + " · DAVID PDF"
            setTextColor(Color.WHITE)
            textSize = 13f
        })
        root.addView(action("IMPORTAR MIS ENTRENAMIENTOS", accentColor, backgroundColor) {
            selectCoachPdf.launch(arrayOf("application/pdf"))
        }, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(16) })
        root.addView(action("▤  IMPORTAR ENTRENAMIENTO PDF", accentColor, backgroundColor) {
            selectTrainingPdf.launch(arrayOf("application/pdf"))
        }, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(16) })
        root.addView(action("▤  PDF IMPORTADOS") {
            showImportedTrainingPdfs()
        }, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(16) })
        root.addView(action("▦  MIS PLANES Y SEMANAS") {
            showTrainingCycles()
        }, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(16) })
        root.addView(action("＋  CREAR ENTRENAMIENTO MANUAL") {
            showManualTrainingBuilder(JSONArray())
        }, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(16) })
        root.addView(action("▣  MIS ENTRENAMIENTOS") {
            showSavedTrainingPlans()
        }, LinearLayout.LayoutParams(-1, dp(70)))
        navigateTo(root)
    }

    private fun showManualTrainingBuilder(exercises: JSONArray, editingId: String? = null, initialName: String = "Mi entrenamiento") {
        val root = cloudPage("CREAR ENTRENAMIENTO")
        val name = EditText(this).apply {
            hint = "Nombre del entrenamiento"
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            setSingleLine(true)
            setText(initialName)
        }
        root.addView(name, LinearLayout.LayoutParams(-1, dp(60)).apply { bottomMargin = dp(12) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun refresh() {
            list.removeAllViews()
            for (i in 0 until exercises.length()) {
                val e = exercises.getJSONObject(i)
                val line = e.optString("name") + " · " + e.optString("sets") + " series · " +
                    (if (e.optString("mode") == "Tiempo") e.optString("amount") + " s"
                    else e.optString("amount") + " rep.") +
                    " · " + e.optString("rest") + " s descanso" +
                    (if (e.optString("weight").isNotBlank()) " · " + e.optString("weight") + " kg" else "")
                list.addView(action(line, if (e.optBoolean("requiresReview")) Color.rgb(150, 35, 35) else Color.BLACK, Color.WHITE) {
                    AlertDialog.Builder(this)
                        .setItems(arrayOf("Editar", "Eliminar")) { _, choice ->
                            if (choice == 0) editTrainingExercise(exercises, i) { refresh() }
                            else {
                                val copy = JSONArray()
                                for (j in 0 until exercises.length()) if (j != i) copy.put(exercises.getJSONObject(j))
                                while (exercises.length() > 0) exercises.remove(0)
                                for (j in 0 until copy.length()) exercises.put(copy.getJSONObject(j))
                                refresh()
                            }
                        }.show()
                }, LinearLayout.LayoutParams(-1, dp(65)).apply { bottomMargin = dp(8) })
            }
        }
        val scroll = ScrollView(this)
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(action("＋  AÑADIR EJERCICIO", accentColor, backgroundColor) {
            editTrainingExercise(exercises, null) { refresh() }
        }, LinearLayout.LayoutParams(-1, dp(60)).apply { bottomMargin = dp(12) })
        root.addView(action("GUARDAR ENTRENAMIENTO") {
            if (exercises.length() == 0) {
                Toast.makeText(this, "Añade al menos un ejercicio", Toast.LENGTH_SHORT).show()
            } else {
                val plans = readTrainingPlans()
                val saved = JSONObject().put("id", editingId ?: UUID.randomUUID().toString())
                    .put("name", name.text.toString().trim().ifBlank { "Mi entrenamiento" })
                    .put("exercises", JSONArray(exercises.toString()))
                var replaced = false
                if (editingId != null) for (i in 0 until plans.length()) {
                    if (plans.getJSONObject(i).optString("id") == editingId) {
                        val original = plans.getJSONObject(i)
                        saved.put("completed", original.optBoolean("completed"))
                        saved.put("lastCompletedAt", original.optLong("lastCompletedAt"))
                        saved.put("completionCount", original.optInt("completionCount"))
                        plans.put(i, saved)
                        replaced = true
                        break
                    }
                }
                if (!replaced) plans.put(saved)
                trainingStore().writeText(plans.toString())
                Toast.makeText(this, "Entrenamiento guardado en este móvil", Toast.LENGTH_LONG).show()
                showSavedTrainingPlans()
            }
        }, LinearLayout.LayoutParams(-1, dp(60)).apply { bottomMargin = dp(54) })
        refresh()
        navigateTo(root)
    }

    private fun trainingTimed(name: String): Boolean =
        listOf("suspensi", "repeaters", "plancha", "core autogestionado", "continua", "movilidad", "calentamiento", "intervalo", "emom", "bloque duro autogestionado")
            .any { name.contains(it, true) }

    private fun trainingEdge(name: String): Boolean =
        name.contains("suspensi", true) || name.contains("repeaters", true) || name.contains("campus", true)

    private fun exerciseKind(name: String): String = when {
        name.contains("intermitente", true) || name.contains("repeaters", true) -> "Repeaters"
        name.contains("emom", true) -> "EMOM"
        name.contains("suspensi", true) -> "Suspension"
        name.contains("campus", true) -> "Campus"
        name.contains("bloque", true) -> "Bloques"
        name.contains("circuito", true) -> "Circuito"
        name.contains("continua", true) || name.contains("continuidad", true) || name.contains("resistencia", true) || name.contains("intervalo", true) -> "Continuidad"
        name.contains("dominada", true) || name.contains("traccion", true) || name.contains("remo", true) -> "Fuerza"
        else -> "General"
    }

    private fun editTrainingExercise(exercises: JSONArray, index: Int?, onSaved: () -> Unit) {
        val original = if (index != null) exercises.getJSONObject(index) else JSONObject()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
            setPadding(dp(20), dp(12), dp(20), dp(18))
        }
        fun label(value: String) {
            panel.addView(TextView(this).apply {
                text = value
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setPadding(0, dp(16), 0, dp(5))
            })
        }
        val chosen = arrayOf(original.optString("name", trainingExercises.first()))
        fun isRepeaterName(name: String) = name.contains("intermitente", true) || name.contains("repeaters", true)
        val kind = arrayOf(original.optString("type").takeIf { it in listOf("Repeaters", "EMOM", "Suspension", "Campus", "Bloques", "Circuito", "Continuidad", "Fuerza", "General") } ?: exerciseKind(chosen[0]))
        val isRepeater = arrayOf(kind[0] == "Repeaters")
        val mode = arrayOf(original.optString("mode",
            if (trainingTimed(chosen[0])) "Tiempo" else "Repeticiones"))
        label("EJERCICIO")
        val choose = action(chosen[0]) {}
        panel.addView(choose, LinearLayout.LayoutParams(-1, dp(52)))
        label("NOMBRE PERSONALIZADO (OPCIONAL)")
        val custom = EditText(this).apply {
            hint = "Escribe otro nombre si lo necesitas"
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            setSingleLine(true)
            if (original.optString("name") !in trainingExercises) setText(original.optString("name"))
        }
        panel.addView(custom)
        val modes = arrayOf("Repeticiones", "Tiempo")
        if (isRepeater[0]) mode[0] = "Tiempo"
        label("TIPO DE EJERCICIO")
        val chooseMode = action(mode[0]) {}
        panel.addView(chooseMode, LinearLayout.LayoutParams(-1, dp(52)))
        fun field(title: String, value: String): EditText {
            label(title)
            val edit = EditText(this).apply {
                setTextColor(Color.WHITE)
                setHintTextColor(mutedColor)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                    android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                setSingleLine(true)
                setText(value)
            }
            panel.addView(edit, LinearLayout.LayoutParams(-1, dp(48)))
            return edit
        }
        val sets = field("NÚMERO DE SERIES", original.optString("sets", "3"))
        val repeaterContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(repeaterContainer)
        fun repeaterField(title: String, value: String): EditText {
            val label = TextView(this).apply { text = title; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(4)) }
            repeaterContainer.addView(label)
            return EditText(this).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setTextColor(Color.WHITE)
                setSingleLine(true)
                setText(value)
                repeaterContainer.addView(this)
            }
        }
        val repeats = repeaterField("CICLOS POR SERIE", original.optString("repeats", "6"))
        val offSeconds = repeaterField("PAUSA ENTRE SUSPENSIONES (SEGUNDOS)", original.optString("offSeconds", "7"))
        val extraContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(extraContainer)
        fun extraField(title: String, value: String): EditText {
            extraContainer.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(4)) })
            return EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE); setSingleLine(true); setText(value); extraContainer.addView(this) }
        }
        val rounds = extraField("RONDAS / MINUTOS EMOM", original.optString("rounds", "6"))
        val attempts = extraField("INTENTOS / MOVIMIENTOS POR SERIE", original.optString("attempts", "4"))
        val attemptRest = extraField("DESCANSO ENTRE INTENTOS (SEGUNDOS)", original.optString("attemptRest", "90"))
        fun updateExtraFields() {
            extraContainer.visibility = if (kind[0] in listOf("EMOM", "Campus", "Bloques", "Circuito")) View.VISIBLE else View.GONE
            rounds.visibility = if (kind[0] == "EMOM") View.VISIBLE else View.GONE
            attempts.visibility = if (kind[0] in listOf("Campus", "Bloques", "Circuito")) View.VISIBLE else View.GONE
            attemptRest.visibility = if (kind[0] == "Bloques") View.VISIBLE else View.GONE
            // Hide labels alongside their inputs using the alternating label/input layout.
            for (i in 0 until extraContainer.childCount step 2) extraContainer.getChildAt(i).visibility = extraContainer.getChildAt(i + 1).visibility
        }
        updateExtraFields()
        repeaterContainer.visibility = if (isRepeater[0]) View.VISIBLE else View.GONE
        val amountLabel = TextView(this).apply {
            text = if (mode[0] == "Tiempo") "SEGUNDOS POR SERIE" else "REPETICIONES POR SERIE"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, dp(16), 0, dp(5))
        }
        panel.addView(amountLabel)
        val amount = EditText(this).apply {
            setTextColor(Color.WHITE)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setText(original.optString("amount", "10"))
        }
        panel.addView(amount, LinearLayout.LayoutParams(-1, dp(48)))
        val edgeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val edgeLabel = TextView(this).apply {
            text = "REGLETA / AGARRE (MM O TIPO)"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(16), 0, dp(5))
        }
        val edge = EditText(this).apply {
            hint = "Ej.: 20 mm, romos, campus listón 3"
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            setSingleLine(true)
            setText(original.optString("edge"))
        }
        edgeContainer.addView(edgeLabel)
        edgeContainer.addView(edge)
        edgeContainer.visibility = if (trainingEdge(chosen[0])) View.VISIBLE else View.GONE
        panel.addView(edgeContainer)
        chooseMode.setOnClickListener {
            if (isRepeater[0] || kind[0] == "EMOM") return@setOnClickListener
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setItems(modes) { _, n ->
                    mode[0] = modes[n]
                    chooseMode.text = mode[0]
                    amountLabel.text = if (mode[0] == "Tiempo") "SEGUNDOS POR SERIE" else "REPETICIONES POR SERIE"
                }.show()
        }
        choose.setOnClickListener {
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Seleccionar ejercicio")
                .setItems(trainingExercises.toTypedArray()) { _, n ->
                    chosen[0] = trainingExercises[n]
                    choose.text = chosen[0]
                    mode[0] = if (trainingTimed(chosen[0])) "Tiempo" else "Repeticiones"
                    chooseMode.text = mode[0]
                    amountLabel.text = if (mode[0] == "Tiempo") "SEGUNDOS POR SERIE" else "REPETICIONES POR SERIE"
                    edgeContainer.visibility = if (trainingEdge(chosen[0])) View.VISIBLE else View.GONE
                    kind[0] = exerciseKind(chosen[0])
                    isRepeater[0] = kind[0] == "Repeaters"
                    updateExtraFields()
                    repeaterContainer.visibility = if (isRepeater[0]) View.VISIBLE else View.GONE
                    if (isRepeater[0]) { mode[0] = "Tiempo"; chooseMode.text = mode[0]; amountLabel.text = "SEGUNDOS DE SUSPENSIÓN POR CICLO" }
                    if (kind[0] == "EMOM") { mode[0] = "Tiempo"; chooseMode.text = mode[0]; amountLabel.text = "SEGUNDOS POR RONDA (60)" ; amount.setText("60") }
                }.show()
        }
        val blocks = field("NÚMERO DE BLOQUES DE SERIES", original.optString("blocks", "1"))
        val blockRest = field("DESCANSO ENTRE BLOQUES (SEGUNDOS)", original.optString("blockRest", "0"))
        label("INDICACIONES DEL ENTRENADOR")
        val instructions = EditText(this).apply { setTextColor(Color.WHITE); setText(original.optString("instructions")) }
        panel.addView(instructions)
        val rest = field("DESCANSO ENTRE SERIES (SEGUNDOS)", original.optString("rest", "120"))
        val between = field("DESCANSO ENTRE EJERCICIOS (SEGUNDOS)", original.optString("between", "180"))
        val weight = field("LASTRE +KG / ASISTENCIA -KG (OPCIONAL)", original.optString("weight"))
        val scroll = ScrollView(this).apply { addView(panel) }
        val dialog = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(if (index == null) "Añadir ejercicio" else "Editar ejercicio")
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val count = sets.text.toString().toIntOrNull()
                val quantity = amount.text.toString().toDoubleOrNull()
                val restSeconds = rest.text.toString().toIntOrNull()
                val betweenSeconds = between.text.toString().toIntOrNull()
                val load = weight.text.toString().trim()
                val cycles = repeats.text.toString().toIntOrNull()
                val off = offSeconds.text.toString().toIntOrNull()
                val roundsValue = rounds.text.toString().toIntOrNull()
                val attemptsValue = attempts.text.toString().toIntOrNull()
                val attemptRestValue = attemptRest.text.toString().toIntOrNull()
                if ((blocks.text.toString().toIntOrNull() ?: 0) < 1 || (blockRest.text.toString().toIntOrNull() ?: -1) < 0 || count == null || count < 1 || quantity == null || quantity <= 0.0 ||
                    restSeconds == null || restSeconds < 0 || betweenSeconds == null || betweenSeconds < 0 ||
                    (load.isNotBlank() && load.toDoubleOrNull() == null) ||
                    (isRepeater[0] && (cycles == null || cycles < 1 || off == null || off < 0)) ||
                    (kind[0] == "EMOM" && (roundsValue == null || roundsValue < 1)) ||
                    (kind[0] in listOf("Campus", "Bloques", "Circuito") && (attemptsValue == null || attemptsValue < 1)) ||
                    (kind[0] == "Bloques" && (attemptRestValue == null || attemptRestValue < 0))) {
                    Toast.makeText(this, "Revisa series, cantidad, descansos y lastre", Toast.LENGTH_LONG).show()
                } else {
                    val entry = JSONObject(original.toString())
                        .put("blocks", blocks.text.toString().toInt())
                        .put("blockRest", blockRest.text.toString().toInt())
                        .put("instructions", instructions.text.toString())
                        .put("requiresReview", false)
                        .put("name", custom.text.toString().trim().ifBlank { chosen[0] })
                        .put("mode", mode[0])
                        .put("sets", count.toString())
                        .put("amount", amount.text.toString())
                        .put("rest", restSeconds.toString())
                        .put("between", betweenSeconds.toString())
                        .put("weight", load)
                        .put("edge", if (edgeContainer.visibility == View.VISIBLE) edge.text.toString().trim() else "")
                    entry.put("type", kind[0])
                    if (isRepeater[0]) entry.put("repeats", cycles).put("offSeconds", off)
                    if (kind[0] == "EMOM") entry.put("rounds", roundsValue).put("amount", "60").put("mode", "Tiempo")
                    if (kind[0] in listOf("Campus", "Bloques", "Circuito")) entry.put("attempts", attemptsValue)
                    if (kind[0] == "Bloques") entry.put("attemptRest", attemptRestValue)
                    if (index == null) exercises.put(entry) else exercises.put(index, entry)
                    onSaved()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun reviewImportedExercises(plan: JSONObject) {
        val exercises = JSONArray(plan.optJSONArray("exercises")?.toString() ?: "[]")
        val pending = (0 until exercises.length()).filter {
            exercises.getJSONObject(it).optBoolean("requiresReview")
        }
        if (pending.isEmpty()) {
            Toast.makeText(this, "No hay ejercicios pendientes", Toast.LENGTH_SHORT).show()
            showSavedTrainingPlans()
            return
        }
        val names = pending.map { exercises.getJSONObject(it).optString("name") }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Ejercicios pendientes · " + pending.size)
            .setItems(names.toTypedArray()) { _, selection ->
                val index = pending[selection]
                editTrainingExercise(exercises, index) {
                    exercises.getJSONObject(index).put("requiresReview", false)
                    exercises.getJSONObject(index).put("selfManaged", false)
                    val plans = readTrainingPlans()
                    for (i in 0 until plans.length()) {
                        if (plans.getJSONObject(i).optString("id") == plan.optString("id")) {
                            plans.getJSONObject(i).put("exercises", exercises)
                            break
                        }
                    }
                    trainingStore().writeText(plans.toString())
                    reviewImportedExercises(plan.apply { put("exercises", exercises) })
                }
            }.setNegativeButton("Cerrar", null).show()
    }

    private fun renameSavedTraining(plan: JSONObject) {
        val field = EditText(this).apply {
            setSingleLine(true)
            setText(plan.optString("name"))
            selectAll()
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Nombre del entrenamiento")
            .setView(field)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val newName = field.text.toString().trim()
                if (newName.isBlank()) {
                    Toast.makeText(this, "El nombre no puede estar vacío", Toast.LENGTH_SHORT).show()
                } else {
                    val plans = readTrainingPlans()
                    for (i in 0 until plans.length()) {
                        val item = plans.getJSONObject(i)
                        if (item.optString("id") == plan.optString("id")) {
                            item.put("name", newName)
                            break
                        }
                    }
                    trainingStore().writeText(plans.toString())
                    showSavedTrainingPlans()
                }
            }.show()
    }

    private fun markTrainingCompleted(plan: JSONObject) {
        val plans = readTrainingPlans()
        for (i in 0 until plans.length()) {
            val item = plans.getJSONObject(i)
            if (item.optString("id") == plan.optString("id")) {
                item.put("completed", true)
                item.put("lastCompletedAt", System.currentTimeMillis())
                item.put("completionCount", item.optInt("completionCount", 0) + 1)
                break
            }
        }
        trainingStore().writeText(plans.toString())
    }

    private fun trainingDuration(seconds: Int): String =
        if (seconds >= 60 && seconds % 60 == 0) (seconds / 60).toString() + " min" else "$seconds s"

    private fun trainingUnit(e: JSONObject): String =
        if (e.optString("mode") == "Tiempo") "s"
        else if (e.optString("name").startsWith("TRAV", true)) "mov." else "rep."

    private fun trainingNotes(e: JSONObject): String {
        val raw = e.optString("instructions")
        if (raw.contains("SER/", true) && e.optString("sourceTemplate") != "manual") {
            return if (raw.contains("CONTRASTES", true)) "Por contrastes: concretar cargas con el entrenador."
            else if (e.optBoolean("requiresReview")) "Confirmar la ejecución indicada: " + e.optString("name") else ""
        }
        return raw
    }

    private fun trainingExerciseSummary(e: JSONObject): String {
        val blocks = e.optInt("blocks", 1)
        val notes = trainingNotes(e)
        val order = e.optInt("order", 0)
        return (if (order > 0) "$order. " else "") + e.optString("name") +
            "\n" + e.optString("sets") + " series × " + e.optString("amount") + " " + trainingUnit(e) +
            "\nDescanso series: " + trainingDuration(e.optInt("rest")) +
            (if (blocks > 1) "\n" + blocks + " bloques · Descanso bloques: " + trainingDuration(e.optInt("blockRest")) else "") +
            "\nDescanso entre ejercicios: " + trainingDuration(e.optInt("between")) +
            (if (notes.isNotBlank()) "\n" + notes else "") +
            (if (e.optBoolean("requiresReview")) "\nPENDIENTE DE REVISIÓN" else "")
    }

    private fun showSavedTrainingPlans() {
        val root = cloudPage("MIS ENTRENAMIENTOS")
        val plans = readTrainingPlans()
        root.addView(TextView(this).apply {
            text = "${plans.length()} ENTRENAMIENTOS GUARDADOS"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(accentColor)
            setPadding(0, 0, 0, dp(16))
        })
        if (plans.length() == 0) root.addView(TextView(this).apply {
            text = "Todavía no tienes entrenamientos guardados."
            textSize = 16f
            setTextColor(mutedColor)
            setPadding(0, dp(30), 0, dp(16))
        })
        for (i in 0 until plans.length()) {
            val plan = plans.getJSONObject(i)
            val planExercises = plan.optJSONArray("exercises") ?: JSONArray()
            val needsReview = (0 until planExercises.length()).any {
                planExercises.getJSONObject(it).optBoolean("requiresReview")
            }
            root.addView(action((if (plan.optBoolean("completed")) "✓  COMPLETADO · " else if (needsReview) "⚠  PENDIENTE DE REVISIÓN · " else "▶  ") + plan.optString("name") + "\n" +
                planExercises.length() + " EJERCICIOS    ·    VER OPCIONES",
                when {
                    plan.optBoolean("completed") -> Color.rgb(24, 92, 59)
                    needsReview -> Color.rgb(150, 35, 35)
                    else -> Color.BLACK
                },
                Color.WHITE) {
                val options = arrayOf("▶  Empezar entrenamiento", "✎  Modificar entrenamiento",
                    "▤  Ver ejercicios", "🗑  Borrar entrenamiento", "⚠  Revisar ejercicios importados", "✎  Cambiar nombre")
                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                    .setTitle(plan.optString("name"))
                    .setItems(options) { _, selected ->
                        when (selected) {
                            0 -> {
                                if ((0 until (plan.optJSONArray("exercises")?.length() ?: 0)).any { plan.getJSONArray("exercises").getJSONObject(it).optBoolean("requiresReview") }) reviewImportedExercises(plan)
                                else showGuidedTraining(plan)
                            }
                            1 -> showManualTrainingBuilder(
                                JSONArray(plan.optJSONArray("exercises")?.toString() ?: "[]"),
                                plan.optString("id").ifBlank { null },
                                plan.optString("name", "Mi entrenamiento"))
                            2 -> {
                                val items = plan.optJSONArray("exercises") ?: JSONArray()
                                val lines = (0 until items.length()).map { j ->
                                    val e = items.getJSONObject(j)
                                    trainingExerciseSummary(e)
                                }
                                AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                    .setTitle(plan.optString("name"))
                                    .setItems(lines.toTypedArray()) { _, _ -> }
                                    .setPositiveButton("Cerrar", null).show()
                            }
                            4 -> reviewImportedExercises(plan)
                            5 -> renameSavedTraining(plan)
                            3 -> AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                                .setTitle("¿Borrar entrenamiento?")
                                .setMessage("Se eliminará «" + plan.optString("name") +
                                    "» de este móvil. Esta acción no se puede deshacer.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("BORRAR") { _, _ ->
                                    val current = readTrainingPlans()
                                    val updated = JSONArray()
                                    for (j in 0 until current.length()) {
                                        val entry = current.getJSONObject(j)
                                        if (entry.optString("id") != plan.optString("id") ||
                                            (plan.optString("id").isBlank() && j != i)) updated.put(entry)
                                    }
                                    trainingStore().writeText(updated.toString())
                                    showSavedTrainingPlans()
                                }.show()
                        }
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(86)).apply { bottomMargin = dp(12) })
        }
        navigateTo(root)
    }

    private fun showGuidedTraining(plan: JSONObject) {
        val items = plan.optJSONArray("exercises") ?: JSONArray()
        if (items.length() == 0) return
        val handler = Handler(Looper.getMainLooper())
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
        var stopped = false
        var skippedAnyExercise = false
        var exercise = 0
        var series = 1
        var block = 1
        var phase = "ready"
        var secondsLeft = 0
        var lastBetweenCountdownBeep = -1
        var lastWorkRestCountdownBeep = -1
        var deadline = 0L
        var paused = false
        var repeaterNumber = 1
        var emomRound = 1
        var lastEmomBeep = -1
        val root = cloudPage("ENTRENAMIENTO GUIADO")
        val heading = TextView(this).apply {
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, dp(20))
        }
        val details = TextView(this).apply {
            textSize = 17f
            setTextColor(mutedColor)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(16))
        }
        val clock = TextView(this).apply {
            textSize = 54f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            gravity = Gravity.CENTER
            setPadding(0, dp(26), 0, dp(26))
        }
        val progressTrack = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.DKGRAY)
        }
        val progressFill = View(this).apply {
            setBackgroundColor(Color.rgb(45, 190, 95))
        }
        progressTrack.addView(progressFill, android.widget.FrameLayout.LayoutParams(0, -1))
        val status = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(20))
        }
        val primary = action("EMPEZAR") {}
        val secondary = action("PAUSAR") {}
        val skipExercise = action("SALTAR EJERCICIO") {}
        root.addView(heading)
        root.addView(details)
        root.addView(clock)
        root.addView(progressTrack, LinearLayout.LayoutParams(-1, dp(12)).apply { bottomMargin = dp(14) })
        root.addView(status)
        root.addView(primary, LinearLayout.LayoutParams(-1, dp(70)).apply { bottomMargin = dp(16) })
        root.addView(secondary, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(12) })
        root.addView(skipExercise, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(18) })
        root.addView(action("TERMINAR SESIÓN") {
            AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Terminar entrenamiento")
                .setMessage("¿Salir del entrenamiento guiado?")
                .setNegativeButton("Seguir", null)
                .setPositiveButton("Salir") { _, _ -> showSavedTrainingPlans() }.show()
        }, LinearLayout.LayoutParams(-1, dp(54)))
        fun current() = items.getJSONObject(exercise)
        fun count() = current().optInt("sets", 1).coerceAtLeast(1)
        fun blockCount() = current().optInt("blocks", 1).coerceAtLeast(1)
        fun duration(key: String) = current().optInt(key, 0).coerceAtLeast(0)
        fun timed() = current().optString("mode") == "Tiempo"
        fun emom() = current().optString("type") == "EMOM"
        fun repeaters() = current().optString("type") == "Repeaters"
        fun beep(finishedExercise: Boolean = false) {
            val total = if (finishedExercise) 3 else 2
            for (i in 0 until total) {
                handler.postDelayed({
                    if (!stopped) runCatching {
                        tone.startTone(ToneGenerator.TONE_SUP_PIP, 150)
                    }
                }, i * 240L)
            }
        }
        fun stopTimer() {
            secondsLeft = 0
            deadline = 0L
            paused = false
        }
        fun display() {
            val e = current()
            heading.text = if (phase == "between") "DESCANSO ENTRE EJERCICIOS" else e.optString("name") + if (e.optString("edge").isNotBlank()) "\nRegleta: " + e.optString("edge") else ""
            details.text = "Ejercicio ${exercise + 1}/${items.length()} · Bloque $block/${blockCount()} · Serie $series/${count()}" +
                (if (repeaters()) " · Repetición $repeaterNumber/${current().optInt("repeats", 1)}" else "") +
                (if (emom()) " · Ronda $emomRound/${current().optInt("rounds", 1)}" else "") +
                if (e.optString("weight").isNotBlank()) "\nLastre/asistencia: ${e.optString("weight")} kg" else ""
            if (trainingNotes(e).isNotBlank()) details.append("\n" + trainingNotes(e))
            if (phase == "between") details.text = "Ejercicio completado: ${exercise + 1}/${items.length()} · Siguiente: ${items.getJSONObject(exercise + 1).optString("name")}"
            val phaseColor = when (phase) {
                "work", "ready", "next" -> Color.rgb(45, 190, 95)
                "rest", "between", "blockrest" -> Color.rgb(235, 75, 75)
                else -> accentColor
            }
            heading.setTextColor(phaseColor)
            clock.setTextColor(phaseColor)
            status.setTextColor(phaseColor)
            progressFill.setBackgroundColor(phaseColor)
            val totalSeconds = when (phase) {
                "work" -> e.optDouble("amount", 10.0).toInt().coerceAtLeast(1)
                "rest" -> (if (repeaters() && repeaterNumber < current().optInt("repeats", 1)) current().optInt("offSeconds", 0) else duration("rest")).coerceAtLeast(1)
                "between" -> duration("between").coerceAtLeast(1)
                "blockrest" -> duration("blockRest").coerceAtLeast(1)
                else -> 0
            }
            progressTrack.visibility = if (totalSeconds > 0) View.VISIBLE else View.GONE
            val fraction = if (totalSeconds > 0)
                (1f - secondsLeft.toFloat() / totalSeconds).coerceIn(0f, 1f) else 0f
            progressTrack.post {
                if (!stopped && progressTrack.width > 0) {
                    progressFill.layoutParams = android.widget.FrameLayout.LayoutParams(
                        (progressTrack.width * fraction).toInt(), -1)
                }
            }
            val amount = e.optString("amount", "10")
            clock.text = if ((phase == "ready" || phase == "next") && !timed()) "$amount ${trainingUnit(e).uppercase()}" else
                "%02d:%02d".format(secondsLeft / 60, secondsLeft % 60)
            status.text = when (phase) {
                "ready" -> if (timed()) "Listo para iniciar las series automáticas" else "Haz las repeticiones y confirma al terminar"
                "work" -> if (emom()) "EMOM · RONDA CADA MINUTO" else if (repeaters()) "REPEATERS · COLGADO" else if (e.optBoolean("selfManaged")) "BLOQUE AUTOGESTIONADO" else "TRABAJO · SUSPENSIÓN / TIEMPO"
                "rest" -> if (repeaters() && repeaterNumber < current().optInt("repeats", 1)) "REPEATERS · SUELTO" else "DESCANSO ENTRE SERIES"
                "between" -> "DESCANSO ENTRE EJERCICIOS"
                "blockrest" -> "DESCANSO ENTRE BLOQUES"
                "next" -> "Descanso terminado. Prepárate para la siguiente serie"
                "change" -> "Siguiente ejercicio preparado"
                else -> "Entrenamiento completado"
            }
            primary.text = when (phase) {
                "ready" -> if (timed()) "INICIAR TIEMPOS" else "SERIE COMPLETADA"
                "next" -> if (timed()) "INICIAR SERIE" else "SERIE COMPLETADA"
                "change" -> "CONTINUAR"
                "done" -> "VOLVER A MIS ENTRENAMIENTOS"
                else -> "EN CURSO"
            }
            primary.isEnabled = phase in listOf("ready", "next", "change", "done")
            secondary.visibility = if (phase in listOf("work", "rest", "between", "blockrest")) View.VISIBLE else View.GONE
            secondary.text = if (paused) "REANUDAR" else "PAUSAR"
            skipExercise.visibility = if (phase == "done") View.GONE else View.VISIBLE
        }
        fun advance() {
            if (series < count()) {
                series++
                phase = "next"
            } else if (block < blockCount()) {
                block++
                series = 1
                phase = "next"
            } else if (exercise < items.length() - 1) {
                phase = "change"
            } else {
                phase = "done"
            }
            display()
        }
        fun beginTimer(seconds: Int, type: String) {
            secondsLeft = seconds.coerceAtLeast(0)
            lastBetweenCountdownBeep = -1
            lastWorkRestCountdownBeep = -1
            lastEmomBeep = -1
            phase = type
            paused = false
            deadline = SystemClock.elapsedRealtime() + secondsLeft * 1000L
            display()
        }
        val tick = object : Runnable {
            override fun run() {
                if (stopped) return
                if (!paused && phase in listOf("work", "rest", "between", "blockrest")) {
                    val left = ((deadline - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
                    secondsLeft = left
                    // Aviso sonoro de los últimos diez segundos entre ejercicios.
                    if (phase == "between" && left in 1..10 && left != lastBetweenCountdownBeep) {
                        lastBetweenCountdownBeep = left
                        runCatching { tone.startTone(ToneGenerator.TONE_SUP_PIP, 110) }
                    }
                    // Tres pitidos finales para trabajo y descanso entre series.
                    // El descanso ENTRE EJERCICIOS conserva sus diez pitidos actuales.
                    if (phase in listOf("work", "rest", "blockrest") && left in 1..3 && left != lastWorkRestCountdownBeep) {
                        lastWorkRestCountdownBeep = left
                        runCatching { tone.startTone(ToneGenerator.TONE_SUP_PIP, 110) }
                    }
                    if (phase == "work" && emom() && left > 3 && left > 0 && left % 60 in 1..3 && left != lastEmomBeep) {
                        lastEmomBeep = left
                        runCatching { tone.startTone(ToneGenerator.TONE_SUP_PIP, 110) }
                    }
                    if (left == 0) {
                        beep((phase == "work" && series == count()) || phase == "between")
                        when (phase) {
                            "work" -> when {
                                emom() -> { if (emomRound < current().optInt("rounds", 1)) { emomRound++; beginTimer(60, "work") } else { emomRound = 1; if (series < count() && duration("rest") > 0) beginTimer(duration("rest"), "rest") else advance() } }
                                repeaters() && repeaterNumber < current().optInt("repeats", 1) -> beginTimer(current().optInt("offSeconds", 0), "rest")
                                repeaters() && series < count() && duration("rest") > 0 -> beginTimer(duration("rest"), "rest")
                                repeaters() && series < count() -> { series++; repeaterNumber = 1; beginTimer(duration("amount").coerceAtLeast(1), "work") }
                                else -> {
                                    if (series < count() && duration("rest") > 0) beginTimer(duration("rest"), "rest")
                                    else if (series < count()) {
                                        series++
                                        repeaterNumber = 1
                                        beginTimer(current().optDouble("amount", 10.0).toInt(), "work")
                                    } else if (block < blockCount()) {
                                        if (duration("blockRest") > 0) beginTimer(duration("blockRest"), "blockrest")
                                        else { block++; series = 1; repeaterNumber = 1; emomRound = 1; beginTimer(duration("amount").coerceAtLeast(1), "work") }
                                    } else if (exercise < items.length() - 1) beginTimer(duration("between"), "between") else advance()
                                }
                            }
                            "rest" -> {
                                if (repeaters() && repeaterNumber < current().optInt("repeats", 1)) repeaterNumber++
                                else { series++; repeaterNumber = 1 }
                                if (timed()) beginTimer(current().optDouble("amount", 10.0).toInt(), "work")
                                else { phase = "next"; display() }
                            }
                            "blockrest" -> { block++; series = 1; repeaterNumber = 1; emomRound = 1; if (timed()) beginTimer(duration("amount").coerceAtLeast(1), "work") else { phase = "next"; display() } }
                            "between" -> {
                                exercise++
                                block = 1
                                series = 1
                                repeaterNumber = 1
                                emomRound = 1
                                phase = "ready"
                                display()
                            }
                        }
                    } else display()
                }
                handler.postDelayed(this, 150)
            }
        }
        primary.setOnClickListener {
            when (phase) {
                "ready", "next" -> {
                    repeaterNumber = 1
                    emomRound = 1
                    if (timed()) beginTimer(current().optDouble("amount", 10.0).toInt(), "work")
                    else if (series < count()) beginTimer(duration("rest"), "rest")
                    else if (block < blockCount()) {
                        if (duration("blockRest") > 0) beginTimer(duration("blockRest"), "blockrest") else advance()
                    }
                    else if (exercise < items.length() - 1) beginTimer(duration("between"), "between")
                    else { phase = "done"; display(); beep(true) }
                }
                "change" -> {
                    if (duration("between") > 0) beginTimer(duration("between"), "between")
                    else { exercise++; block = 1; series = 1; phase = "ready"; display() }
                }
                "done" -> {
                    if (!skippedAnyExercise) markTrainingCompleted(plan)
                    showSavedTrainingPlans()
                }
            }
        }
        skipExercise.setOnClickListener {
            if (phase != "done") {
                skippedAnyExercise = true
                stopTimer()
                if (exercise < items.length() - 1) {
                    exercise++
                    block = 1
                    series = 1
                    repeaterNumber = 1
                    emomRound = 1
                    phase = "ready"
                } else {
                    phase = "done"
                    beep(true)
                }
                display()
            }
        }
        secondary.setOnClickListener {
            if (paused) {
                deadline = SystemClock.elapsedRealtime() + secondsLeft * 1000L
                paused = false
            } else {
                secondsLeft = ((deadline - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
                paused = true
            }
            display()
        }
        display()
        navigateTo(root)
        // navigateTo cancels the previous timer; register this session afterwards.
        trainingTimerStop = {
            stopped = true
            handler.removeCallbacks(tick)
            tone.release()
        }
        handler.post(tick)
    }

    private fun cloudPage(title: String, mainSection: Boolean = false): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (title in setOf("ENTRENAMIENTOS", "ROCÓDROMOS", "PDF IMPORTADOS", "MIS PLANES Y SEMANAS")) {
                background = android.graphics.drawable.LayerDrawable(arrayOf(
                    resources.getDrawable(R.drawable.file_00000000fa5081f4b5e8a14e380b09a6, theme),
                    android.graphics.drawable.ColorDrawable(Color.argb(160, 8, 12, 17))
                ))
            } else setBackgroundColor(backgroundColor)
            tag = title
            setPadding(dp(22), dp(16), dp(22), dp(26))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.vorkan_logo); scaleType = ImageView.ScaleType.FIT_CENTER },
                    LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(12) })
                addView(TextView(this@MainActivity).apply {
                    text = "VORKAN  /  CLIMB 2.0"
                    textSize = 11f
                    letterSpacing = 0.16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(accentColor)
                })
            }, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(10) })
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 27f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, dp(22))
            })
        }
    }

    private fun showCreateCloudGym() {
        val user = FirebaseAuth.getInstance().currentUser ?: return showWelcome()
        val nameInput = EditText(this).apply { hint = "Nombre del rocódromo"; setSingleLine(true) }
        val cityInput = EditText(this).apply { hint = "Localidad (opcional)"; setSingleLine(true) }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            addView(nameInput)
            addView(cityInput)
        }
        AlertDialog.Builder(this).setTitle("Crear rocódromo compartido")
            .setView(fields).setNegativeButton("Cancelar", null)
            .setPositiveButton("Crear") { _, _ ->
                val name = nameInput.text.toString().trim()
                val city = cityInput.text.toString().trim()
                if (name.length !in 2..100 || city.length > 100) {
                    Toast.makeText(this, "Nombre de 2 a 100 caracteres", Toast.LENGTH_LONG).show()
                } else {
                    val doc = FirebaseFirestore.getInstance().collection("gyms").document()
                    doc.set(mapOf("name" to name, "city" to city, "ownerId" to user.uid,
                        "createdAt" to FieldValue.serverTimestamp()))
                        .addOnSuccessListener {
                            Toast.makeText(this, "Rocódromo creado en la nube", Toast.LENGTH_SHORT).show()
                            showCloudGyms()
                        }.addOnFailureListener {
                            Toast.makeText(this, "Error al crear: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                }
            }.show()
    }

    private fun showCloudGyms() {
        val user = FirebaseAuth.getInstance().currentUser ?: return showWelcome()
        val page = cloudPage("MIS ROCÓDROMOS EN LA NUBE")
        val progress = TextView(this).apply {
            text = "Cargando rocódromos…"
            setTextColor(mutedColor)
        }
        page.addView(progress)
        navigateTo(page)
        FirebaseFirestore.getInstance().collection("gyms")
            .whereEqualTo("ownerId", user.uid).limit(50).get()
            .addOnSuccessListener { result ->
                progress.text = if (result.isEmpty) "Todavía no has creado rocódromos en la nube." else ""
                for (gym in result.documents) {
                    val name = gym.getString("name") ?: "Sin nombre"
                    page.addView(action("⌂  $name  · ADMINISTRADOR →") {
                        showCloudGymDetails(gym.id, name, true)
                    }, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(10) })
                }
            }.addOnFailureListener {
                progress.text = "No se pudo consultar Firebase: ${it.localizedMessage}"
            }
    }

    private fun showCloudDirectory() {
        val page = cloudPage("BUSCAR ROCÓDROMOS")
        val query = EditText(this).apply {
            hint = "Escribe el nombre o la localidad"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
        }
        page.addView(query, LinearLayout.LayoutParams(-1, dp(58)))
        val progress = TextView(this).apply {
            text = "Consultando Firebase…"
            setTextColor(mutedColor)
            setPadding(0, dp(12), 0, dp(12))
        }
        page.addView(progress)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(results)
        navigateTo(page)
        fun load() {
            progress.text = "Consultando Firebase…"
            results.removeAllViews()
            FirebaseFirestore.getInstance().collection("gyms").limit(100)
                .get(com.google.firebase.firestore.Source.SERVER)
                .addOnSuccessListener { snapshot ->
                    val docs = snapshot.documents
                    fun render(filter: String) {
                        results.removeAllViews()
                        val matched = docs.filter { gym ->
                            val name = gym.getString("name").orEmpty()
                            val city = gym.getString("city").orEmpty()
                            name.contains(filter, ignoreCase = true) ||
                                city.contains(filter, ignoreCase = true)
                        }
                        progress.text = if (matched.isEmpty()) {
                            if (docs.isEmpty()) "Firebase no ha devuelto rocódromos. Comprueba que PRUEBA VORKAN siga en el proyecto." 
                            else "No hay coincidencias. Prueba otro nombre."
                        } else "${matched.size} rocódromo(s) encontrado(s)"
                        for (gym in matched) {
                            val name = gym.getString("name") ?: "Sin nombre"
                            val city = gym.getString("city").orEmpty()
                            val isOwner = gym.getString("ownerId") ==
                                FirebaseAuth.getInstance().currentUser?.uid
                            results.addView(action("⌕  $name ${if (city.isNotBlank()) "· $city" else ""} →") {
                                showCloudGymDetails(gym.id, name, isOwner)
                            }, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(10) })
                        }
                    }
                    render(query.text.toString().trim())
                    query.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                            render(s?.toString()?.trim().orEmpty())
                        }
                        override fun afterTextChanged(s: Editable?) {}
                    })
                }.addOnFailureListener { error ->
                    val code = (error as? com.google.firebase.firestore.FirebaseFirestoreException)?.code
                    progress.text = when (code) {
                        com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                            "Firebase ha rechazado el acceso. Hay que revisar las reglas de Firestore."
                        com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE ->
                            "No se puede contactar con el servidor de Firestore. Comprueba la conexión e inténtalo de nuevo."
                        else -> "Error Firebase (${code ?: "desconocido"}): ${error.localizedMessage}"
                    }
                }
        }
        page.addView(action("↻  ACTUALIZAR LISTADO") { showCloudDirectory() },
            LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        load()
    }

    private fun enterCloudGym(gymId: String, name: String) {
        activeGymId = gymId
        activeCloudGymId = gymId
        activeCloudGymOwner = FirebaseAuth.getInstance().currentUser?.uid != null &&
            FirebaseAuth.getInstance().currentUser?.uid == cloudOwnerId
        navigateTo(editorScreen)
        status.text = "Rocódromo: $name · Foto → Presas → Guardar"
    }

    private fun showCloudGymDetails(gymId: String, name: String, isOwner: Boolean) {
        val user = FirebaseAuth.getInstance().currentUser ?: return showWelcome()
        val page = cloudPage(name)
        val statusText = TextView(this).apply {
            text = if (isOwner) "Eres administrador de este rocódromo." else "Comprobando acceso…"
            textSize = 15f
            setTextColor(mutedColor)
            setPadding(0, dp(8), 0, dp(20))
        }
        page.addView(statusText)
        navigateTo(page)
        if (isOwner) {
            page.addView(action("ENTRAR AL ROCÓDROMO", accentColor, backgroundColor) {
                cloudOwnerId = user.uid
                enterCloudGym(gymId, name)
            }, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(12) })
            page.addView(action("SOLICITUDES PENDIENTES") { showGymRequests(gymId, name) },
                LinearLayout.LayoutParams(-1, dp(58)))
            return
        }
        val db = FirebaseFirestore.getInstance()
        db.collection("gyms").document(gymId).collection("members").document(user.uid).get()
            .addOnSuccessListener { member ->
                if (member.exists()) {
                    statusText.text = "Ya eres miembro de este rocódromo."
                    page.addView(action("ENTRAR AL ROCÓDROMO", accentColor, backgroundColor) {
                        cloudOwnerId = null
                        enterCloudGym(gymId, name)
                    }, LinearLayout.LayoutParams(-1, dp(58)))
                } else {
                    db.collection("gyms").document(gymId).collection("requests").document(user.uid).get()
                        .addOnSuccessListener { request ->
                            if (request.exists() && request.getString("status") == "pending") {
                                statusText.text = "Solicitud enviada. Esperando aprobación."
                            } else {
                                statusText.text = "Para entrar necesitas autorización del administrador."
                                page.addView(action("SOLICITAR ACCESO", accentColor, backgroundColor) {
                                    db.collection("gyms").document(gymId).collection("requests")
                                        .document(user.uid).set(mapOf("userId" to user.uid,
                                            "status" to "pending", "createdAt" to FieldValue.serverTimestamp()))
                                        .addOnSuccessListener { showCloudGymDetails(gymId, name, false) }
                                        .addOnFailureListener {
                                            Toast.makeText(this, "No se pudo solicitar: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
                                        }
                                }, LinearLayout.LayoutParams(-1, dp(58)))
                            }
                        }.addOnFailureListener { statusText.text = "Error: ${it.localizedMessage}" }
                }
            }.addOnFailureListener { statusText.text = "Error: ${it.localizedMessage}" }
    }

    private fun showGymRequests(gymId: String, name: String) {
        val page = cloudPage("SOLICITUDES · $name")
        val progress = TextView(this).apply {
            text = "Cargando solicitudes…"
            setTextColor(mutedColor)
        }
        page.addView(progress)
        navigateTo(page)
        val db = FirebaseFirestore.getInstance()
        val gym = db.collection("gyms").document(gymId)
        gym.collection("requests").whereEqualTo("status", "pending").limit(100).get()
            .addOnSuccessListener { result ->
                progress.text = if (result.isEmpty) "No hay solicitudes pendientes." else ""
                for (request in result.documents) {
                    val uid = request.id
                    page.addView(action("ACEPTAR · ${uid.take(12)}…", accentColor, backgroundColor) {
                        val batch = db.batch()
                        batch.set(gym.collection("members").document(uid),
                            mapOf("userId" to uid, "role" to "member",
                                "joinedAt" to FieldValue.serverTimestamp()))
                        batch.update(request.reference, "status", "approved")
                        batch.commit()
                            .addOnSuccessListener { showGymRequests(gymId, name) }
                            .addOnFailureListener {
                                Toast.makeText(this, "No se pudo aprobar: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
                            }
                    }, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(10) })
                    page.addView(action("RECHAZAR · ${uid.take(12)}…") {
                        request.reference.update("status", "rejected")
                            .addOnSuccessListener { showGymRequests(gymId, name) }
                            .addOnFailureListener {
                                Toast.makeText(this, "No se pudo rechazar: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
                            }
                    }, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(14) })
                }
            }.addOnFailureListener { progress.text = "Error: ${it.localizedMessage}" }
    }

    private var pendingCameraPhoto: File? = null
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = pendingCameraPhoto
        pendingCameraPhoto = null
        if (success && file != null && file.isFile && file.length() > 0L) {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) {
                beginNewPhoto(bitmap)
            } else {
                status.text = "No se pudo leer la fotografía de la cámara."
            }
        }
        file?.delete()
    }

    private fun beginNewPhoto(bitmap: Bitmap) {
        editor.setPhoto(bitmap)
        editor.readOnly = false
        currentId = null
        currentPhotoFile = null
        currentName = ""
        currentGrade = ""
        status.text = "Preparando detección automática de presas…"
        detectHoldsAutomatically()
    }

    private fun detectHoldsAutomatically() {
        // Prepare the bundled detector off the UI thread; users never need
        // to import an ONNX file or manually trigger detection.
        val currentPhoto = editor.photoIdentity()
        Thread {
            val model = File(filesDir, "hold-detector.onnx")
            val result = runCatching {
                if (!model.isFile || model.length() < 1_000_000L) {
                    val temporary = File(filesDir, "hold-detector.onnx.tmp")
                    try {
                        assets.open("hold-detector.onnx").use { input ->
                            temporary.outputStream().use { output -> input.copyTo(output) }
                        }
                        check(temporary.length() > 1_000_000L)
                        check(temporary.renameTo(model))
                    } finally {
                        temporary.delete()
                    }
                }
                model
            }
            runOnUiThread {
                if (editor.photoIdentity() !== currentPhoto || editor.readOnly) return@runOnUiThread
                result.onSuccess { ready ->
                    status.text = "Detectando presas automáticamente…"
                    editor.detectOffline(ready) { message -> status.text = message }
                }.onFailure {
                    status.text = "No se pudo iniciar la detección: ${it.message}"
                }
            }
        }.start()
    }

    private fun choosePhotoSource() {
        // Use the same dark VORKAN styling as the rest of the app.
        // The previous Android system alert appeared as a large white panel.
        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(backgroundColor, 20)
            setPadding(dp(18), dp(18), dp(18), dp(16))
        }
        panel.addView(TextView(this).apply {
            text = "NUEVA FOTO"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setPadding(dp(6), dp(4), dp(6), dp(14))
        })
        fun option(label: String, onSelect: () -> Unit) {
            panel.addView(action(label) {
                dialog.dismiss()
                onSelect()
            }, LinearLayout.LayoutParams(-1, dp(56)).apply {
                bottomMargin = dp(10)
            })
        }
        option("▧  ELEGIR DE LA GALERÍA") { picker.launch("image/*") }
        option("◎  HACER FOTO CON LA CÁMARA") {
            runCatching {
                val file = File.createTempFile("vorkan-camera-", ".jpg", cacheDir)
                pendingCameraPhoto = file
                val uri = FileProvider.getUriForFile(this,
                    "${packageName}.fileprovider", file)
                camera.launch(uri)
            }.onFailure {
                pendingCameraPhoto?.delete()
                pendingCameraPhoto = null
                status.text = "No se pudo abrir la cámara: ${it.message}"
            }
        }
        option("CANCELAR") { }
        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(resources.displayMetrics.widthPixels - dp(40), -2)
    }

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bitmap = BitmapFactory.decodeStream(stream)
                    if (bitmap != null) {
                        beginNewPhoto(bitmap)
                    } else status.text = "No se pudo decodificar la foto."
                }
            } catch (e: Exception) {
                status.text = "Error al abrir la foto: ${e.message}"
            }
        }
    }

    private val exportBackup = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) runCatching {
            val all = storage.listFiles()?.filter { it.isFile && it.extension == "json" } ?: emptyList()
            val valid = all.mapNotNull { metadata ->
                runCatching {
                    val data = JSONObject(metadata.readText())
                    val photoName = data.getString("photo")
                    check(Regex("^[a-zA-Z0-9_-]{1,80}\\.jpg$").matches(photoName))
                    val photo = File(storage, photoName)
                    check(photo.isFile && photo.length() > 0)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(photo.absolutePath, bounds)
                    check(bounds.outWidth > 0 && bounds.outHeight > 0)
                    metadata to photo
                }.getOrNull()
            }
            check(valid.isNotEmpty()) { "No hay bloques completos para exportar" }
            val files = valid.flatMap { listOf(it.first, it.second) }.distinctBy { it.name }
            contentResolver.openOutputStream(uri)?.use { output ->
                ZipOutputStream(output).use { zip ->
                    files.forEach { file ->
                        zip.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            } ?: error("No se pudo crear la copia")
            val omitted = all.size - valid.size
            status.text = "Copia exportada: ${valid.size} bloques." +
                if (omitted > 0) " Atención: $omitted bloques sin foto se han omitido." else ""
        }.onFailure { status.text = "Error al exportar: ${it.message}" }
    }

    private val importBackup = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            AlertDialog.Builder(this)
                .setTitle("Restaurar copia")
                .setMessage("Se añadirán los bloques de la copia. Los bloques actuales no se sobrescribirán.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Restaurar") { _, _ ->
                    runCatching { restoreArchive(uri) }
                        .onSuccess { (added, skipped) -> status.text = "Restaurados: $added bloques nuevos." +
                            if (skipped > 0) " $skipped omitidos por falta de fotografía o datos." else "" }
                        .onFailure { status.text = "Error al restaurar: ${it.message}" }
                }.show()
        }
    }

    private fun restoreArchive(uri: Uri): Pair<Int, Int> {
        val staging = File(cacheDir, "restore-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            var totalBytes = 0L
            var count = 0
            contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        check(!entry.isDirectory && Regex("^[a-zA-Z0-9_-]{1,80}\\.(json|jpg)$").matches(name)) {
                            "Archivo de copia no válido"
                        }
                        check(++count <= 2000) { "Demasiados archivos" }
                        val target = File(staging, name)
                        check(!target.exists()) { "Archivo duplicado en la copia" }
                        target.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                totalBytes += n
                                check(totalBytes <= 400L * 1024 * 1024) { "Copia demasiado grande" }
                                output.write(buffer, 0, n)
                            }
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("No se pudo leer la copia")
            var imported = 0
            var skipped = 0
            staging.listFiles()?.filter { it.extension == "json" }?.forEach { jsonFile ->
                val result = runCatching {
                    val data = JSONObject(jsonFile.readText())
                    val id = data.getString("id")
                    val photo = data.getString("photo")
                    check(Regex("^[a-zA-Z0-9_-]{1,80}$").matches(id))
                    check(Regex("^[a-zA-Z0-9_-]{1,80}\\.jpg$").matches(photo))
                    val jpgFile = File(staging, photo)
                    val existingPhoto = File(storage, photo)
                    val source = if (jpgFile.isFile && jpgFile.length() > 0) jpgFile else existingPhoto
                    check(source.isFile && source.length() > 0)
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(source.absolutePath, options)
                    check(options.outWidth > 0 && options.outHeight > 0)
                    val metadata = File(storage, "$id.json")
                    if (!metadata.exists()) {
                        if (!existingPhoto.exists()) source.copyTo(existingPhoto)
                        jsonFile.copyTo(metadata)
                        imported++
                    }
                }
                if (result.isFailure) skipped++
            }
            return imported to skipped
        } finally {
            staging.deleteRecursively()
        }
    }

    private val backgroundColor = Color.rgb(16, 20, 25)
    private val panelColor = Color.rgb(35, 43, 51)
    private val mutedColor = Color.rgb(173, 181, 187)
    private val accentColor = Color.rgb(247, 148, 29)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radius: Int = 16, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun action(label: String, fill: Int = panelColor, foreground: Int = Color.WHITE,
                       onTap: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(foreground)
        background = shape(fill, 20)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        elevation = dp(2).toFloat()
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
    }

    private fun addRow(parent: LinearLayout, vararg items: TextView) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        items.forEach { item ->
            row.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0)
            })
        }
        parent.addView(row)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mantener la pantalla activa mientras VORKAN esté en primer plano.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                navigateBackInApp()
            }
        })
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(10))
        }
        header.addView(TextView(this).apply {
            text = "VORKAN  /  CLIMB"
            textSize = 12f
            letterSpacing = 0.16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
        })
        header.addView(TextView(this).apply {
            text = "Tu muro.\nTus retos."
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setLineSpacing(dp(1).toFloat(), 1f)
        })
        header.addView(TextView(this).apply {
            text = "DETECTA  ·  CREA  ·  ESCALA"
            textSize = 12f
            setTextColor(mutedColor)
            setPadding(0, dp(4), 0, 0)
        })
        root.addView(header)

        editor = HoldView(this).apply {
            background = shape(panelColor, 18)
        }
        status = TextView(this).apply {
            text = "Elige una foto de tu plafón para empezar."
            textSize = 12f
            setTextColor(mutedColor)
            setPadding(dp(20), dp(10), dp(20), dp(12))
            maxLines = 2
        }

        addRow(root, action("←  MIS ROCÓDROMOS") { showGymsHome() })
        addRow(root,
            action("＋  NUEVA FOTO", accentColor, backgroundColor) { choosePhotoSource() },
            action("▦  MIS BLOQUES") {
                if (activeCloudGymId != null) {
                    status.text = "Sincronizando bloques…"
                    syncCloudBlocks { showLibrary() }
                } else showLibrary()
            }
        )
        val subtitle = TextView(this).apply {
            text = "01   SELECCIONA LAS PRESAS"
            textSize = 11f
            letterSpacing = 0.09f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(mutedColor)
            setPadding(dp(20), dp(12), 0, dp(4))
        }
        root.addView(subtitle)
        addRow(root,
            action("●  SALIDA", Color.rgb(26, 69, 57), Color.rgb(105, 244, 165)) {
                editor.markColor = Color.GREEN
                status.text = "Salida seleccionada. Toca la presa para detectarla."
            },
            action("●  PRESA", Color.rgb(76, 65, 35), Color.rgb(255, 222, 119)) {
                editor.markColor = Color.YELLOW
                status.text = "Presa permitida seleccionada."
            },
            action("●  TOP", Color.rgb(82, 40, 50), Color.rgb(255, 143, 152)) {
                editor.markColor = Color.RED
                status.text = "Top seleccionado."
            }
        )
        val photoContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), 0)
        }
        photoContainer.addView(editor, LinearLayout.LayoutParams(-1, -1))
        root.addView(photoContainer, LinearLayout.LayoutParams(-1, 0, 1f))
        addRow(root, action("⛶  CREAR A PANTALLA COMPLETA", accentColor, backgroundColor) {
            showDraftFullscreen()
        })
        addRow(root,
            action("＋  AMPLIAR") {
                editor.zoomIn()
                status.text = "Imagen ampliada. Arrastra para desplazarte y toca la presa."
            },
            action("◉  LUZ DE PRESAS") {
                editor.spotlightEnabled = !editor.spotlightEnabled
                editor.invalidate()
                status.text = if (editor.spotlightEnabled)
                    "Resaltado activado: las presas marcadas quedan iluminadas."
                else "Resaltado desactivado: fotografía con brillo normal."
            }
        )
        addRow(root,
            action("⤢  FOTO COMPLETA") {
                editor.resetView()
                status.text = "Vista completa. Amplía con dos dedos para marcar."
            },
            action("↶  DESHACER") {
                editor.undoLastMark()
                status.text = "Última marca eliminada."
            },
            action("✕  LIMPIAR") {
                AlertDialog.Builder(this).setTitle("Borrar todas las marcas")
                    .setMessage("¿Quieres quitar las marcas de esta foto?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Borrar") { _, _ -> editor.clearMarks() }.show()
            }
        )
        root.addView(status)
        addRow(root, action("GUARDAR COMO NUEVO  →", accentColor, backgroundColor) { showSaveDialog() })
        editorScreen = root
        val alreadySignedIn = FirebaseApp.getApps(this).isNotEmpty() &&
            FirebaseAuth.getInstance().currentUser != null
        if (alreadySignedIn) showGymsHome() else showWelcome()
    }

    private fun showBrandIntroOnce() {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(30), dp(24), dp(30))
            setBackgroundColor(backgroundColor)
        }
        splash.addView(ImageView(this).apply { setImageResource(R.drawable.vorkan_logo); scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(190), dp(190)))
        splash.addView(TextView(this).apply {
            text = "VORKAN CLIMB"
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(210, 213, 216))
            setPadding(0, dp(20), 0, dp(6))
        })
        splash.addView(TextView(this).apply {
            text = "TU PRÓXIMO MOVIMIENTO"
            letterSpacing = 0.17f
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
        })
        splash.setOnClickListener { dialog.dismiss() }
        dialog.setContentView(splash)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        splash.postDelayed({ if (dialog.isShowing) dialog.dismiss() }, 1050L)
    }

    override fun onDestroy() {
        if (::editor.isInitialized) editor.releaseResources()
        super.onDestroy()
    }

    private fun showDraftFullscreen() {
        if (!editor.hasPhoto()) {
            status.text = "Primero elige una foto."
            return
        }
        if (editor.readOnly) {
            status.text = "Este bloque está terminado y no se puede editar."
            return
        }
        val parent = editor.parent as? android.view.ViewGroup ?: return
        val originalIndex = parent.indexOfChild(editor)
        parent.removeView(editor)
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        val title = TextView(this).apply {
            text = "CREANDO BLOQUE  ·  VORKAN"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(8))
        }
        frame.addView(title)
        frame.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        var restored = false
        fun restore() {
            if (restored) return
            restored = true
            (editor.parent as? android.view.ViewGroup)?.removeView(editor)
            parent.addView(editor, originalIndex, LinearLayout.LayoutParams(-1, -1))
            editor.resetView()
        }
        dialog.setOnDismissListener { restore() }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK &&
                event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else keyCode == android.view.KeyEvent.KEYCODE_BACK
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(12))
        }
        fun addControls(vararg views: TextView) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            views.forEach { v ->
                row.addView(v, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            controls.addView(row)
        }
        addControls(
            action("● SALIDA", Color.rgb(26, 69, 57), Color.rgb(105, 244, 165)) { editor.markColor = Color.GREEN },
            action("● PRESA", Color.rgb(76, 65, 35), Color.rgb(255, 222, 119)) { editor.markColor = Color.YELLOW },
            action("● TOP", Color.rgb(82, 40, 50), Color.rgb(255, 143, 152)) { editor.markColor = Color.RED }
        )
        // Compact toolbar: holds toggle off by tapping them again, so an
        // always-visible undo row is unnecessary. Keep essential tools.
        addControls(
            action("⤢ ENCAJAR") { editor.resetView() },
            action("◉ LUZ") {
                editor.spotlightEnabled = !editor.spotlightEnabled
                editor.invalidate()
            },
            action("↶ DESHACER") { editor.undoLastMark() }
        )
        addControls(
            action("← VOLVER") { dialog.dismiss() },
            action("GUARDAR BLOQUE →", accentColor, backgroundColor) {
                dialog.dismiss()
                showSaveDialog()
            }
        )
        val controlsScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(controls)
        }
        frame.addView(controlsScroll, LinearLayout.LayoutParams(-1, -2))
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        dialog.setContentView(frame)
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        dialog.window?.navigationBarColor = backgroundColor
        dialog.window?.statusBarColor = backgroundColor
    }

    private fun publishCloudBlock(data: JSONObject) {
        val gym = activeCloudGymId ?: return
        val user = FirebaseAuth.getInstance().currentUser ?: return
        try {
            val photo = File(storage, data.optString("photo"))
            val options = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bitmap = BitmapFactory.decodeFile(photo.absolutePath, options) ?: error("Foto inválida")
            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 50, output)
            bitmap.recycle()
            require(output.size() < 400000) { "Foto demasiado grande" }
            val rawMarks = data.optJSONArray("marks") ?: JSONArray()
            val marksList = (0 until rawMarks.length()).map { index ->
                val mark = rawMarks.getJSONObject(index)
                val values = mutableMapOf<String, Any>(
                    "x" to mark.getDouble("x"), "y" to mark.getDouble("y"),
                    "color" to mark.getInt("color"), "radius" to mark.optDouble("radius", -1.0))
                mark.optJSONArray("outline")?.let { outline ->
                    values["outline"] = (0 until outline.length()).map { j ->
                        val pair = outline.getJSONArray(j)
                        mapOf("x" to pair.getDouble(0), "y" to pair.getDouble(1))
                    }
                }
                values
            }
            val fields = hashMapOf<String, Any>(
                "id" to data.optString("id"),
                "name" to data.optString("name"),
                "grade" to data.optString("grade"),
                "kind" to "Bloque",
                "photoBase64" to Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP),
                "marks" to marksList,
                "authorId" to user.uid,
                "authorName" to (user.displayName ?: "Miembro"),
                "createdAt" to FieldValue.serverTimestamp())
            val blockRef = FirebaseFirestore.getInstance().collection("gyms").document(gym)
                .collection("blocks").document(data.optString("id"))
            blockRef.get(com.google.firebase.firestore.Source.SERVER)
                .addOnSuccessListener { existing ->
                    if (existing.exists()) {
                        status.text = "El bloque ya está publicado. No se ha duplicado."
                    } else {
                        blockRef.set(fields)
                            .addOnSuccessListener { status.text = "Bloque publicado." }
                            .addOnFailureListener { status.text = "Error al publicar: " + it.localizedMessage }
                    }
                }
                .addOnFailureListener { error ->
                    status.text = "No se pudo comprobar si ya existe: " + error.localizedMessage
                }
        } catch (error: Exception) {
            status.text = "Error: " + error.localizedMessage
        }
    }

    // Cloud sync: APK rebuild requested after previous artifact expired.
    private fun syncCloudBlocks(onComplete: () -> Unit) {
        val gym = activeCloudGymId ?: return onComplete()
        FirebaseFirestore.getInstance().collection("gyms").document(gym)
            .collection("blocks").get().addOnSuccessListener { results ->
                results.documents.forEach { doc ->
                    try {
                        val image = doc.getString("photoBase64") ?: return@forEach
                        val photo = File(storage, doc.id + ".jpg")
                        if (!photo.exists()) photo.writeBytes(Base64.decode(image, Base64.DEFAULT))
                        val marks = JSONArray().apply {
                            (doc.get("marks") as? List<*>)?.forEach { raw ->
                                val mark = JSONObject(raw as Map<*, *>)
                                val outline = (raw as Map<*, *>)["outline"] as? List<*>
                                if (outline != null) {
                                    val points = JSONArray()
                                    outline.forEach { point ->
                                        val xy = point as? Map<*, *> ?: return@forEach
                                        points.put(JSONArray().put(xy["x"]).put(xy["y"]))
                                    }
                                    mark.put("outline", points)
                                }
                                put(mark)
                            }
                        }
                        val data = JSONObject().put("id", doc.id)
                            .put("name", doc.getString("name"))
                            .put("grade", doc.getString("grade"))
                            .put("kind", "Bloque").put("photo", doc.id + ".jpg")
                            .put("marks", marks).put("cloud", true)
                        File(storage, doc.id + ".json").writeText(data.toString())
                    } catch (_: Exception) { }
                }
                onComplete()
            }.addOnFailureListener { error ->
                status.text = "Error de sincronización: " + error.localizedMessage
                Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                onComplete()
            }
    }

    private fun showSaveDialog() {
        if (editor.readOnly) {
            status.text = "Este bloque está cerrado. Crea uno nuevo desde NUEVA FOTO."
            return
        }
        if (!editor.hasPhoto()) {
            status.text = "Primero elige una fotografía."
            return
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 8, 32, 8)
        }
        val name = EditText(this).apply {
            hint = "Nombre del bloque"
            setSingleLine(true)
            setText(if (currentId == null) currentName else "")
        }
        val grade = EditText(this).apply {
            hint = "Grado Fontainebleau (ej. 6A+)"
            setSingleLine(true)
            setText(currentGrade)
        }
        fields.addView(name)
        fields.addView(grade)
        AlertDialog.Builder(this).setTitle("Guardar como bloque nuevo").setView(fields)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                try {
                    val id = UUID.randomUUID().toString()
                    val photoFile = "$id.jpg"
                    val temporary = File(storage, "$id.jpg.tmp")
                    val source = currentPhotoFile?.let { File(storage, it) }
                    if (source != null && source.isFile && source.length() > 0L) {
                        source.copyTo(temporary, overwrite = true)
                    } else {
                        temporary.outputStream().use { out -> editor.writePhoto(out) }
                    }
                    if (!temporary.isFile || temporary.length() == 0L) {
                        error("No se pudo guardar la fotografía")
                    }
                    if (!temporary.renameTo(File(storage, photoFile))) {
                        temporary.delete()
                        error("No se pudo guardar la fotografía")
                    }
                    val data = JSONObject().apply {
                        put("id", id)
                        put("name", name.text.toString().ifBlank { "Sin nombre" })
                        put("grade", grade.text.toString().ifBlank { "Sin grado" })
                        put("kind", "Bloque")
                        put("photo", photoFile)
                        put("marks", editor.exportMarks())
                    }
                    val tempData = File(storage, "$id.json.tmp")
                    tempData.writeText(data.toString())
                    if (!tempData.renameTo(File(storage, "$id.json"))) {
                        tempData.delete()
                        error("No se pudo guardar la ficha")
                    }
                    currentId = id
                    editor.readOnly = true
                    currentPhotoFile = photoFile
                    currentName = data.getString("name")
                    currentGrade = data.getString("grade")
                    status.text = "Guardado en el móvil: ${data.getString("name")}"
                    if (activeCloudGymId != null) publishCloudBlock(data)
                } catch (e: Exception) {
                    status.text = "No se pudo guardar: ${e.message}"
                }
            }.show()
    }

    private var libraryDialog: AlertDialog? = null

    private fun showLibrary() {
        val entries = storage.listFiles { file -> file.extension == "json" }
            ?.mapNotNull { runCatching { JSONObject(it.readText()) }.getOrNull() }
            ?.filter { it.optString("kind", "Bloque") == "Bloque" }
            ?.sortedWith(compareBy<JSONObject> { gradeOrder(it.optString("grade")) }
                .thenBy { it.optString("name").lowercase() })
            ?: emptyList()
        if (entries.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Mis bloques")
                .setMessage("Todavía no hay bloques guardados. Puedes crear uno o restaurar una copia de seguridad.")
                .setNegativeButton("Cerrar", null)
                .setPositiveButton("Restaurar copia") { _, _ ->
                    importBackup.launch(arrayOf("application/zip", "application/octet-stream"))
                }.show()
            return
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val cards = mutableListOf<Pair<JSONObject, View>>()
        entries.forEach { data ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = shape(panelColor, 14)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener { showBlockOptions(data) { libraryDialog?.dismiss() } }
            }
            val thumbnail = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = shape(Color.rgb(40, 53, 65), 10)
                clipToOutline = true
                val file = File(storage, data.optString("photo"))
                if (file.exists()) {
                    val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                    setImageBitmap(BitmapFactory.decodeFile(file.absolutePath, options))
                }
            }
            card.addView(thumbnail, LinearLayout.LayoutParams(dp(82), dp(82)))
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
            }
            details.addView(TextView(this).apply {
                text = data.optString("name", "Sin nombre")
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 2
            })
            val gradeLabel = TextView(this).apply {
                text = "Creador: " + data.optString("grade", "Sin grado").uppercase()
                textSize = 12f
                setTextColor(accentColor)
                setPadding(0, dp(8), 0, 0)
            }
            details.addView(gradeLabel)
            if (activeCloudGymId != null) loadGradeConsensus(data, gradeLabel)
            details.addView(TextView(this).apply {
                text = "Abrir o eliminar"
                textSize = 11f
                setTextColor(mutedColor)
                setPadding(0, dp(5), 0, 0)
            })
            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            cards.add(data to card)
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
            })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(list)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        panel.addView(TextView(this).apply {
            text = "VORKAN CLIMB  ·  ${entries.size} BLOQUES"
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(22), dp(24), dp(22), dp(12))
        })
        val search = EditText(this).apply {
            hint = "Buscar por nombre o grado"
            setSingleLine(true)
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(mutedColor)
            background = shape(panelColor, 12)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        panel.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), 0, dp(16), dp(12))
        })
        val empty = TextView(this).apply {
            text = "No hay bloques que coincidan con la búsqueda."
            textSize = 14f
            setTextColor(mutedColor)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(30), dp(18), dp(30))
            visibility = View.GONE
        }
        panel.addView(empty)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase().orEmpty()
                var visibleCount = 0
                cards.forEach { (data, card) ->
                    val matches = data.optString("name").lowercase().contains(query) ||
                        data.optString("grade").lowercase().contains(query)
                    card.visibility = if (matches) View.VISIBLE else View.GONE
                    if (matches) visibleCount++
                }
                empty.visibility = if (visibleCount == 0) View.VISIBLE else View.GONE
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (activeCloudGymId != null) {
            panel.addView(action("PUBLICAR BLOQUES DE ESTE MÓVIL", accentColor, backgroundColor) {
                AlertDialog.Builder(this)
                    .setTitle("Publicar bloques")
                    .setMessage("Compartir los bloques guardados en este móvil con todos los miembros del rocódromo?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Publicar") { _, _ ->
                        entries.forEach { publishCloudBlock(it) }
                        libraryDialog?.dismiss()
                    }.show()
            }, LinearLayout.LayoutParams(-1, dp(54)))
        }
        addRow(panel,
            action("↑  EXPORTAR COPIA") { exportBackup.launch("escalada-bloques.zip") },
            action("↓  RESTAURAR") { importBackup.launch(arrayOf("application/zip", "application/octet-stream")) }
        )
        val dialog = AlertDialog.Builder(this).setView(panel).create()
        libraryDialog = dialog
        dialog.setOnDismissListener { if (libraryDialog === dialog) libraryDialog = null }
        panel.addView(action("CERRAR BIBLIOTECA", panelColor, Color.WHITE) {
            dialog.dismiss()
        }, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(8), dp(16), dp(20))
        })
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(-1, -1)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }

    private val voteGrades = (5..9).flatMap { number ->
        listOf("A", "A+", "B", "B+", "C", "C+").map { number.toString() + it }
    }.filter { it != "9C+" && it != "9C" + "+" }.let { grades ->
        grades.takeWhile { it != "9C" } + "9C"
    }

    private fun gradeIndex(grade: String): Int =
        voteGrades.indexOf(grade.trim().uppercase())

    private fun suggestGrade(data: JSONObject, refresh: () -> Unit) {
        val gym = activeCloudGymId ?: run {
            Toast.makeText(this, "Las sugerencias requieren un rocódromo compartido.", Toast.LENGTH_LONG).show()
            return
        }
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val blockId = data.optString("id")
        val blockRef = FirebaseFirestore.getInstance().collection("gyms").document(gym)
            .collection("blocks").document(blockId)
        blockRef.collection("gradeVotes").document(user.uid).get()
            .addOnSuccessListener { existing ->
                val previous = existing.getString("grade")
                var selected = voteGrades.indexOf(previous).takeIf { it >= 0 }
                    ?: gradeIndex(data.optString("grade")).coerceAtLeast(0)
                AlertDialog.Builder(this)
                    .setTitle("Sugerir grado")
                    .setSingleChoiceItems(voteGrades.toTypedArray(), selected) { _, index ->
                        selected = index
                    }
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Guardar") { _, _ ->
                        blockRef.collection("gradeVotes").document(user.uid)
                            .set(mapOf("grade" to voteGrades[selected], "userId" to user.uid))
                            .addOnSuccessListener {
                                Toast.makeText(this, "Grado sugerido: " + voteGrades[selected], Toast.LENGTH_SHORT).show()
                                refresh()
                            }
                            .addOnFailureListener {
                                Toast.makeText(this, "No se pudo votar: " + it.localizedMessage, Toast.LENGTH_LONG).show()
                            }
                    }.show()
            }
            .addOnFailureListener {
                Toast.makeText(this, "No se pudieron consultar tus votos: " + it.localizedMessage, Toast.LENGTH_LONG).show()
            }
    }

    private fun loadGradeConsensus(data: JSONObject, target: TextView) {
        val gym = activeCloudGymId ?: return
        val original = gradeIndex(data.optString("grade"))
        if (original < 0) {
            target.text = "Grado del creador: " + data.optString("grade") + " · Sin consenso válido"
            return
        }
        target.text = "Creador: " + voteGrades[original] +
            "  ·  Consensuado: " + voteGrades[original] + "  (1 valoración)"
        FirebaseFirestore.getInstance().collection("gyms").document(gym)
            .collection("blocks").document(data.optString("id"))
            .collection("gradeVotes").get()
            .addOnSuccessListener { snapshot ->
                val votes = snapshot.documents.mapNotNull { doc ->
                    gradeIndex(doc.getString("grade").orEmpty()).takeIf { it >= 0 }
                }
                val average = ((original + votes.sum()).toDouble() / (votes.size + 1))
                val consensus = voteGrades[kotlin.math.round(average).toInt().coerceIn(voteGrades.indices)]
                target.text = "Creador: " + voteGrades[original] + "  ·  Consensuado: " + consensus +
                    "  (" + (votes.size + 1) + if (votes.size == 0) " valoración)" else " valoraciones)"
            }
            .addOnFailureListener {
                // Keep the creator's grade as the provisional consensus when votes cannot be read.
            }
    }

    private fun gradeOrder(grade: String): Int {
        val normalized = grade.trim().uppercase()
        val match = Regex("^([3-9])([ABC])?([+])?$").matchEntire(normalized)
            ?: return Int.MAX_VALUE
        val number = match.groupValues[1].toInt()
        val letter = when (match.groupValues[2]) { "A" -> 0; "B" -> 2; "C" -> 4; else -> 0 }
        val plus = if (match.groupValues[3] == "+") 1 else 0
        return number * 10 + letter + plus
    }

    private fun showBlockOptions(data: JSONObject, onOpen: () -> Unit) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
            setPadding(dp(22), dp(20), dp(22), dp(16))
        }
        panel.addView(TextView(this).apply {
            text = data.optString("name", "Sin nombre")
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 2
        })
        panel.addView(TextView(this).apply {
            text = "BOULDER  ·  ${data.optString("grade", "Sin grado").uppercase()}"
            textSize = 13f
            setTextColor(accentColor)
            setPadding(0, dp(8), 0, dp(22))
        })
        val dialog = AlertDialog.Builder(this).setView(panel).create()
        val open = action("ABRIR BLOQUE  →", accentColor, backgroundColor) {
            dialog.dismiss()
            onOpen()
            openBlock(data)
            if (currentId == data.optString("id")) showBlockViewer(data)
        }
        panel.addView(open, LinearLayout.LayoutParams(-1, -2))
        val delete = action("ELIMINAR BLOQUE", panelColor, Color.rgb(255, 143, 152)) {
            dialog.dismiss()
            confirmDelete(data)
        }
        if (activeCloudGymId == null || activeCloudGymOwner) panel.addView(delete, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
        })
        panel.addView(action("CANCELAR", backgroundColor, mutedColor) {
            dialog.dismiss()
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun openBlock(data: JSONObject) {
        try {
            val filename = data.getString("photo")
            val bitmap = BitmapFactory.decodeFile(File(storage, filename).absolutePath)
                ?: error("Fotografía no disponible")
            editor.setPhoto(bitmap)
            editor.importMarks(data.optJSONArray("marks") ?: JSONArray())
            editor.readOnly = true
            currentId = data.getString("id")
            currentPhotoFile = filename
            currentName = data.optString("name")
            currentGrade = data.optString("grade")
            status.text = "Bloque terminado: $currentName · $currentGrade. Solo lectura."
        } catch (e: Exception) {
            status.text = "No se pudo abrir: ${e.message}"
        }
    }

    /** Immersive, read-only climbing view. Editing tools stay on the main screen. */
    private fun shareFinishedBlock(data: JSONObject, viewer: HoldView) {
        runCatching {
            val photoFile = File(storage, data.optString("photo"))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photoFile.absolutePath, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Fotografía no disponible" }

            // Render a dedicated export at the photo's aspect ratio, not the
            // phone screen's aspect ratio. This avoids black letterbox bands.
            val longEdge = 1600f
            val factor = min(1f, longEdge / max(bounds.outWidth, bounds.outHeight))
            val photoWidth = max(1, (bounds.outWidth * factor).toInt())
            val photoHeight = max(1, (bounds.outHeight * factor).toInt())
            val headerHeight = max(120, (photoWidth * 0.17f).toInt())
            val image = Bitmap.createBitmap(photoWidth, photoHeight + headerHeight, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(image)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                canvas.drawColor(Color.rgb(16, 20, 25))
                // Brand emblem in the header, outside the photo area.
                val emblemSize = (headerHeight * 0.72f).toInt()
                val emblemLeft = photoWidth - emblemSize - max(18, (photoWidth * 0.035f).toInt())
                val emblemTop = (headerHeight - emblemSize) / 2
                val emblem = androidx.core.content.ContextCompat.getDrawable(
                    this, R.drawable.vorkan_emblem
                )?.mutate()
                emblem?.setBounds(emblemLeft, emblemTop,
                    emblemLeft + emblemSize, emblemTop + emblemSize)
                emblem?.draw(canvas)
                val margin = max(18f, photoWidth * 0.035f)
                paint.color = accentColor
                paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                paint.textSize = max(22f, photoWidth * 0.043f)
                canvas.drawText("VORKAN CLIMB", margin, headerHeight * 0.39f, paint)
                paint.color = Color.WHITE
                paint.textSize = max(19f, photoWidth * 0.037f)
                val name = data.optString("name", "Bloque").ifBlank { "Bloque" }
                val grade = data.optString("grade", "Sin grado").ifBlank { "Sin grado" }
                val label = "$name  ·  $grade"
                val available = max(20f, emblemLeft - margin * 2)
                val shown = paint.breakText(label, true, available, null)
                canvas.drawText(label.take(shown), margin, headerHeight * 0.78f, paint)

                canvas.save()
                // HoldView.onDraw uses drawColor(), which ignores translation.
                // Clip the photo viewport so it cannot paint over the header.
                canvas.clipRect(0f, headerHeight.toFloat(),
                    photoWidth.toFloat(), (headerHeight + photoHeight).toFloat())
                canvas.translate(0f, headerHeight.toFloat())
                viewer.drawForShare(canvas, photoWidth, photoHeight)
                canvas.restore()

                val folder = File(cacheDir, "shared-blocks").apply { mkdirs() }
                folder.listFiles()?.forEach { if (it.isFile) it.delete() }
                val file = File(folder, "vorkan-bloque.jpg")
                file.outputStream().use { output ->
                    check(image.compress(CompressFormat.JPEG, 92, output))
                }
                val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TEXT, "VORKAN CLIMB · $name · $grade")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = android.content.ClipData.newRawUri("Bloque VORKAN", uri)
                }
                startActivity(Intent.createChooser(intent, "Compartir bloque"))
            } finally {
                image.recycle()
            }
        }.onFailure {
            Toast.makeText(this, "No se pudo compartir: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showBlockViewer(data: JSONObject) {
        val bitmap = BitmapFactory.decodeFile(
            File(storage, data.optString("photo")).absolutePath
        ) ?: return
        val viewer = HoldView(this).apply {
            setPhoto(bitmap)
            importMarks(data.optJSONArray("marks") ?: JSONArray())
            readOnly = true
            spotlightEnabled = true
            setBackgroundColor(backgroundColor)
        }
        val overlay = android.widget.FrameLayout(this).apply {
            setBackgroundColor(backgroundColor)
            addView(viewer, android.widget.FrameLayout.LayoutParams(-1, -1))
        }
        val gradesOnPhoto = TextView(this).apply {
            text = "Creador: " + data.optString("grade", "Sin grado").uppercase()
            textSize = 16f
            setTextColor(Color.WHITE)
            background = shape(Color.argb(210, 25, 37, 49), 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        overlay.addView(gradesOnPhoto, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
            setMargins(dp(12), dp(52), dp(64), 0)
        })
        if (activeCloudGymId != null) loadGradeConsensus(data, gradesOnPhoto)
        val menuButton = TextView(this).apply {
            text = "⋮"
            textSize = 29f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape(Color.argb(190, 25, 37, 49), 14)
            contentDescription = "Opciones del bloque"
        }
        overlay.addView(menuButton, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.RIGHT).apply {
            setMargins(0, dp(12), dp(12), 0)
        })
        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(overlay)
        dialog.window?.setLayout(-1, -1)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        menuButton.setOnClickListener {
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(18), dp(18), dp(12))
                background = shape(panelColor, 22)
            }
            val menuDialog = AlertDialog.Builder(this).setView(panel).create()
            panel.addView(TextView(this).apply {
                text = "VORKAN CLIMB"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(accentColor)
                setPadding(dp(8), 0, dp(8), dp(14))
            })
            fun addOption(label: String, callback: () -> Unit) {
                panel.addView(action(label) {
                    menuDialog.dismiss()
                    callback()
                }, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(8) })
            }
            addOption("◉   LUZ DE PRESAS") {
                viewer.spotlightEnabled = !viewer.spotlightEnabled
                viewer.invalidate()
            }
            addOption("⤢   FOTO COMPLETA") { viewer.resetView() }
            if (activeCloudGymId != null) {
                addOption("★   SUGERIR GRADO") {
                    AlertDialog.Builder(this)
                        .setTitle("Sugerir grado")
                        .setMessage("¿Has probado este bloque? Sugiere un grado solo si lo has escalado o intentado.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Sí, lo he probado") { _, _ ->
                            suggestGrade(data) {
                                loadGradeConsensus(data, gradesOnPhoto)
                            }
                        }.show()
                }
            }
            addOption("↗   COMPARTIR BLOQUE") { shareFinishedBlock(data, viewer) }
            addOption("▦   MIS BLOQUES") {
                dialog.dismiss()
                showLibrary()
            }
            menuDialog.show()
            menuDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            menuDialog.window?.setLayout(resources.displayMetrics.widthPixels - dp(40), -2)
        }
        dialog.show()
        dialog.window?.setLayout(-1, -1)
    }

    private fun confirmDelete(data: JSONObject) {
        if (activeCloudGymId != null && !activeCloudGymOwner) {
            Toast.makeText(this, "Solo el administrador puede eliminar bloques.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Eliminar bloque")
            .setMessage("¿Eliminar «${data.optString("name")}» y su fotografía? Esta acción no se puede deshacer.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Eliminar") { _, _ ->
                val id = data.optString("id")
                val gymId = activeCloudGymId
                if (gymId != null) {
                    FirebaseFirestore.getInstance().collection("gyms").document(gymId)
                        .collection("blocks").document(id).delete()
                        .addOnSuccessListener {
File(storage, "$id.json").delete()
                            File(storage, "$id.jpg").delete()
                            Toast.makeText(this, "Bloque eliminado de la nube.", Toast.LENGTH_SHORT).show()
                        }
                        .addOnFailureListener { e ->
                            Toast.makeText(this, "Error al eliminar: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                    return@setPositiveButton
                }
                val metadata = File(storage, "$id.json")
                if (!metadata.delete()) {
                    status.text = "No se pudo eliminar el bloque."
                    return@setPositiveButton
                }
                File(storage, data.optString("photo")).delete()
                if (currentId == id) {
                    currentId = null
                    currentPhotoFile = null
                    currentName = ""
                    currentGrade = ""
                    editor.setPhoto(null)
                }
                status.text = "Bloque eliminado."
                Toast.makeText(this, "Bloque eliminado", Toast.LENGTH_SHORT).show()
            }.show()
    }

}

class HoldView(context: Context) : View(context) {
    private var photo: Bitmap? = null
    private val aiWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var ai: AIHoldSegmenter? = null
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val transform = Matrix()
    private val inverse = Matrix()
    private data class Mark(val x: Float, val y: Float, val color: Int, val radius: Float, val outline: List<Pair<Float, Float>> = emptyList())
    private val marks = mutableListOf<Mark>()
    var markRadiusDp = 16f
    var spotlightEnabled = true
    var manualContourMode = false
    var readOnly = false
    private val drawingOutline = mutableListOf<Pair<Float, Float>>()
    var markColor: Int = Color.YELLOW
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var previousX = 0f
    private var previousY = 0f
    private var downAt = 0L
    private var moved = false
    private var multiTouch = false
    private var pinchStart = 0f
    private var zoomStart = 1f

    fun setPhoto(bitmap: Bitmap?) {
        detectionGeneration++
        detectedBoxes.clear()
        photo = bitmap
        marks.clear()
        drawingOutline.clear()
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        invalidate()
    }

    // The draft editor moves between the Activity and a full-screen Dialog.
    // Detaching it is temporary: shutting down its worker here permanently
    // breaks hold segmentation when the user taps a hold in full-screen.
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
    }

    fun releaseResources() {
        if (!aiWorker.isShutdown) {
            aiWorker.execute { runCatching { ai?.close() }; ai = null }
            aiWorker.shutdown()
        }
    }

    private var detectionGeneration = 0
    private val detectedBoxes = mutableListOf<HoldBoxes.Box>()

    fun detectOffline(model: File, report: (String) -> Unit) {
        if (readOnly) { report("Bloque terminado: no se puede modificar."); return }
        val bitmap = photo
        if (bitmap == null) {
            report("Primero selecciona una fotografía.")
            return
        }
        val generation = ++detectionGeneration
        aiWorker.execute {
            runCatching {
                OfflineHoldDetector(model).use { detector -> detector.detect(bitmap) }
            }.onSuccess { boxes ->
                post {
                    if (generation == detectionGeneration && photo === bitmap) {
                        detectedBoxes.clear()
                        detectedBoxes.addAll(boxes)
                        invalidate()
                        report("Detectadas ${boxes.size} presas (cajas experimentales).")
                    }
                }
            }.onFailure { error ->
                post { if (generation == detectionGeneration) report("Error ONNX: ${error.message}") }
            }
        }
    }

    fun drawForShare(canvas: Canvas, outputWidth: Int, outputHeight: Int) {
        val bitmap = photo ?: return
        val savedWidth = width
        val savedHeight = height
        // Reuse the exact same contours and spotlight renderer, but with a
        // photo-sized viewport. The original view and its zoom stay untouched.
        val export = HoldView(context)
        try {
            export.setPhoto(bitmap)
            export.importMarks(exportMarks())
            export.readOnly = true
            export.spotlightEnabled = spotlightEnabled
            export.layout(0, 0, outputWidth, outputHeight)
            export.draw(canvas)
        } finally {
            export.releaseResources()
        }
    }

    fun photoIdentity(): Bitmap? = photo

    fun hasPhoto() = photo != null

    fun writePhoto(output: java.io.OutputStream) {
        check(checkNotNull(photo).compress(CompressFormat.JPEG, 88, output)) {
            "No se pudo codificar la fotografía"
        }
    }

    fun exportMarks(): JSONArray = JSONArray().apply {
        marks.forEach { mark ->
            put(JSONObject().put("x", mark.x.toDouble()).put("y", mark.y.toDouble())
                .put("color", mark.color).put("radius", mark.radius.toDouble()).apply {
                    if (mark.outline.isNotEmpty()) put("outline", JSONArray().apply {
                        mark.outline.forEach { (x, y) -> put(JSONArray().put(x.toDouble()).put(y.toDouble())) }
                    })
                })
        }
    }

    fun importMarks(data: JSONArray) {
        marks.clear()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            marks.add(Mark(item.optDouble("x").toFloat(), item.optDouble("y").toFloat(),
                item.optInt("color", Color.YELLOW), item.optDouble("radius", -1.0).toFloat(),
                item.optJSONArray("outline")?.let { arr ->
                    (0 until arr.length()).mapNotNull { j -> arr.optJSONArray(j)?.let { p ->
                        if (p.length() == 2) Pair(p.optDouble(0).toFloat(), p.optDouble(1).toFloat()) else null
                    } }
                } ?: emptyList()))
        }
        invalidate()
    }

    fun clearMarks() { if (!readOnly) { marks.clear(); invalidate() } }

    fun undoLastMark() { if (!readOnly && marks.isNotEmpty()) { marks.removeAt(marks.lastIndex); invalidate() } }

    fun zoomIn() {
        zoom = (zoom * 1.6f).coerceAtMost(12f)
        invalidate()
    }

    fun resetView() {
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(31, 42, 53))
        val bitmap = photo ?: return
        // Mostrar la fotografía completa sin recortes, conservando su proporción.
        val fit = min(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        transform.reset()
        transform.postScale(fit * zoom, fit * zoom)
        transform.postTranslate(
            (width - bitmap.width * fit * zoom) / 2 + offsetX,
            (height - bitmap.height * fit * zoom) / 2 + offsetY
        )
        brush.style = Paint.Style.FILL
        brush.color = Color.WHITE
        canvas.drawBitmap(bitmap, transform, brush)
        if (detectedBoxes.isNotEmpty()) {
            brush.style = Paint.Style.STROKE
            // Subtle detector overlay: thin, translucent lines leave holds visible.
            brush.strokeWidth = 0.8f * resources.displayMetrics.density
            brush.color = Color.argb(85, 0, 220, 225)
            for (box in detectedBoxes) {
                val corners = floatArrayOf(
                    box.left * bitmap.width, box.top * bitmap.height,
                    box.right * bitmap.width, box.bottom * bitmap.height
                )
                transform.mapPoints(corners)
                canvas.drawRect(corners[0], corners[1], corners[2], corners[3], brush)
            }
            brush.style = Paint.Style.FILL
        }
        if (spotlightEnabled && marks.isNotEmpty()) {
            // Dim the wall while keeping selected hold areas at their original brightness.
            val mask = Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
                marks.forEach { mark ->
                    val point = floatArrayOf(mark.x * bitmap.width, mark.y * bitmap.height)
                    transform.mapPoints(point)
                    if (mark.outline.size >= 3) addPath(outlinePath(mark.outline, bitmap))
                    else {
                        val radius = if (mark.radius > 0f) mark.radius * fit * zoom else 20f
                        addCircle(point[0], point[1], radius + 5f * resources.displayMetrics.density, Path.Direction.CW)
                    }
                }
            }
            brush.style = Paint.Style.FILL
            brush.color = Color.argb(165, 5, 11, 20)
            canvas.drawPath(mask, brush)
        }
        marks.forEach { mark ->
            val point = floatArrayOf(mark.x * bitmap.width, mark.y * bitmap.height)
            transform.mapPoints(point)
            brush.style = Paint.Style.STROKE
            // Selected holds remain distinguishable without hiding the hold surface.
            brush.strokeWidth = 0.75f * resources.displayMetrics.density
            brush.color = Color.argb(175, Color.red(mark.color), Color.green(mark.color), Color.blue(mark.color))
            if (mark.outline.size >= 3) canvas.drawPath(outlinePath(mark.outline, bitmap), brush)
            else {
                val radius = if (mark.radius > 0f) mark.radius * fit * zoom else 20f
                canvas.drawCircle(point[0], point[1], radius, brush)
            }
        }
        if (drawingOutline.size >= 2) {
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 3f * resources.displayMetrics.density
            brush.color = markColor
            canvas.drawPath(outlinePath(drawingOutline, bitmap), brush)
        }
        brush.style = Paint.Style.FILL
    }

    private fun addOutlinePoint(event: MotionEvent, bitmap: Bitmap) {
        if (!transform.invert(inverse)) return
        val point = floatArrayOf(event.x, event.y)
        inverse.mapPoints(point)
        if (point[0] !in 0f..bitmap.width.toFloat() || point[1] !in 0f..bitmap.height.toFloat()) return
        val x = (point[0] / bitmap.width).coerceIn(0f, 1f)
        val y = (point[1] / bitmap.height).coerceIn(0f, 1f)
        val previous = drawingOutline.lastOrNull()
        if (previous == null || hypot((previous.first - x) * bitmap.width,
                (previous.second - y) * bitmap.height) >=
                3f * resources.displayMetrics.density / (min(width.toFloat() / bitmap.width,
                    height.toFloat() / bitmap.height) * zoom)) {
            drawingOutline.add(Pair(x, y))
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return try {
            handlePhotoTouch(event)
        } catch (error: Exception) {
            android.util.Log.e("VorkanHoldView", "Touch failed", error)
            android.widget.Toast.makeText(context,
                "Error al marcar la presa. Inténtalo de nuevo.",
                android.widget.Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun handlePhotoTouch(event: MotionEvent): Boolean {
        val bitmap = photo ?: return true
        if (manualContourMode && !readOnly) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drawingOutline.clear()
                    addOutlinePoint(event, bitmap)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1) addOutlinePoint(event, bitmap)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    addOutlinePoint(event, bitmap)
                    if (drawingOutline.size >= 6) {
                        val outline = drawingOutline.toList()
                        val x = outline.map { it.first }.average().toFloat()
                        val y = outline.map { it.second }.average().toFloat()
                        marks.add(Mark(x, y, markColor, -1f, outline))
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                    drawingOutline.clear()
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    drawingOutline.clear()
                    invalidate()
                    return true
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                previousX = event.x
                previousY = event.y
                downAt = System.currentTimeMillis()
                moved = false
                multiTouch = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                moved = true
                if (event.pointerCount >= 2) {
                    pinchStart = distance(event)
                    zoomStart = zoom
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    if (pinchStart > 0f) zoom = (zoomStart * distance(event) / pinchStart).coerceIn(1f, 12f)
                    multiTouch = true
                } else if (!multiTouch) {
                    val deltaX = event.x - previousX
                    val deltaY = event.y - previousY
                    if (hypot(deltaX, deltaY) > 12f) {
                        moved = true
                        offsetX += deltaX
                        offsetY += deltaY
                        previousX = event.x
                        previousY = event.y
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> { multiTouch = true; return true }
            MotionEvent.ACTION_UP -> {
                if (!readOnly && !multiTouch && !moved && System.currentTimeMillis() - downAt < 1200) {
                    if (transform.invert(inverse)) {
                        val point = floatArrayOf(event.x, event.y)
                        inverse.mapPoints(point)
                        if (point[0] in 0f..bitmap.width.toFloat() && point[1] in 0f..bitmap.height.toFloat()) {
                            val radiusOnPhoto = markRadiusDp * resources.displayMetrics.density / (min(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height) * zoom)
                            val nx = point[0] / bitmap.width
                            val ny = point[1] / bitmap.height
                            val selectedColor = markColor
                            // Detected holds are directly selectable, without requiring MagicTouch.
                            // Choose the smallest box containing the tap to avoid selecting
                            // a neighboring hold when detector boxes overlap.
                            val selectedBox = detectedBoxes
                                .filter { nx >= it.left && nx <= it.right &&
                                    ny >= it.top && ny <= it.bottom }
                                .minByOrNull { (it.right - it.left) * (it.bottom - it.top) }
                            // A previously marked contour can also be deselected
                            // without requiring a matching detector box.
                            val touchedMark = marks.indexOfLast { mark ->
                                if (mark.outline.size >= 3) {
                                    var inside = false
                                    val pts = mark.outline
                                    var j = pts.lastIndex
                                    for (i in pts.indices) {
                                        val a = pts[i]
                                        val b = pts[j]
                                        if ((a.second > ny) != (b.second > ny) &&
                                            nx < (b.first - a.first) * (ny - a.second) /
                                                (b.second - a.second) + a.first) inside = !inside
                                        j = i
                                    }
                                    inside
                                } else {
                                    hypot(nx - mark.x, ny - mark.y) < 0.016f
                                }
                            }
                            if (touchedMark >= 0) {
                                marks.removeAt(touchedMark)
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                invalidate()
                                return true
                            }
                            if (selectedBox != null) {
                                // Tap a selected detected hold again to remove it,
                                // regardless of its current start/hold/finish color.
                                val existing = marks.indexOfFirst { mark ->
                                    mark.x >= selectedBox.left && mark.x <= selectedBox.right &&
                                    mark.y >= selectedBox.top && mark.y <= selectedBox.bottom
                                }
                                if (existing >= 0) {
                                    marks.removeAt(existing)
                                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    invalidate()
                                    return true
                                }
                                val outline = listOf(
                                    Pair(selectedBox.left, selectedBox.top),
                                    Pair(selectedBox.right, selectedBox.top),
                                    Pair(selectedBox.right, selectedBox.bottom),
                                    Pair(selectedBox.left, selectedBox.bottom)
                                )
                                val provisional = Mark(selectedBox.centerX, selectedBox.centerY,
                                    selectedColor, radiusOnPhoto, outline)
                                marks.add(provisional)
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                invalidate()
                                // Refine only this selected hold in the background. The
                                // rectangle remains usable if segmentation fails.
                                aiWorker.execute {
                                    val cropFraction = (maxOf(
                                        selectedBox.right - selectedBox.left,
                                        selectedBox.bottom - selectedBox.top
                                    ) * 3f).coerceIn(0.10f, 0.36f)
                                    // Reject outlines that wander outside the detected hold.
                                    // Try the hold centre first, then the actual touch if needed.
                                    fun validContour(points: List<Pair<Float, Float>>): Boolean {
                                        if (points.size < 4) return false
                                        val marginX = (selectedBox.right - selectedBox.left) * 0.35f
                                        val marginY = (selectedBox.bottom - selectedBox.top) * 0.35f
                                        if (!points.all { (x, y) ->
                                                x in (selectedBox.left - marginX)..(selectedBox.right + marginX) &&
                                                    y in (selectedBox.top - marginY)..(selectedBox.bottom + marginY)
                                            }) return false
                                        val xs = points.map { it.first }
                                        val ys = points.map { it.second }
                                        val contourW = xs.maxOrNull()!! - xs.minOrNull()!!
                                        val contourH = ys.maxOrNull()!! - ys.minOrNull()!!
                                        // Tiny fragments should not replace a usable rectangle.
                                        return contourW >= (selectedBox.right - selectedBox.left) * 0.18f &&
                                            contourH >= (selectedBox.bottom - selectedBox.top) * 0.18f
                                    }
                                    val centered = runCatching {
                                        if (ai == null) ai = AIHoldSegmenter(context.applicationContext)
                                        ai!!.select(bitmap, selectedBox.centerX, selectedBox.centerY, cropFraction)
                                    }.getOrNull().orEmpty()
                                    val refined = if (validContour(centered)) centered else {
                                        runCatching {
                                            ai!!.select(bitmap, nx, ny, cropFraction)
                                        }.getOrNull().orEmpty()
                                    }
                                    if (validContour(refined)) {
                                        post {
                                            if (photo === bitmap) {
                                                val index = marks.indexOfFirst { it === provisional }
                                                if (index >= 0) {
                                                    marks[index] = provisional.copy(outline = refined)
                                                    invalidate()
                                                }
                                            }
                                        }
                                    }
                                }
                                return true
                            }
                            aiWorker.execute {
                                val result = runCatching {
                                    if (ai == null) ai = AIHoldSegmenter(context.applicationContext)
                                    ai!!.select(bitmap, nx, ny)
                                }
                                post {
                                    if (photo !== bitmap) return@post
                                    val outline = result.getOrNull().orEmpty()
                                    if (outline.isNotEmpty()) {
                                        marks.add(Mark(nx, ny, selectedColor, radiusOnPhoto, outline))
                                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                        invalidate()
                                    } else {
                                        android.widget.Toast.makeText(context,
                                            if (result.isFailure) "Error al procesar la imagen: " +
                                                (result.exceptionOrNull()?.message ?: "desconocido")
                                            else "No se ha obtenido un contorno fiable. Prueba otro punto.",
                                            android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun outlinePath(outline: List<Pair<Float, Float>>, bitmap: Bitmap): Path = Path().apply {
        outline.forEachIndexed { i, (x, y) ->
            val p = floatArrayOf(x * bitmap.width, y * bitmap.height)
            transform.mapPoints(p)
            if (i == 0) moveTo(p[0], p[1]) else lineTo(p[0], p[1])
        }
        close()
    }

    // Offline color-connected segmentation. Conservative by design: reject uncertain regions.
    private fun detectHold(bitmap: Bitmap, x: Float, y: Float, hintRadius: Float): List<Pair<Float, Float>> {
        val scale = min(1f, 480f / max(bitmap.width, bitmap.height))
        val w = max(1, (bitmap.width * scale).toInt())
        val h = max(1, (bitmap.height * scale).toInt())
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        try {
            val sx = (x * w / bitmap.width).toInt().coerceIn(0, w - 1)
            val sy = (y * h / bitmap.height).toInt().coerceIn(0, h - 1)
            val pixels = IntArray(w * h)
            small.getPixels(pixels, 0, w, 0, 0, w, h)
            val seed = pixels[sy * w + sx]
            val visited = BooleanArray(w * h)
            val queue = IntArray(w * h)
            val selected = ArrayList<Int>()
            val center = sy * w + sx
            queue[0] = center
            visited[center] = true
            var head = 0
            var tail = 1
            val maxRadius = max(12f, hintRadius * scale * 3.2f).coerceAtMost(min(w, h) * .32f)
            val limit = min((w * h * .09f).toInt(), (PI * maxRadius * maxRadius).toInt())
            fun difference(a: Int, b: Int): Int {
                val dr = Color.red(a) - Color.red(b)
                val dg = Color.green(a) - Color.green(b)
                val db = Color.blue(a) - Color.blue(b)
                return dr * dr + dg * dg + db * db
            }
            val threshold = 58 * 58
            while (head < tail && selected.size <= limit) {
                val index = queue[head++]
                selected.add(index)
                val px = index % w
                val py = index / w
                val neighbors = intArrayOf(index - 1, index + 1, index - w, index + w)
                neighbors.forEachIndexed { direction, next ->
                    if ((direction == 0 && px == 0) || (direction == 1 && px == w - 1) ||
                        (direction == 2 && py == 0) || (direction == 3 && py == h - 1) ||
                        visited[next]) return@forEachIndexed
                    visited[next] = true
                    val nx = next % w - sx
                    val ny = next / w - sy
                    if (nx * nx + ny * ny > maxRadius * maxRadius) return@forEachIndexed
                    if (difference(pixels[next], seed) <= threshold &&
                        difference(pixels[next], pixels[index]) <= 38 * 38) {
                        queue[tail++] = next
                    }
                }
            }
            if (selected.size < 12 || selected.size > limit || head < tail) return emptyList()
            val minX = selected.minOf { it % w }
            val maxX = selected.maxOf { it % w }
            val minY = selected.minOf { it / w }
            val maxY = selected.maxOf { it / w }
            val boxArea = (maxX - minX + 1) * (maxY - minY + 1)
            if (boxArea < 16 || selected.size.toFloat() / boxArea < .28f ||
                max(maxX - minX, maxY - minY) > maxRadius * 1.8f) return emptyList()
            val bins = 48
            val radial = FloatArray(bins) { -1f }
            selected.forEach { index ->
                val dx = index % w - sx
                val dy = index / w - sy
                val angle = atan2(dy.toDouble(), dx.toDouble())
                val bin = (((angle + PI) / (2 * PI) * bins).toInt()).coerceIn(0, bins - 1)
                val distance = hypot(dx.toFloat(), dy.toFloat())
                radial[bin] = max(radial[bin], distance)
            }
            if (radial.count { it > 0f } < bins * .85f) return emptyList()
            val positive = radial.filter { it > 0f }
            if (positive.maxOrNull()!! > positive.sorted()[positive.size / 2] * 2.6f) return emptyList()
            return (0 until bins).mapNotNull { i ->
                if (radial[i] <= 0f) null else {
                    val angle = -PI + (i + .5) * 2 * PI / bins
                    val r = radial[i] + 1.5f
                    Pair(((sx + cos(angle) * r) / w).toFloat().coerceIn(0f, 1f),
                        ((sy + sin(angle) * r) / h).toFloat().coerceIn(0f, 1f))
                }
            }
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    private fun distance(event: MotionEvent): Float =
        hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
}

