package dev.strix.mobile

import android.os.Bundle
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dagger.hilt.android.AndroidEntryPoint
import dev.strix.core.data.TvPreferences
import dev.strix.core.data.sync.ConfigSync
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.model.*
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.player.StrixPlayerFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

@UnstableApi
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var repository: ChannelRepository
    @Inject lateinit var credentials: CredentialStore
    @Inject lateinit var config: ConfigSync
    @Inject lateinit var prefs: TvPreferences
    @Inject lateinit var addons: AddonClient
    @Inject lateinit var factory: StrixPlayerFactory
    @Inject lateinit var epg: EpgRepository
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var player: ExoPlayer? = null
    private var page = "home"
    private var job: Job? = null
    private var busy = false
    private var qrField: EditText? = null
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null && page == "pair") decodeQr(bitmap)
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && page == "pair") task("Reading QR image…") {
            val bitmap = withContext(Dispatchers.IO) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) }
                var sample = 1
                while (maxOf(opts.outWidth,opts.outHeight)/sample > 1600) sample *= 2
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize = sample }) }
            }
            requireNotNull(bitmap)
            readQr(bitmap)
        }
    }
    private fun decodeQr(bitmap: Bitmap) = task("Reading QR…") { readQr(bitmap) }
    private suspend fun readQr(bitmap: Bitmap) {
        val text = withContext(Dispatchers.Default) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width,bitmap.height,pixels))),mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)).text
        }
        qrField?.setText(text); status.text = "QR read. Choose sync direction."
    }
    private var favouritesOnly = true
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (busy) return; if (page == "home") finish() else home() }
        })
        home()
    }
    private fun screen(name: String, title: String, scroll: Boolean = true): LinearLayout {
        job?.cancel(); release(); page = name
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16),dp(16),dp(16),dp(16)); setBackgroundColor(Color.rgb(20,24,31)) }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16)+bars.left, dp(16)+bars.top, dp(16)+bars.right, dp(16)+bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        root.addView(TextView(this).apply { text = title; textSize = 24f; setTextColor(Color.WHITE) })
        if (name != "home") button(root, "Back") { if (!busy) home() }
        status = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 14f }
        root.addView(status)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (scroll) root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1,0,1f)) else root.addView(body, LinearLayout.LayoutParams(-1,0,1f))
        return body
    }
    private fun button(parent: LinearLayout, title: String, action: () -> Unit): Button = Button(this).apply { text = title; isAllCaps = false; setOnClickListener { if (!busy) action() }; parent.addView(this, LinearLayout.LayoutParams(-1,-2)) }
    private fun field(parent: LinearLayout, label: String, initial: String = "", secret: Boolean = false, multi: Boolean = false): EditText {
        parent.addView(TextView(this).apply { text = label; setTextColor(Color.LTGRAY) })
        return EditText(this).apply {
            setText(initial); setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(!multi); parent.addView(this, LinearLayout.LayoutParams(-1,-2))
        }
    }
    private fun toggle(parent: LinearLayout, title: String, initial: Boolean): CheckBox = CheckBox(this).apply { text = title; isChecked = initial; setTextColor(Color.WHITE); parent.addView(this) }
    private fun task(message: String, block: suspend () -> Unit) {
        job?.cancel(); busy = true; status.text = message
        job = lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { status.text = "Operation failed. Check source/network and retry." }
            finally { busy = false }
        }
    }
    private fun home() {
        val body = screen("home", "Strix Mobile", false)
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; body.addView(nav)
        fun tab(label: String, click: () -> Unit) { nav.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { if (!busy) click() } }, LinearLayout.LayoutParams(0,-2,1f)) }
        tab("Settings") { settings() }; tab("Sync TV") { pairing() }; tab("Addons") { addonSearch() }
        val query = field(body, "Search channels")
        val list = ListView(this); body.addView(list, LinearLayout.LayoutParams(-1,0,1f))
        fun load() = task("Loading channels…") {
            val q = query.text.toString().trim()
            val channels = if (favouritesOnly) prefs.favourites.mapNotNull { id -> prefs.library.firstOrNull { it.id.value == id } ?: repository.channelById(ChannelId(id)) }.filter { q.isBlank() || it.label.contains(q,true) }
                else (repository.observeChannels(q.takeIf { it.isNotBlank() }).first() + prefs.library.filter { q.isBlank() || it.label.contains(q,true) }).distinctBy { it.id }
            list.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, channels.map { c -> (if(c.id.value in prefs.favourites) "★ " else "") + c.label })
            list.setOnItemClickListener { _,_,pos,_ -> if (!busy) channel(channels[pos]) }
            status.text = "${channels.size} channels" + if (credentials.current() == null) " · Add a source or pull settings from TV" else ""
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; body.addView(controls, 2)
        controls.addView(Button(this).apply { text = "Search"; setOnClickListener { if (!busy) load() } },LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(Button(this).apply { text = if (favouritesOnly) "Show all" else "Favourites"; setOnClickListener { if (!busy) { favouritesOnly = !favouritesOnly; home() } } },LinearLayout.LayoutParams(0,-2,1f))
        load()
    }
    private fun settings() {
        val body = screen("settings", "Sources and preferences")
        task("Loading settings…") {
            val old = credentials.current()
            val playlists = field(body,"M3U playlist URLs (one per line)", when(old){ is StreamSourceConfig.M3u -> old.url; is StreamSourceConfig.Combined -> old.playlistUrls.joinToString("\n"); else -> "" },multi=true)
            val manifests = field(body,"Stremio live addon manifest URLs (one per line)",(old as? StreamSourceConfig.Combined)?.addonUrls.orEmpty().joinToString("\n"),multi=true)
            val host = field(body,"Xtream host (alternative to M3U/addons)",(old as? StreamSourceConfig.Xtream)?.host.orEmpty())
            val user = field(body,"Xtream username",(old as? StreamSourceConfig.Xtream)?.username.orEmpty(),true)
            val pass = field(body,"Xtream password",(old as? StreamSourceConfig.Xtream)?.password.orEmpty(),true)
            val epgUrl = field(body,"XMLTV EPG URL",prefs.epgUrl)
            val full = toggle(body,"TV direct fullscreen startup",prefs.startupFullscreen)
            val fav = toggle(body,"TV start in favourites",prefs.startFavourites)
            val cycle = toggle(body,"TV cycle navigation",prefs.cycle)
            val auto = toggle(body,"Auto-play first compatible stream",prefs.autoStream)
            button(body,"Save configuration") { task("Saving and importing if needed…") {
                fun lines(edit: EditText) = edit.text.toString().lines().map(String::trim).filter(String::isNotEmpty)
                val source = if (host.text.isNotBlank()) {
                    require(lines(playlists).isEmpty() && lines(manifests).isEmpty())
                    JSONObject().put("type","xtream").put("host",host.text.toString().trim()).put("username",user.text.toString()).put("password",pass.text.toString())
                } else JSONObject().put("type","combined").put("playlists",JSONArray(lines(playlists))).put("addons",JSONArray(lines(manifests)))
                val parsed = ConfigSync.parseSource(source)
                val newSource = when {
                    old is StreamSourceConfig.M3u && parsed is StreamSourceConfig.Combined && parsed.playlistUrls == listOf(old.url) && parsed.addonUrls.isEmpty() -> old
                    old is StreamSourceConfig.Combined && parsed is StreamSourceConfig.Combined -> parsed.copy(bufferSeconds = old.bufferSeconds, lowRam = old.lowRam)
                    else -> parsed
                }
                val e = epgUrl.text.toString().trim(); if(e.isNotBlank()) ConfigSync.validateUrl(e)
                if (newSource != old || repository.channelCount() == 0) config.saveSource(newSource)
                prefs.epgUrl = e; prefs.startupFullscreen = full.isChecked; prefs.startFavourites = fav.isChecked; prefs.cycle = cycle.isChecked; prefs.autoStream = auto.isChecked
                status.text = "Saved. Use Sync TV to send settings."
            } }
            button(body,"Refresh EPG") { task("Refreshing guide…") { epg.refresh(); status.text = "Guide refresh finished" } }
            status.text = "Changes are local until you sync."
        }
    }
    private fun pairing() {
        val body = screen("pair", "Sync with Strix TV")
        val link = field(body,"Paste full QR link (including #key)",secret=true)
        qrField = link
        button(body,"Photograph TV QR") { try { camera.launch(null) } catch (_: Exception) { status.text = "Camera unavailable. Use Lens or choose QR image." } }
        button(body,"Read QR from image") { gallery.launch("image/*") }
        fun confirm(title: String, message: String, action: () -> Unit) { android.app.AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null).setPositiveButton("Continue") { _,_ -> action() }.show() }
        button(body,"Pull settings from TV") { confirm("Replace phone settings?", "TV configuration replaces phone configuration.") { task("Receiving settings…") {
            val data = PairingClient.exchange(link.text.toString(),"pull","PULL".toByteArray()); config.apply(JSONObject(data.toString(Charsets.UTF_8))); link.text.clear(); status.text = "Received. Return to channels."
        } } }
        button(body,"Send settings to TV") { confirm("Replace TV settings?", "Phone configuration replaces TV configuration. Open a new pairing QR for each transfer.") { task("Sending settings…") {
            val data = PairingClient.exchange(link.text.toString(),"push",config.snapshot().toString().toByteArray(Charsets.UTF_8)); check(data.toString(Charsets.UTF_8)=="OK"); link.text.clear(); status.text = "TV accepted settings. Select Apply and return on TV."
        } } }
        status.text = "Same Wi-Fi. Photograph the TV QR or paste the full link from Lens. Do not share the link."
    }
    private fun addonSearch() {
        val body = screen("addons", "Live TV addon search",false)
        val q = field(body,"Channel name")
        val list = ListView(this)
        button(body,"Search") { task("Searching…") {
            val source = credentials.current() as? StreamSourceConfig.Combined
            val results = mutableListOf<Channel>()
            for ((i,url) in source?.addonUrls.orEmpty().withIndex()) {
                try { results += addons.search(url,i,q.text.toString().trim()) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
            val found = results.distinctBy { it.id }
            list.adapter = ArrayAdapter(this@MainActivity,android.R.layout.simple_list_item_1,found.map { it.label })
            list.setOnItemClickListener { _,_,pos,_ -> if (!busy) channel(found[pos]) }; status.text = "${found.size} results"
        } }
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun channel(c: Channel) {
        val body = screen("channel",c.label)
        button(body,"Play") { play(c) }
        button(body,if (c.id.value in prefs.favourites) "Remove favourite" else "Add favourite") {
            if (c.id.value in prefs.favourites) prefs.favourites = prefs.favourites - c.id.value
            else { if(c.id.value.startsWith("addon:")) prefs.library = (prefs.library + c).distinctBy { it.id }.take(500); prefs.favourites = prefs.favourites + c.id.value }
            channel(c)
        }
        if(c.id.value.startsWith("addon:")) button(body,"Save to addon library") { prefs.library = (prefs.library+c).distinctBy { it.id }.take(500); status.text="Saved" }
        button(body,"Set as TV startup channel") { if(c.id.value.startsWith("addon:")) prefs.library=(prefs.library+c).distinctBy{it.id}.take(500); prefs.lastId=c.id.value; status.text="Startup channel saved" }
        if(c.id.value in prefs.favourites) {
            fun move(delta:Int) { val f=prefs.favourites.toMutableList(); val i=f.indexOf(c.id.value); val j=i+delta; if(j in f.indices){ java.util.Collections.swap(f,i,j); prefs.favourites=f }; status.text="Favourite order: ${f.indexOf(c.id.value)+1}" }
            button(body,"Move favourite up") { move(-1) }; button(body,"Move favourite down") { move(1) }
        }
        task("Loading programme guide…") { val info = epg.nowNext(c); status.text = if(info == null) "No programme information" else "Now: ${info.current?.title.orEmpty()}\nNext: ${info.next?.title.orEmpty()}" }
    }
    private fun play(c: Channel) {
        val body = screen("player",c.label,false)
        val view = PlayerView(this); body.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        task("Resolving stream…") {
            val source=credentials.current() as? StreamSourceConfig.Combined
            val opts=if(c.streamUrl.startsWith("addon:")) {
                val refs=listOf(c.streamUrl)+addons.alternateReferences(c.streamUrl,source?.addonUrls.orEmpty()); val found=mutableListOf<PlaybackOption>()
                for(ref in refs) { try { found+=addons.streams(ref,source?.addonUrls.orEmpty()) } catch(e:CancellationException){throw e}catch(_:Exception){} }; found.distinctBy { it.url to it.headers }.take(30)
            } else (listOf(c.streamUrl)+repository.variants(c.id).map{it.streamUrl}).distinct().map{PlaybackOption(it)}
            if(opts.isEmpty()){ status.text="No compatible stream"; return@task }
            val p=factory.createPreview(); player=p; view.player=p
            var index=0
            fun start(i:Int){index=i; p.setMediaSource(factory.mediaSource(opts[i])); p.prepare(); p.play(); status.text="Stream ${i+1}/${opts.size}"}
            p.addListener(object:Player.Listener{override fun onPlayerError(error:PlaybackException){if(prefs.autoStream && index+1<opts.size)start(index+1) else status.text="Playback failed"}})
            if(prefs.autoStream || opts.size==1)start(0) else android.app.AlertDialog.Builder(this@MainActivity).setTitle("Choose stream").setItems(opts.mapIndexed{i,o->o.title?:"Stream ${i+1}"}.toTypedArray()){_,i->start(i)}.show()
        }
    }
    private fun release(){player?.release();player=null}
    override fun onStop(){super.onStop();player?.pause()}
    override fun onDestroy(){job?.cancel();release();super.onDestroy()}
}
