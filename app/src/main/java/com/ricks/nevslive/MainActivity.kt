package com.ricks.nevslive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : androidx.activity.ComponentActivity() {
    companion object {
        const val SERVER = "https://whatching-server.onrender.com"
        const val VERSION = "1.0.0"
        const val REQ_PERM = 10
        const val REQ_SCREEN = 11
        const val REQ_GALLERY = 12
        const val REQ_VIDEO = 13
        const val REQ_PHOTO = 14
    }

    private val prefs by lazy { getSharedPreferences("nevs_live", MODE_PRIVATE) }
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).build()
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newCachedThreadPool()

    private lateinit var content: FrameLayout
    private var tab = "LIVE"
    private var mode = "Camera" // Screen | Camera | Galeri
    private var previewView: PreviewView? = null
    private var textureView: TextureView? = null
    private var mediaPlayer: MediaPlayer? = null
    private var galleryUri: Uri? = null
    private var camera: Camera? = null
    private var facingBack = false
    private var flashOn = false
    private var quality = "720p"
    private var accountName = "Erick Noel"
    private var platforms: JSONObject? = null

    private var liveId: Long = 0
    private var ws: WebSocket? = null
    @Volatile private var streaming = false
    private var seq = 0L
    private var liveStartedAt = 0L
    private var timerText: TextView? = null

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile private var screenBitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        accountName = prefs.getString("name", "Erick Noel") ?: "Erick Noel"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#111111"))
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bottomNav())
        setContentView(root)
        ensurePermissions()
        showTab("LIVE")
        if (prefs.getString("token", null).isNullOrEmpty()) loginDialog()
        else refreshStatus()
    }

    override fun onDestroy() {
        stopStreaming(sendStop = false)
        releaseScreen(); releasePlayer()
        super.onDestroy()
    }

    // ---------- ti zouti UI ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun tv(text: String, size: Float = 16f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
    private fun btn(text: String, bgColor: String, fg: Int = Color.WHITE) = Button(this).apply {
        this.text = text; setTextColor(fg); isAllCaps = false; textSize = 16f
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(bgColor)); cornerRadius = dp(28).toFloat()
        }
        setPadding(dp(18), dp(10), dp(18), dp(10))
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun bottomNav(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK)
            setPadding(dp(8), dp(10), dp(8), dp(14))
        }
        for (name in listOf("CONNECT", "LIVE", "VIDEO", "PHOTO")) {
            val b = tv(name, 14f, if (name == tab) Color.WHITE else Color.GRAY, name == tab).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { showTab(name) }
            }
            bar.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return bar
    }

    private fun refreshNav() {
        val root = content.parent as LinearLayout
        root.removeViewAt(1); root.addView(bottomNav(), 1)
    }

    private fun showTab(name: String) {
        tab = name; refreshNav(); content.removeAllViews()
        when (name) {
            "CONNECT" -> content.addView(connectPage())
            "VIDEO" -> content.addView(pickerPage(video = true))
            "PHOTO" -> content.addView(pickerPage(video = false))
            else -> content.addView(livePage())
        }
    }

    private fun topBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
        }
        bar.addView(tv("•••", 22f).apply { setOnClickListener { menuDialog() } })
        bar.addView(tv("  ⓘ", 20f).apply {
            setOnClickListener {
                toast("NEVS LIVE: konekte platfòm yo nan CONNECT, chwazi Camera/Screen/Galeri, Ready, Go Live.")
            }
        })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo); setOnClickListener { menuDialog() }
        }
        bar.addView(logo, LinearLayout.LayoutParams(dp(42), dp(42)))
        val initial = tv(accountName.take(1).uppercase(), 18f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.parseColor("#1E88E5"))
            }
            setOnClickListener { accountDialog() }
        }
        val lp = LinearLayout.LayoutParams(dp(42), dp(42)); lp.leftMargin = dp(10)
        bar.addView(initial, lp)
        return bar
    }

    // ---------- paj LIVE ----------
    private fun livePage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#111111"))
        }
        page.addView(topBar())
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(8), dp(18), dp(18))
        }
        // Preview 16:9
        val frame = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#0A1628")); cornerRadius = dp(14).toFloat()
                setStroke(dp(2), Color.parseColor("#888888"))
            }
        }
        val w = resources.displayMetrics.widthPixels - dp(90)
        val h = w * 9 / 16
        when (mode) {
            "Camera" -> {
                previewView = PreviewView(this).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
                frame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
                bindCamera()
            }
            "Galeri" -> {
                textureView = TextureView(this)
                frame.addView(textureView, FrameLayout.LayoutParams(-1, -1))
                if (galleryUri != null) playGallery() else
                    frame.addView(tv("🎬 Chwazi yon videyo nan galri a", 16f).apply {
                        gravity = Gravity.CENTER
                        setOnClickListener { pickGallery() }
                    }, FrameLayout.LayoutParams(-1, -1))
            }
            else -> {
                val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                frame.addView(img, FrameLayout.LayoutParams(-1, -1))
                frame.addView(tv(if (projection == null) "📱 Peze Ready pou pataje ekran an" else "📱 Ekran an ap pataje", 15f).apply {
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
                // rafrechi imaj ekran an
                val r = object : Runnable {
                    override fun run() {
                        screenBitmap?.let { img.setImageBitmap(it) }
                        if (tab == "LIVE" && mode == "Screen") main.postDelayed(this, 500)
                    }
                }; main.post(r)
            }
        }
        frame.addView(tv("16:9", 22f, Color.WHITE, true).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(-1, -1).apply { gravity = Gravity.CENTER })
        val gear = tv("⚙", 20f, Color.BLACK, true).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#E8F542")); cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { qualityDialog() }
        }
        frame.addView(gear, FrameLayout.LayoutParams(dp(38), dp(38)).apply {
            gravity = Gravity.TOP or Gravity.END; setMargins(0, dp(8), dp(8), 0)
        })
        if (streaming) {
            timerText = tv("🔴 LIVE 00:00", 15f, Color.RED, true)
            frame.addView(timerText, FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.START; setMargins(dp(10), dp(10), 0, 0)
            })
            tickTimer()
        }
        col.addView(frame, LinearLayout.LayoutParams(w, h))
        col.addView(tv("Video aspect ratio: 16:9", 14f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0)
        })
        col.addView(tv("Capture orientation: Landscape", 14f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
        })
        // Screensaver toggle (kenbe ekran reveye)
        val ss = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        ss.addView(tv("Screensaver  ", 16f))
        ss.addView(Switch(this).apply {
            isChecked = prefs.getBoolean("screensaver", false)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("screensaver", on).apply()
                toast(if (on) "Ekran an ap rete reveye pandan live la." else "Screensaver koupe.")
            }
        })
        col.addView(ss)
        if (mode == "Camera") {
            val tools = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            }
            tools.addView(btn("🔄 Chanje kamera", "#2A2A2A").apply {
                setOnClickListener { facingBack = !facingBack; bindCamera() }
            })
            tools.addView(btn(if (flashOn) "🔦 Flach: ON" else "🔦 Flach", "#2A2A2A").apply {
                setOnClickListener {
                    flashOn = !flashOn
                    camera?.cameraControl?.enableTorch(flashOn)
                    text = if (flashOn) "🔦 Flach: ON" else "🔦 Flach"
                }
            })
            col.addView(tools)
            val zoom = SeekBar(this).apply {
                max = 100; progress = 0
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                        camera?.cameraControl?.setLinearZoom(p / 100f)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            col.addView(tv("Zoom", 13f, Color.LTGRAY))
            col.addView(zoom, LinearLayout.LayoutParams(w, -2))
        }
        if (mode == "Galeri") {
            col.addView(btn("🎬 Chwazi videyo galri a", "#2A2A2A").apply {
                setOnClickListener { pickGallery() }
            })
        }
        // Mòd Screen / Camera / Galeri
        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#2A2A2A")); cornerRadius = dp(28).toFloat()
            }
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        for (m in listOf("Screen", "Camera", "Galeri")) {
            val sel = m == mode
            val b = tv(m, 16f, if (sel) Color.BLACK else Color.LTGRAY, sel).apply {
                gravity = Gravity.CENTER; setPadding(dp(20), dp(9), dp(20), dp(9))
                if (sel) background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.WHITE); cornerRadius = dp(24).toFloat()
                }
                setOnClickListener {
                    if (streaming) { toast("Kanpe live la anvan w chanje mòd."); return@setOnClickListener }
                    mode = m; showTab("LIVE")
                }
            }
            modes.addView(b)
        }
        val mlp = LinearLayout.LayoutParams(-2, -2); mlp.topMargin = dp(16)
        col.addView(modes, mlp)
        val ready = btn(
            if (streaming) "⏹ Kanpe live la" else "Ready",
            if (streaming) "#D32F2F" else "#FFFFFF",
            if (streaming) Color.WHITE else Color.BLACK
        ).apply {
            textSize = 20f
            setOnClickListener { if (streaming) confirmStop() else readyFlow() }
        }
        val rlp = LinearLayout.LayoutParams(dp(280), dp(62)); rlp.topMargin = dp(18)
        col.addView(ready, rlp)
        scroll.addView(col)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    private fun tickTimer() {
        val r = object : Runnable {
            override fun run() {
                if (!streaming) return
                val s = (System.currentTimeMillis() - liveStartedAt) / 1000
                timerText?.text = "🔴 LIVE %02d:%02d".format(s / 60, s % 60)
                main.postDelayed(this, 1000)
            }
        }; main.post(r)
    }

    private fun readyFlow() {
        if (prefs.getString("token", null).isNullOrEmpty()) { loginDialog(); return }
        when (mode) {
            "Screen" -> if (projection == null) requestScreen() else goLiveSheet()
            "Galeri" -> if (galleryUri == null) pickGallery() else goLiveSheet()
            else -> goLiveSheet()
        }
    }

    private fun goLiveSheet() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(10))
            setBackgroundColor(Color.parseColor("#1C1C1C"))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#2A2A2A")); cornerRadius = dp(16).toFloat()
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val fb = platforms?.optJSONObject("facebook")
        val yt = platforms?.optJSONObject("youtube")
        val name = fb?.optString("accountName")?.ifEmpty { null }
            ?: yt?.optString("accountName")?.ifEmpty { null } ?: accountName
        card.addView(tv(name, 19f, Color.WHITE, true))
        card.addView(tv("Live streaming of $name", 15f, Color.LTGRAY))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        row.addView(tv("$quality ▸", 16f, Color.WHITE, true).apply {
            setOnClickListener { qualityDialog() }
        })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(btn("My channels", "#444444").apply {
            setOnClickListener { showTab("CONNECT") }
        })
        card.addView(row)
        val states = mutableListOf<String>()
        if (fb?.optBoolean("connected") == true) states.add("📘 Facebook konekte")
        if (yt?.optBoolean("connected") == true) states.add("▶️ YouTube konekte")
        if (!prefs.getString("custom_url", "").isNullOrEmpty()) states.add("🔗 Custom RTMP pare")
        card.addView(tv(
            if (states.isEmpty()) "Live la ap ale sou NEVIATALK. Konekte Facebook/YouTube nan CONNECT pou l ale la tou."
            else states.joinToString("  •  ") + " — live la ap ale la otomatikman.",
            13f, Color.parseColor("#E8F542")
        ).apply { setPadding(0, dp(10), 0, 0) })
        col.addView(card)
        val titleInput = EditText(this).apply {
            hint = "Tit live la"; setText(prefs.getString("title", "NEVS LIVE"))
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        col.addView(titleInput)
        val dlg = AlertDialog.Builder(this).setView(col).create()
        val go = btn("Go Live", "#E8F542", Color.BLACK).apply {
            textSize = 20f
            setOnClickListener {
                prefs.edit().putString("title", titleInput.text.toString()).apply()
                dlg.dismiss(); startLive(titleInput.text.toString().ifBlank { "NEVS LIVE" })
            }
        }
        val glp = LinearLayout.LayoutParams(dp(280), dp(60)); glp.topMargin = dp(18)
        glp.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(go, glp)
        col.addView(tv("Cancel", 16f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(8))
            setOnClickListener { dlg.dismiss() }
        })
        dlg.show()
    }

    // ---------- paj CONNECT ----------
    private data class Plat(val name: String, val icon: String, val color: String, val key: String)
    private fun connectPage(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(topBar())
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(6), dp(18), dp(18))
        }
        col.addView(tv("Add platforms", 28f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
        col.addView(tv("Broadcast through NEVS LIVE by connecting a platform.", 15f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(16))
        })
        val plats = listOf(
            Plat("Facebook", "f", "#1877F2", "facebook"),
            Plat("YouTube", "▶", "#FF0000", "youtube"),
            Plat("Twitch", "🟪", "#9146FF", "twitch"),
            Plat("KICK", "KICK", "#53FC18", "kick"),
            Plat("Instagram", "📷", "#E1306C", "instagram"),
            Plat("SOOP", "∞", "#2B5CFF", "soop"),
            Plat("BAND", "b", "#00C73C", "band"),
            Plat("NAVER Shopping", "LIVE", "#FF3B30", "naver"),
            Plat("CHZZK", "Z", "#00FFA3", "chzzk"),
            Plat("NAVER Cloud Platform", "▦", "#03C75A", "ncloud"),
            Plat("Custom RTMP", "＋", "#555555", "custom")
        )
        var i = 0
        while (i < plats.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0..2) {
                if (i + j >= plats.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)); continue }
                val p = plats[i + j]
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.parseColor("#242424")); cornerRadius = dp(16).toFloat()
                    }
                    setPadding(dp(6), dp(16), dp(6), dp(14))
                    setOnClickListener { platformTap(p) }
                }
                val ic = tv(p.icon, if (p.icon.length > 2) 15f else 26f, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(Color.parseColor(p.color))
                    }
                }
                cell.addView(ic, LinearLayout.LayoutParams(dp(56), dp(56)))
                val st = when (p.key) {
                    "facebook", "youtube" -> {
                        val o = platforms?.optJSONObject(p.key)
                        when {
                            o?.optBoolean("connected") == true -> "Connected"
                            o != null && !o.optBoolean("configured") -> "Poko konfigire"
                            else -> p.name
                        }
                    }
                    "custom" -> if (prefs.getString("custom_url", "").isNullOrEmpty()) p.name else "Connected"
                    else -> p.name
                }
                cell.addView(tv(st, 14f,
                    if (st == "Connected") Color.parseColor("#E8F542") else Color.WHITE).apply {
                    gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0)
                })
                if (st == "Connected" && p.key in listOf("facebook", "youtube", "custom"))
                    cell.addView(tv(p.name, 11f, Color.GRAY).apply { gravity = Gravity.CENTER })
                val lp = LinearLayout.LayoutParams(0, -2, 1f)
                lp.setMargins(dp(5), dp(5), dp(5), dp(5))
                row.addView(cell, lp)
            }
            col.addView(row); i += 3
        }
        col.addView(tv("↩", 30f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0)
            setOnClickListener { showTab("LIVE") }
        })
        scroll.addView(col)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (platforms == null) refreshStatus { if (tab == "CONNECT") showTab("CONNECT") }
        return page
    }

    private fun platformTap(p: Plat) {
        when (p.key) {
            "facebook", "youtube" -> {
                val o = platforms?.optJSONObject(p.key)
                if (o?.optBoolean("connected") == true) {
                    AlertDialog.Builder(this)
                        .setTitle(p.name + " konekte ✅")
                        .setMessage((o.optString("accountName").ifEmpty { accountName }) +
                            "\nDepi w monte live, li ap ale live sou kont sa a otomatikman.")
                        .setPositiveButton("OK", null)
                        .setNegativeButton("Dekonekte") { _, _ ->
                            api("POST", "/platforms/${p.key}/disconnect", JSONObject()) {
                                platforms = it?.optJSONObject("platforms"); showTab("CONNECT")
                            }
                        }.show()
                } else if (o != null && !o.optBoolean("configured")) {
                    toast("Koneksyon ${p.name} la poko konfigire sou sèvè a. Pale ak Muse pou konfigirasyon an.")
                } else {
                    api("POST", "/platforms/${p.key}/connect", JSONObject()) { j ->
                        val url = j?.optString("authUrl")
                        if (!url.isNullOrEmpty()) {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            toast("Konekte kont ${p.name} ou a, apre retounen nan app la.")
                        } else toast(j?.optString("error") ?: "Koneksyon an pa mache.")
                    }
                }
            }
            "custom" -> customRtmpDialog()
            else -> toast("${p.name} ap vini byento. Facebook, YouTube ak Custom RTMP mache kounye a.")
        }
    }

    private fun customRtmpDialog() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0)
        }
        fun field(hint: String, pref: String, password: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(prefs.getString(pref, ""))
            if (password) inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            tag = pref; col.addView(this)
        }
        val fbKey = field("Kle difizyon Facebook (si w vle)", "fb_key", true)
        val ytKey = field("Kle difizyon YouTube (si w vle)", "yt_key", true)
        val url = field("Custom RTMP URL (rtmp://…)", "custom_url")
        val key = field("Custom RTMP kle", "custom_key", true)
        col.addView(tv("Kle yo rete sou telefòn nan sèlman, yo voye bay sèvè a sèlman lè live la demare. Pa pataje yo ak pèsonn.", 12f, Color.GRAY))
        AlertDialog.Builder(this).setTitle("Custom RTMP / kle difizyon")
            .setView(col)
            .setPositiveButton("Sove") { _, _ ->
                prefs.edit()
                    .putString("fb_key", fbKey.text.toString().trim())
                    .putString("yt_key", ytKey.text.toString().trim())
                    .putString("custom_url", url.text.toString().trim())
                    .putString("custom_key", key.text.toString().trim()).apply()
                toast("Sove ✅"); showTab("CONNECT")
            }
            .setNegativeButton("Anile", null).show()
    }

    // ---------- paj VIDEO / PHOTO ----------
    private fun pickerPage(video: Boolean): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(topBar())
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        col.addView(tv(if (video) "VIDEO" else "PHOTO", 26f, Color.WHITE, true))
        col.addView(tv(
            if (video) "Chwazi yon videyo nan galri a pou w fè live avè l (mòd Galeri)."
            else "Chwazi yon foto. Pou live, ale nan LIVE epi chwazi Camera, Screen oswa Galeri.",
            15f, Color.LTGRAY).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(18)) })
        col.addView(btn(if (video) "🎬 Chwazi videyo" else "🖼 Chwazi foto", "#E8F542", Color.BLACK).apply {
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = if (video) "video/*" else "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                startActivityForResult(i, if (video) REQ_VIDEO else REQ_PHOTO)
            }
        })
        page.addView(col, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    // ---------- kamera / ekran / galri ----------
    private fun ensurePermissions() {
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), REQ_PERM)
    }

    private fun bindCamera() {
        val pv = previewView ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                val selector = if (facingBack) CameraSelector.DEFAULT_BACK_CAMERA
                    else CameraSelector.DEFAULT_FRONT_CAMERA
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview)
                camera?.cameraControl?.enableTorch(flashOn)
            } catch (e: Exception) { toast("Kamera a pa disponib: ${e.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun pickGallery() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(i, REQ_GALLERY)
    }

    private fun playGallery() {
        val tvv = textureView ?: return
        val uri = galleryUri ?: return
        val start = {
            try {
                releasePlayer()
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(this@MainActivity, uri)
                    setSurface(Surface(tvv.surfaceTexture))
                    isLooping = true
                    setOnPreparedListener { it.start() }
                    prepareAsync()
                }
            } catch (e: Exception) { toast("Videyo a pa ka jwe: ${e.message}") }
        }
        if (tvv.isAvailable) start() else tvv.surfaceTextureListener =
            object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = start()
                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            }
    }

    private fun releasePlayer() {
        try { mediaPlayer?.stop() } catch (_: Exception) {}
        mediaPlayer?.release(); mediaPlayer = null
    }

    private fun requestScreen() {
        val mgr = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_SCREEN)
    }

    private fun startScreenProjection(data: Intent) {
        try {
            ContextCompat.startForegroundService(this, Intent(this, ScreenCaptureService::class.java))
            val mgr = getSystemService(MediaProjectionManager::class.java)
            projection = mgr.getMediaProjection(Activity.RESULT_OK, data)
            val w = 854; val h = 480
            imageReader = ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 2)
            imageReader?.setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = img.planes[0]
                    val rowStride = plane.rowStride; val pixStride = plane.pixelStride
                    val bmpW = w + (rowStride - pixStride * w) / pixStride
                    val bmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(plane.buffer)
                    screenBitmap = Bitmap.createBitmap(bmp, 0, 0, w, h)
                } catch (_: Exception) {} finally { img.close() }
            }, Handler(Looper.getMainLooper()))
            virtualDisplay = projection?.createVirtualDisplay(
                "NEVS LIVE", w, h, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )
            showTab("LIVE"); goLiveSheet()
        } catch (e: Exception) { toast("Pataje ekran an pa mache: ${e.message}") }
    }

    private fun releaseScreen() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        virtualDisplay = null; projection = null; imageReader = null
        stopService(Intent(this, ScreenCaptureService::class.java))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data == null) return
        when (requestCode) {
            REQ_SCREEN -> startScreenProjection(data)
            REQ_GALLERY, REQ_VIDEO -> {
                galleryUri = data.data
                try {
                    contentResolver.takePersistableUriPermission(
                        galleryUri!!, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                mode = "Galeri"; showTab("LIVE")
                toast("Videyo a pare. Peze Ready, epi Go Live.")
            }
            REQ_PHOTO -> toast("Foto a chwazi ✅ Ale nan LIVE pou w demare.")
        }
    }

    // ---------- live streaming ----------
    private fun startLive(title: String) {
        toast("Live la ap demare…")
        val body = JSONObject()
            .put("title", title)
            .put("source", when (mode) { "Screen" -> "screen"; "Galeri" -> "file"; else -> "camera" })
        prefs.getString("fb_key", "")?.takeIf { it.isNotEmpty() }?.let { body.put("facebookKey", it) }
        prefs.getString("yt_key", "")?.takeIf { it.isNotEmpty() }?.let { body.put("youtubeKey", it) }
        prefs.getString("custom_url", "")?.takeIf { it.isNotEmpty() }?.let { body.put("customRtmpUrl", it) }
        prefs.getString("custom_key", "")?.takeIf { it.isNotEmpty() }?.let { body.put("customKey", it) }
        api("POST", "/nevs-live/start", body) { j ->
            val id = j?.optLong("liveId", 0) ?: 0
            if (id <= 0) { toast(j?.optString("error") ?: "Live la pa ka demare."); return@api }
            liveId = id; streaming = true; liveStartedAt = System.currentTimeMillis()
            connectWs(); startFrameThread(); startAudioThread()
            showTab("LIVE")
            toast("🔴 Live la ap mache sou NEVIATALK" +
                if (platforms?.optJSONObject("facebook")?.optBoolean("connected") == true ||
                    platforms?.optJSONObject("youtube")?.optBoolean("connected") == true)
                    " epi sou platfòm ki konekte yo." else ".")
        }
    }

    private fun connectWs() {
        val token = prefs.getString("token", "") ?: ""
        val req = Request.Builder().url(SERVER.replace("https://", "wss://") + "/ws?token=" + token).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (streaming) main.postDelayed({ if (streaming) connectWs() }, 3000)
            }
        })
    }

    private fun currentBitmap(): Bitmap? = try {
        when (mode) {
            "Camera" -> previewView?.bitmap
            "Galeri" -> textureView?.bitmap
            else -> screenBitmap
        }
    } catch (_: Exception) { null }

    private fun startFrameThread() {
        bg.execute {
            while (streaming) {
                try {
                    val bmp = currentBitmap()
                    if (bmp != null && ws != null) {
                        val tw = when (quality) { "480p" -> 640; "1080p" -> 1280; else -> 854 }
                        val th = tw * 9 / 16
                        // koupe sant 16:9
                        val targetRatio = 16f / 9f
                        val ratio = bmp.width.toFloat() / bmp.height
                        val cropped = if (ratio > targetRatio) {
                            val nw = (bmp.height * targetRatio).toInt()
                            Bitmap.createBitmap(bmp, (bmp.width - nw) / 2, 0, nw, bmp.height)
                        } else {
                            val nh = (bmp.width / targetRatio).toInt()
                            Bitmap.createBitmap(bmp, 0, (bmp.height - nh) / 2, bmp.width, nh)
                        }
                        val scaled = Bitmap.createScaledBitmap(cropped, tw, th, true)
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 55, out)
                        val data = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        if (data.length < 220000) {
                            seq++
                            ws?.send(JSONObject().put("kind", "live-frame").put("liveId", liveId)
                                .put("seq", seq).put("ts", System.currentTimeMillis())
                                .put("w", tw).put("h", th).put("data", data).toString())
                        }
                    }
                } catch (_: Exception) {}
                Thread.sleep(125) // ~8 imaj/segonn, sèvè a repete dènye a
            }
        }
    }

    private fun startAudioThread() {
        bg.execute {
            var rec: AudioRecord? = null
            try {
                val rate = 16000
                val minBuf = AudioRecord.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, rate))
                if (rec.state != AudioRecord.STATE_INITIALIZED) return@execute
                rec.startRecording()
                val buf = ByteArray(rate) // 500ms PCM 16k mono
                var aseq = 0L
                while (streaming) {
                    var read = 0
                    while (read < buf.size && streaming) {
                        val n = rec.read(buf, read, buf.size - read)
                        if (n <= 0) break; read += n
                    }
                    if (read > 0) {
                        aseq++
                        ws?.send(JSONObject().put("kind", "live-audio").put("liveId", liveId)
                            .put("format", "pcm").put("sampleRate", rate).put("seq", aseq)
                            .put("durationMs", 500)
                            .put("data", Base64.encodeToString(buf.copyOf(read), Base64.NO_WRAP))
                            .toString())
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                rec?.release()
            }
        }
    }

    private fun confirmStop() {
        AlertDialog.Builder(this).setTitle("Kanpe live la?")
            .setMessage("Live la ap fini sou NEVIATALK ak sou platfòm ki konekte yo.")
            .setPositiveButton("Wi, kanpe l") { _, _ -> stopStreaming(sendStop = true) }
            .setNegativeButton("Non", null).show()
    }

    private fun stopStreaming(sendStop: Boolean) {
        val was = streaming
        streaming = false
        try { ws?.close(1000, null) } catch (_: Exception) {}
        ws = null
        if (sendStop && was) api("POST", "/nevs-live/stop",
            JSONObject().put("liveId", liveId)) { toast("Live la fini ✅") }
        liveId = 0
        if (tab == "LIVE") showTab("LIVE")
    }

    // ---------- kont / login / meni ----------
    private fun loginDialog() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0)
        }
        col.addView(tv("Konekte kont NEVIATALK admin nan pou w ka fè live.", 14f, Color.GRAY))
        val phone = EditText(this).apply {
            hint = "Nimewo telefòn (+509…)"; setText(prefs.getString("phone", ""))
        }
        val email = EditText(this).apply {
            hint = "Email kont la"; setText(prefs.getString("email", ""))
        }
        col.addView(phone); col.addView(email)
        AlertDialog.Builder(this).setTitle("NEVS LIVE — Konekte")
            .setView(col).setCancelable(false)
            .setPositiveButton("Voye kòd la") { _, _ ->
                prefs.edit().putString("phone", phone.text.toString().trim())
                    .putString("email", email.text.toString().trim()).apply()
                apiNoAuth("POST", "/login", JSONObject()
                    .put("phone", phone.text.toString().trim())
                    .put("email", email.text.toString().trim())) { j ->
                    if (j?.has("error") == true) { toast(j.optString("error")); loginDialog() }
                    else codeDialog(phone.text.toString().trim())
                }
            }.show()
    }

    private fun codeDialog(phone: String) {
        val input = EditText(this).apply {
            hint = "Kòd 6 chif ki vini nan email la"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this).setTitle("Kòd konfimasyon")
            .setView(input).setCancelable(false)
            .setPositiveButton("Konekte") { _, _ ->
                apiNoAuth("POST", "/login/verify", JSONObject()
                    .put("phone", phone).put("code", input.text.toString().trim())) { j ->
                    val token = j?.optString("token")
                    if (!token.isNullOrEmpty()) {
                        val name = j.optJSONObject("me")?.optString("name")
                            ?: j.optString("name").ifEmpty { "Erick Noel" }
                        accountName = name
                        prefs.edit().putString("token", token).putString("name", name).apply()
                        toast("Byenveni, $name ✅"); refreshStatus(); showTab("LIVE")
                    } else { toast(j?.optString("error") ?: "Kòd la pa bon."); codeDialog(phone) }
                }
            }.show()
    }

    private fun accountDialog() {
        AlertDialog.Builder(this).setTitle(accountName)
            .setMessage("NEVS LIVE v$VERSION\nKont NEVIATALK admin nan konekte.")
            .setPositiveButton("OK", null)
            .setNegativeButton("Dekonekte") { _, _ ->
                prefs.edit().remove("token").apply(); loginDialog()
            }.show()
    }

    private fun menuDialog() {
        AlertDialog.Builder(this).setTitle("NEVS LIVE v$VERSION")
            .setItems(arrayOf("🔄 Verifye mizajou", "📡 Platfòm yo (CONNECT)",
                "⚙ Kalite videyo ($quality)", "👤 Kont mwen")) { _, which ->
                when (which) {
                    0 -> checkUpdate()
                    1 -> showTab("CONNECT")
                    2 -> qualityDialog()
                    else -> accountDialog()
                }
            }.show()
    }

    private fun qualityDialog() {
        AlertDialog.Builder(this).setTitle("Kalite videyo")
            .setItems(arrayOf("480p", "720p", "1080p")) { _, which ->
                quality = arrayOf("480p", "720p", "1080p")[which]
                toast("Kalite: $quality")
                if (tab == "LIVE") showTab("LIVE")
            }.show()
    }

    private fun checkUpdate() {
        toast("M ap verifye mizajou a…")
        bg.execute {
            try {
                val req = Request.Builder()
                    .url("https://api.github.com/repos/noelerick7/nevs-live-app/releases/latest").build()
                http.newCall(req).execute().use { res ->
                    val j = JSONObject(res.body?.string() ?: "{}")
                    val tag = j.optString("tag_name").removePrefix("v")
                    if (tag.isEmpty() || tag == VERSION) {
                        main.post { toast("Ou gen dènye vèsyon an (v$VERSION) ✅") }
                        return@execute
                    }
                    val assets = j.optJSONArray("assets")
                    var url: String? = null
                    for (k in 0 until (assets?.length() ?: 0)) {
                        val a = assets!!.optJSONObject(k)
                        if (a.optString("name") == "NevLive.apk")
                            url = a.optString("browser_download_url")
                    }
                    if (url == null) { main.post { toast("Mizajou a pa disponib.") }; return@execute }
                    val apkReq = Request.Builder().url(url).build()
                    http.newCall(apkReq).execute().use { apkRes ->
                        val dir = File(cacheDir, "updates").apply { mkdirs() }
                        val file = File(dir, "NevLive.apk")
                        apkRes.body?.byteStream()?.use { input ->
                            file.outputStream().use { input.copyTo(it) }
                        }
                        main.post {
                            val uri = FileProvider.getUriForFile(
                                this, "com.ricks.nevslive.fileprovider", file)
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                    }
                }
            } catch (e: Exception) {
                main.post { toast("Verifye mizajou a pa mache: ${e.message}") }
            }
        }
    }

    // ---------- rezo ----------
    private fun refreshStatus(after: (() -> Unit)? = null) {
        api("GET", "/nevs-live/status", null) { j ->
            if (j != null && !j.has("error")) {
                platforms = j.optJSONObject("platforms")
                j.optString("accountName").takeIf { it.isNotEmpty() }?.let {
                    accountName = it; prefs.edit().putString("name", it).apply()
                }
            }
            after?.invoke()
        }
    }

    private fun api(method: String, path: String, body: JSONObject?,
                    cb: (JSONObject?) -> Unit) {
        val token = prefs.getString("token", "") ?: ""
        bg.execute {
            var result: JSONObject? = null
            try {
                val b = Request.Builder().url(SERVER + path)
                    .header("Authorization", "Bearer $token")
                if (method == "POST") b.post((body ?: JSONObject()).toString()
                    .toRequestBody("application/json".toMediaType()))
                http.newCall(b.build()).execute().use { res ->
                    result = JSONObject(res.body?.string() ?: "{}")
                }
            } catch (e: Exception) {
                result = JSONObject().put("error", "Sèvè a pa reponn. Verifye entènèt la.")
            }
            main.post { cb(result) }
        }
    }

    private fun apiNoAuth(method: String, path: String, body: JSONObject,
                          cb: (JSONObject?) -> Unit) {
        bg.execute {
            var result: JSONObject? = null
            try {
                val b = Request.Builder().url(SERVER + path)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                http.newCall(b.build()).execute().use { res ->
                    result = JSONObject(res.body?.string() ?: "{}")
                }
            } catch (e: Exception) {
                result = JSONObject().put("error", "Sèvè a pa reponn. Verifye entènèt la.")
            }
            main.post { cb(result) }
        }
    }
}
