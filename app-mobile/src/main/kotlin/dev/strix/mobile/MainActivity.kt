package dev.strix.mobile

import android.os.Bundle
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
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
import dev.strix.core.data.ChannelSources
import dev.strix.core.data.ChannelNumbers
import dev.strix.core.data.sync.ConfigBackup
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.core.data.ChannelGroup
import coil3.load
import coil3.SingletonImageLoader
import dev.strix.core.data.StorageStats
import coil3.request.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import dev.strix.core.data.sync.ConfigSync
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.model.*
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.player.StrixPlayerFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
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
    private var liveController: StreamPlaybackController? = null
    private var pictureJob: Job? = null
    private var page = "home"
    private var backAction: () -> Unit = { home() }
    private fun goBack() {
        if (busy && page in listOf("settings", "pair")) return
        if (busy) cancelTask()
        if(page == "home") finish() else backAction()
    }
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
    private var groupKey: String? = null
    private var operation = 0
    private data class CachedSearch(val time: Long, val channels: List<Channel>)
    private val searchCache = object : LinkedHashMap<String, CachedSearch>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?) = size > 32
    }
    private fun cancelTask() { operation++; job?.cancel(); job = null; busy = false }
    private val accent = Color.rgb(177, 158, 255)
    private val surface = Color.rgb(19, 19, 23)
    private val muted = Color.rgb(161, 161, 170)
    private val uiPrefs by lazy { getSharedPreferences("mobile_ui", MODE_PRIVATE) }
    private var showVod: Boolean
        get() = uiPrefs.getBoolean("show_vod", false)
        set(value) { uiPrefs.edit().putBoolean("show_vod", value).apply() }
    private var homeQuery = ""
    private fun rounded(color: Int, radius: Int = 14): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun touchBackground(color: Int = surface, radius: Int = 14) = RippleDrawable(
        ColorStateList.valueOf(0x30FFFFFF), rounded(color, radius), rounded(Color.WHITE, radius))
    private fun styleButton(b: Button, primary: Boolean = false) = b.apply {
        isAllCaps = false; textSize = 14f; minHeight = dp(44); minimumHeight = dp(44)
        setTextColor(if(primary) Color.BLACK else Color.WHITE)
        background = touchBackground(if(primary) accent else surface)
        setPadding(dp(12),dp(8),dp(12),dp(8))
    }
    private fun actionRow(parent: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
    }
    private fun smallAction(row: LinearLayout, label: String, primary: Boolean = false, action: () -> Unit): Button =
        styleButton(Button(this), primary).apply {
            text = label; setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd = dp(3); marginStart = dp(3) })
            setPadding(dp(5),dp(8),dp(5),dp(8)); textSize=13f
        }
    private fun hideKeyboard(view: View) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0)
        view.clearFocus()
    }
    private fun showChannels(list: ListView, channels: List<Channel>, move: ((String,String) -> Unit)? = null,
        selected: Set<String>? = null, onOptions: ((Channel) -> Unit)? = null, click: (Channel) -> Unit) {
        val favourites = prefs.favourites.toHashSet()
        val sources = prefs.sourceGroups
        list.divider = android.graphics.drawable.ColorDrawable(0xFF202024.toInt()); list.dividerHeight = dp(1)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = channels.size
            override fun getItem(position: Int) = channels[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val row = recycled as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4),dp(7),dp(4),dp(7)); minimumHeight = dp(76)
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    addView(TextView(this@MainActivity).apply { gravity=Gravity.CENTER; textSize=12f; setTextColor(muted) }, LinearLayout.LayoutParams(dp(34),-2))
                    addView(ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER; background=rounded(surface,10); setPadding(dp(5),dp(5),dp(5),dp(5)) }, LinearLayout.LayoutParams(dp(54),dp(54)))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,dp(6),0)
                        addView(TextView(this@MainActivity).apply { textSize=16f; setTextColor(Color.WHITE); maxLines=2; ellipsize=android.text.TextUtils.TruncateAt.END })
                        addView(TextView(this@MainActivity).apply { textSize=12f; setTextColor(muted); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END; setPadding(0,dp(4),0,0) })
                    }, LinearLayout.LayoutParams(0,-2,1f))
                    addView(TextView(this@MainActivity).apply { text="⋮"; textSize=26f; gravity=Gravity.CENTER; setTextColor(accent); isFocusable=false; contentDescription="Channel options" }, LinearLayout.LayoutParams(dp(44),dp(48)))
                    addView(TextView(this@MainActivity).apply { text="≡"; textSize=25f; gravity=Gravity.CENTER; setTextColor(muted); isFocusable=false; contentDescription="Drag to reorder channel" }, LinearLayout.LayoutParams(dp(44),dp(48)))
                }
                val c = prefs.numbered(getItem(position))
                val checked = selected?.contains(c.id.value) == true
                row.background = touchBackground(if(checked) 0xFF241C3B.toInt() else Color.BLACK, 8)
                (row.getChildAt(0) as TextView).apply {
                    text = if(selected != null) if(checked) "✓" else "○" else c.remoteNumber.takeIf{it>0}?.toString().orEmpty()
                    setTextColor(if(checked) accent else muted); contentDescription=if(selected!=null) if(checked) "Selected" else "Not selected" else null
                }
                (row.getChildAt(1) as ImageView).load(c.logoUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }) {
                    placeholder(R.drawable.ic_channel); error(R.drawable.ic_channel); fallback(R.drawable.ic_channel)
                    size(dp(54),dp(54))
                }
                val text = row.getChildAt(2) as LinearLayout
                (text.getChildAt(0) as TextView).text = c.label
                (text.getChildAt(1) as TextView).text = listOfNotNull(
                    "Favourite".takeIf{c.id.value in favourites},
                    sources[c.id.value]?.size?.let{"$it sources"},
                    c.group?.takeIf{it.isNotBlank()} ?: c.qualityLabel ?: "Live TV".takeIf{!c.streamUrl.startsWith("addon:")}
                ).joinToString(" · ")
                val menu = row.getChildAt(3)
                menu.visibility=if(onOptions!=null && selected==null) View.VISIBLE else View.GONE
                menu.setOnClickListener(if(onOptions!=null && selected==null) View.OnClickListener{onOptions(c)} else null)
                val handle=row.getChildAt(4)
                val canMove=move!=null && selected==null
                handle.visibility=if(canMove) View.VISIBLE else View.GONE
                handle.setOnTouchListener(if(canMove) View.OnTouchListener { v,event ->
                    if(event.actionMasked==MotionEvent.ACTION_DOWN){
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        val started=row.startDragAndDrop(android.content.ClipData.newPlainText("channel", ""),View.DragShadowBuilder(row),c.id.value,0)
                        v.parent.requestDisallowInterceptTouchEvent(false); started
                    } else true
                } else null)
                row.setOnDragListener(if(canMove && move!=null) View.OnDragListener { _,event ->
                    val from=event.localState as? String
                    when(event.action){
                        android.view.DragEvent.ACTION_DRAG_STARTED -> from!=null
                        android.view.DragEvent.ACTION_DRAG_ENTERED -> {row.alpha=.65f;true}
                        android.view.DragEvent.ACTION_DRAG_EXITED, android.view.DragEvent.ACTION_DRAG_ENDED -> {row.alpha=1f;true}
                        android.view.DragEvent.ACTION_DROP -> {row.alpha=1f;if(from!=null && from!=c.id.value) move(from,c.id.value);true}
                        else -> true
                    }
                } else null)
                row.alpha=1f
                row.setOnClickListener { click(c) }
                row.setOnLongClickListener(if(onOptions!=null && selected==null) View.OnLongClickListener { onOptions(c);true } else null)
                return row
            }
        }
        list.setOnItemClickListener { _,_,pos,_ -> click(channels[pos]) }
        list.onItemLongClickListener=if(onOptions!=null && selected==null) AdapterView.OnItemLongClickListener{_,_,pos,_->onOptions(channels[pos]);true} else null
    }
    private suspend fun groupChannels(ids: List<String>): List<Channel> {
        val library = prefs.library.associateBy { it.id.value }
        return ids.mapNotNull { library[it] ?: repository.channelById(ChannelId(it)) }
    }
    private fun saveAddon(c: Channel): Boolean {
        if (!c.id.value.startsWith("addon:")) return true
        val old = prefs.library
        if (old.none { it.id == c.id } && old.size >= 500) { status.text = "Saved addon library is full"; return false }
        prefs.library = (old.filterNot { it.id == c.id } + c)
        return true
    }
    private fun groups() {
        val body = screen("groups", "Manage channel groups")
        fun saveName(group: ChannelGroup?) {
            val input = EditText(this).apply { setSingleLine(); setText(group?.name.orEmpty()); hint = "Group name" }
            val dialog = AlertDialog.Builder(this).setTitle(if(group == null) "Create group" else "Rename group").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create()
            dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                val next = ChannelGroup(name, group?.ids.orEmpty())
                val all = if (group == null) prefs.groups + next else prefs.groups.map { if(it.key == group.key) next else it }
                try { prefs.groups = all; if(group != null && prefs.startupGroup == group.key) prefs.startupGroup = next.key; if(group != null && groupKey == group.key) groupKey = next.key; dialog.dismiss(); groups() }
                catch (_: Exception) { input.error = "Use a unique name of 1–80 characters (max 50 groups)" }
            } }; dialog.show()
        }
        button(body,"+ Create group") { saveName(null) }
        toggle(body,"Hide imported category tabs on TV (All channels remains)",prefs.hideImportedCategories).setOnCheckedChangeListener { _, checked -> prefs.hideImportedCategories=checked }
        button(body,"Use built-in startup preference") { prefs.startupGroup = null; groups() }
        for (group in prefs.groups) {
            button(body, "${group.name} · ${group.ids.size} channels" + if (prefs.startupGroup == group.key) " · TV startup" else "") {
                AlertDialog.Builder(this).setTitle(group.name).setItems(arrayOf("Open group","Rename","Set as TV startup group","Move group up","Move group down","Delete")) { _, choice ->
                    when(choice) {
                        0 -> { groupKey = group.key; favouritesOnly = false; home() }
                        1 -> saveName(group)
                        2 -> { prefs.startupGroup = group.key; groups() }
                        3,4 -> { val all=prefs.groups.toMutableList(); val i=all.indexOf(group); val j=i+if(choice==3) -1 else 1; if(j in all.indices){java.util.Collections.swap(all,i,j); prefs.groups=all}; groups() }
                        5 -> AlertDialog.Builder(this).setMessage("Delete ${group.name}? Channels remain in your library.").setNegativeButton("Cancel",null).setPositiveButton("Delete") { _,_ -> prefs.groups=prefs.groups.filterNot{it.key==group.key}; if(prefs.startupGroup==group.key)prefs.startupGroup=null; if(groupKey==group.key)groupKey=null; groups() }.show()
                    }
                }.show()
            }
        }
        status.text = "Groups sync to TV. Use the drag handle in a saved group to reorder, or Select to edit several channels."
    }
    private fun chooseGroups(c: Channel, returnTo: () -> Unit) {
        val groups = prefs.groups
        if(groups.isEmpty()) { status.text="Create a group first in Groups"; return }
        val selected = groups.map { c.id.value in it.ids }.toBooleanArray()
        AlertDialog.Builder(this).setTitle("Add to groups").setMultiChoiceItems(groups.map{it.name}.toTypedArray(),selected) { _,i,checked -> selected[i]=checked }
            .setNegativeButton("Cancel",null).setPositiveButton("Save") { _,_ ->
                val updated = groups.mapIndexed { i,g -> g.copy(ids=if(selected[i]) (g.ids+c.id.value).distinct() else g.ids-c.id.value) }
                if(updated.any{it.ids.size>500}) { status.text="Group limit: 500 channels"; return@setPositiveButton }
                if(runCatching { dev.strix.core.data.ChannelGroupRules.validate(updated) }.isFailure) { status.text="Group membership limit reached"; return@setPositiveButton }
                if(selected.any{it} && !saveAddon(c)) return@setPositiveButton
                prefs.groups=updated; channel(c,returnTo)
            }.show()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { goBack() }
        })
        home()
    }
    private fun screen(name: String, title: String, scroll: Boolean = true): LinearLayout {
        cancelTask(); release(); page = name; backAction = { home() }
        window.statusBarColor=Color.BLACK; window.navigationBarColor=Color.BLACK
        window.decorView.systemUiVisibility=0
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16),dp(12),dp(16),dp(12)); setBackgroundColor(Color.BLACK); isFocusableInTouchMode=true }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16)+bars.left, dp(12)+bars.top, dp(16)+bars.right, dp(12)+bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        val header=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL; setPadding(0,0,0,dp(12)) }
        if(name=="home") header.addView(ImageView(this).apply{setImageResource(R.drawable.ic_strix);contentDescription="Strix"},LinearLayout.LayoutParams(dp(40),dp(40)).apply{marginEnd=dp(10)})
        else header.addView(styleButton(Button(this)).apply{text="‹";textSize=24f;contentDescription="Back";setOnClickListener{goBack()}},LinearLayout.LayoutParams(dp(48),dp(48)).apply{marginEnd=dp(10)})
        header.addView(TextView(this).apply { text = title; textSize = 25f; setTextColor(Color.WHITE); setTypeface(null,android.graphics.Typeface.BOLD); maxLines=2 },LinearLayout.LayoutParams(0,-2,1f))
        if(name=="home") header.addView(styleButton(Button(this)).apply{text="Sync TV";setOnClickListener{if(!busy)pairing()}},LinearLayout.LayoutParams(-2,-2))
        root.addView(header)
        status = TextView(this).apply { setTextColor(muted); textSize = 13f; setPadding(0,0,0,dp(8)) }
        root.addView(status)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (scroll) root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1,0,1f)) else root.addView(body, LinearLayout.LayoutParams(-1,0,1f))
        if(name in setOf("home","addons","groups","settings")) {
            val nav=actionRow(root)
            smallAction(nav,"Live TV",name=="home"){if(!busy || name=="addons")home()}
            smallAction(nav,"Discover",name=="addons"){if(!busy || name=="addons")addonSearch()}
            smallAction(nav,"Groups",name=="groups"){if(!busy || name=="addons")groups()}
            smallAction(nav,"Settings",name=="settings"){if(!busy || name=="addons")settings()}
        }
        root.requestFocus()
        return body
    }
    private fun button(parent: LinearLayout, title: String, action: () -> Unit): Button = styleButton(Button(this)).apply {
        text = title; setOnClickListener { if (!busy) action() }; parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(4);bottomMargin=dp(4)})
    }
    private fun field(parent: LinearLayout, label: String, initial: String = "", secret: Boolean = false, multi: Boolean = false): EditText {
        if(!label.startsWith("Search"))parent.addView(TextView(this).apply { text = label; setTextColor(muted); textSize=13f; setPadding(0,dp(10),0,dp(4)) })
        return EditText(this).apply {
            setText(initial); setTextColor(Color.WHITE); setHintTextColor(muted); textSize=16f
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_CLASS_TEXT
            setSingleLine(!multi); background=rounded(surface); setPadding(dp(14),dp(12),dp(14),dp(12)); hint=label
            parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        }
    }
    private fun toggle(parent: LinearLayout, title: String, initial: Boolean): CheckBox = CheckBox(this).apply { text = title; isChecked = initial; setTextColor(Color.WHITE); buttonTintList=ColorStateList.valueOf(accent); setPadding(0,dp(6),0,dp(6)); parent.addView(this) }
    private fun task(message: String, block: suspend () -> Unit) {
        cancelTask(); val ticket = operation; busy = true; status.text = message
        job = lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { if(ticket==operation) status.text = "Operation failed. Check source/network and retry." }
            finally { if(ticket==operation) busy = false }
        }
    }
    private fun home() {
        val body = screen("home", "Strix", false)
        val groupBar = actionRow(body)
        val choices = listOf("All channels","Favourites") + prefs.groups.map{it.name}
        val spinner = Spinner(this); spinner.adapter = ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,choices)
        spinner.backgroundTintList=ColorStateList.valueOf(accent); spinner.setPadding(dp(12),dp(8),dp(12),dp(8)); groupBar.addView(spinner,LinearLayout.LayoutParams(0,dp(48),1f))
        groupBar.addView(styleButton(Button(this)).apply {text="Groups";setOnClickListener{if(!busy)groups()}},LinearLayout.LayoutParams(-2,dp(48)).apply{marginStart=dp(8)})
        val currentGroup = prefs.groups.indexOfFirst { it.key == groupKey }; spinner.setSelection(if(currentGroup>=0) currentGroup+2 else if(favouritesOnly) 1 else 0)
        val query = field(body,"Search saved channels",homeQuery).apply{imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH}
        val controls=actionRow(body)
        val list = ListView(this); body.addView(list, LinearLayout.LayoutParams(-1,0,1f))
        var displayed = emptyList<Channel>()
        var selecting=false
        val selected=linkedSetOf<String>()
        lateinit var draw: () -> Unit
        lateinit var load: () -> Unit
        fun setOrder(from:String,to:String){
            if(busy || selecting || query.text.isNotBlank())return
            val chosen=prefs.groups.firstOrNull{it.key==groupKey}
            val order=chosen?.ids ?: prefs.favourites
            val a=order.indexOf(from);val b=order.indexOf(to)
            if(a<0 || b<0)return
            val next=order.toMutableList();next.add(b,next.removeAt(a))
            if(chosen==null)prefs.favourites=next else prefs.groups=prefs.groups.map{if(it.key==chosen.key)it.copy(ids=next)else it}
            val byId=displayed.associateBy{it.id.value};displayed=next.mapNotNull{byId[it]}
            draw(); status.text="Order saved · sync to TV when ready"
        }
        draw = {
            controls.removeAllViews()
            if(selecting){
                smallAction(controls,if(selected.size==displayed.size && displayed.isNotEmpty())"Clear" else "All"){if(selected.size==displayed.size)selected.clear()else selected.addAll(displayed.map{it.id.value});draw()}
                smallAction(controls,"Edit (${selected.size})",true){if(!busy && selected.isNotEmpty())bulkDestination(displayed.filter{it.id.value in selected})}
                smallAction(controls,"Done"){selecting=false;selected.clear();draw()}
            }else{
                smallAction(controls,"Search"){hideKeyboard(query);load()}
                smallAction(controls,"Select"){if(!busy){selecting=true;draw()}}
            }
            val saved=groupKey!=null || favouritesOnly
            val move:((String,String)->Unit)?=if(saved && query.text.isBlank() && !selecting) ::setOrder else null
            val options:((Channel)->Unit)?=if(selecting)null else {c -> if(!busy)channelOptions(c){home()}}
            val first=list.firstVisiblePosition;val top=list.getChildAt(0)?.top ?: 0
            showChannels(list,displayed,move,if(selecting)selected else null,options){c ->
                if(!busy){if(selecting){if(!selected.add(c.id.value))selected.remove(c.id.value);draw()}else play(c,false){home()}}
            }
            list.setSelectionFromTop(first,top)
            if(selecting)status.text="${selected.size} selected · tap rows to select"
        }
        load = {
            selecting=false;selected.clear();homeQuery=query.text.toString().trim()
            task("Loading channels…") {
                val q=homeQuery;val chosen=prefs.groups.firstOrNull{it.key==groupKey}
                displayed=if(chosen!=null || favouritesOnly)groupChannels(chosen?.ids ?: prefs.favourites).filter{q.isBlank() || it.label.contains(q,true)}
                    else (repository.observeChannels(q.takeIf{it.isNotBlank()}).first()+prefs.library.filter{q.isBlank() || it.label.contains(q,true)}).distinctBy{it.id}
                draw()
                status.text=if(credentials.current()==null)"No sources yet · add a playlist in Settings or Sync TV" else if(displayed.isEmpty())"No channels here · use Discover or select All channels" else "${displayed.size} channels"+if((chosen!=null || favouritesOnly)&&q.isBlank())" · drag ≡ to reorder" else ""
            }
        }
        query.setOnEditorActionListener{_,id,_->if(id==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){hideKeyboard(query);load();true}else false}
        query.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){homeQuery=s?.toString().orEmpty()}
            override fun afterTextChanged(s:Editable?)=Unit
        })
        spinner.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,pos:Int,id:Long){
                val key=prefs.groups.getOrNull(pos-2)?.key;val fav=pos==1
                if(key!=groupKey || fav!=favouritesOnly){groupKey=key;favouritesOnly=fav;load()}
            }
        }
        load()
    }
    private fun bulkDestination(channels: List<Channel>) {
        val groups=prefs.groups
        val names=listOf("Favourites")+groups.map{it.name}
        AlertDialog.Builder(this).setTitle("Choose destination group").setItems(names.toTypedArray()){_,i->
            val key=groups.getOrNull(i-1)?.key
            AlertDialog.Builder(this).setTitle(names[i]).setItems(arrayOf("Add selected channels","Remove selected channels")){_,action->
                val ids=channels.map{it.id.value}.toSet()
                val old=if(key==null)prefs.favourites else groups.first{it.key==key}.ids
                val next=if(action==0)(old+ids).distinct() else old.filterNot{it in ids}
                val success=runCatching{
                    val updatedGroups=groups.map{if(it.key==key)it.copy(ids=next)else it}
                    if(key==null)require(next.size<=5000) else dev.strix.core.data.ChannelGroupRules.validate(updatedGroups)
                    if(action==0){
                        val library=(prefs.library+channels.filter{it.id.value.startsWith("addon:")}).distinctBy{it.id}
                        require(library.size<=500);prefs.library=library
                    }
                    if(key==null)prefs.favourites=next else prefs.groups=updatedGroups
                }.isSuccess
                if(success)home() else status.text="Group capacity reached; nothing changed"
            }.show()
        }.show()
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
            button(body,"Manage addons") { manageAddons() }
            toggle(body,"Show Movies and Series in Discover (phone only)",showVod).setOnCheckedChangeListener{_,checked->showVod=checked}
            toggle(body,"Prefer last working source on this device",prefs.preferLastWorking).setOnCheckedChangeListener{_,checked->prefs.preferLastWorking=checked}
            button(body,"Import existing playlist channel numbers") { task("Importing existing numbers…") {
                val oldNumbers = prefs.channelNumbers
                val next = ChannelNumbers.importExisting(oldNumbers, repository.observeChannels().first())
                prefs.channelNumbers = next
                status.text = "Imported ${next.size-oldNumbers.size} numbers; ${next.size} saved. Sync to TV."
            } }
            button(body,"Backup / restore configuration") { backups() }
            button(body,"Storage management") { storage() }
            button(body,"Refresh EPG") { task("Refreshing guide…") { epg.refresh(); status.text = "Guide refresh finished" } }
            status.text = "Changes are local until you sync."
        }
    }
    private fun storage() {
        val body = screen("storage", "Storage management"); backAction = { settings() }
        val details = TextView(this).apply { setTextColor(Color.WHITE) }; body.addView(details)
        body.addView(TextView(this).apply { text = "Caches can be cleared without deleting your settings. SQLite may reuse freed pages instead of shrinking the database immediately."; setTextColor(Color.LTGRAY) })
        suspend fun summary() {
            details.text = withContext(Dispatchers.IO) {
                val disk = SingletonImageLoader.get(this@MainActivity).diskCache
                "Channels: ${repository.channelCount()}\nEPG entries: ${epg.cachedProgrammeCount()}\nDatabase + journal: ${StorageStats.format(StorageStats.catalogueBytes(this@MainActivity))}\nImage disk cache: ${StorageStats.format(disk?.size ?: 0L)} / ${StorageStats.format(disk?.maxSize ?: 0L)}"
            }
            status.text = "Storage information"
        }
        fun confirm(label: String, action: suspend () -> Unit) {
            AlertDialog.Builder(this).setTitle(label).setMessage("This removes cached data only, not your configuration.")
                .setNegativeButton("Cancel", null).setPositiveButton("Clear") { _, _ -> task("Clearing cache…") { action(); summary() } }.show()
        }
        button(body,"Refresh storage info") { task("Checking storage…") { summary() } }
        button(body,"Clear image cache") { confirm("Clear cached images?") {
            val loader = SingletonImageLoader.get(this@MainActivity); loader.memoryCache?.clear()
            withContext(Dispatchers.IO) { loader.diskCache?.clear() }
        } }
        button(body,"Clear EPG cache") { confirm("Clear cached programme guide?") { epg.clearCache() } }
        button(body,"Backup / restore configuration") { backups() }
        task("Checking storage…") { summary() }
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
    private fun addonSearch(kind: String? = null, initialQuery: String = "", repeatSearch: Boolean = false, deepSearch: Boolean = false) {
        val body = screen("addons", "Discover",false)
        if(showVod){
            val tabs=actionRow(body)
            smallAction(tabs,"Live TV",kind==null){addonSearch()}
            smallAction(tabs,"Movies",kind=="movie"){addonSearch("movie")}
            smallAction(tabs,"Series",kind=="series"){addonSearch("series")}
        }
        val q = field(body,if(kind==null) "Channel name" else "Title (blank to browse)",initialQuery).apply { inputType=InputType.TYPE_CLASS_TEXT; imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH }
        val list = ListView(this)
        val selectionBar=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        val selected=linkedSetOf<String>()
        var selecting=false
        var displayed=emptyList<Channel>()
        var lastQuery=initialQuery
        var lastDeep=deepSearch
        fun drawResults(){
            selectionBar.removeAllViews()
            val back={addonSearch(kind,lastQuery,true,lastDeep)}
            if(kind==null){
                if(selecting){
                    smallAction(selectionBar,if(selected.size==displayed.size && displayed.isNotEmpty())"Clear" else "All"){if(selected.size==displayed.size)selected.clear()else selected.addAll(displayed.map{it.id.value});drawResults()}
                    smallAction(selectionBar,"Edit (${selected.size})",true){if(selected.isNotEmpty())bulkDestination(displayed.filter{it.id.value in selected})}
                    smallAction(selectionBar,"Done"){selecting=false;selected.clear();drawResults()}
                }else smallAction(selectionBar,"Select channels"){if(displayed.isNotEmpty()){cancelTask();selecting=true;drawResults()}}
            }
            val options:((Channel)->Unit)?=if(kind==null && !selecting){c->cancelTask();channelOptions(c,back)}else null
            val first=list.firstVisiblePosition; val top=list.getChildAt(0)?.top ?: 0
            showChannels(list,displayed,selected=if(selecting)selected else null,onOptions=options){c->
                if(selecting){if(!selected.add(c.id.value))selected.remove(c.id.value);drawResults()}
                else{cancelTask();if(kind=="series")episodes(c,back)else if(kind=="movie")play(c,true,back)else play(c,false,back)}
            }
            list.setSelectionFromTop(first,top)
            if(selecting)status.text="${selected.size} selected · tap rows to select"
        }
        fun search(deep: Boolean) {
            val query = q.text.toString().trim()
            if(query.isBlank() && kind==null) { status.text="Enter a channel name"; return }
            selecting=false;selected.clear();displayed=emptyList();lastQuery=query;lastDeep=deep;drawResults()
            task("Searching…") {
                val source = credentials.current() as? StreamSourceConfig.Combined
                val urls = source?.addonUrls.orEmpty().filter { ChannelSources.enabled(it,prefs.disabledAddons,addons) }
                if(urls.isEmpty()) { status.text="Add a live catalogue addon in Settings"; return@task }
                val found = linkedMapOf<ChannelId,Channel>()
                val gate = Semaphore(3)
                var done = 0
                coroutineScope {
                    urls.forEachIndexed { i,url -> launch {
                        val key = "$url|$kind|$deep|${query.lowercase(java.util.Locale.ROOT)}"
                        val cached = searchCache[key]?.takeIf { android.os.SystemClock.elapsedRealtime()-it.time < 120_000 }
                        val result = cached?.channels ?: gate.withPermit {
                            try { addons.search(url,i,query,deepFallback=deep,mediaKind=kind,cacheManifest=true) }
                            catch(e: CancellationException){throw e} catch(_:Exception){emptyList()}
                        }
                        ensureActive()
                        if(result.isNotEmpty()) searchCache[key] = CachedSearch(android.os.SystemClock.elapsedRealtime(),result)
                        result.forEach { found[it.id]=it }; done++
                        displayed=found.values.toList();drawResults()
                        status.text="${found.size} results · $done/${urls.size} addons" + if(done==urls.size && found.isEmpty() && !deep && kind==null) " · Try deep search" else ""
                    } }
                }
            }
        }
        val actions=LinearLayout(this); body.addView(actions)
        fun action(label:String,click:()->Unit){ smallAction(actions,label){hideKeyboard(q);click()} }
        action(if(kind==null) "Search" else "Browse / search"){search(false)}; if(kind==null) action("Deep search"){search(true)}; action("Cancel"){cancelTask();status.text="Search cancelled"}
        q.setOnEditorActionListener { _,actionId,_ -> if(actionId==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){search(false);true}else false }
        if(kind==null)body.addView(selectionBar,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        drawResults()
        if(repeatSearch) search(deepSearch)
    }
    private fun episodes(c: Channel, returnTo: () -> Unit) {
        val body=screen("episodes",c.label,false); backAction=returnTo
        val list=ListView(this);body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        task("Loading seasons and episodes…") {
            val source=credentials.current() as? StreamSourceConfig.Combined
            val urls=source?.addonUrls.orEmpty()
            val videos=if(ChannelSources.allowed(c.streamUrl,urls,prefs.disabledAddons,addons)) addons.episodes(c.streamUrl,urls) else emptyList()
            showChannels(list,videos){play(it,true){episodes(c,returnTo)}}
            status.text=if(videos.isEmpty()) "No episode metadata from this addon" else "${videos.size} episodes"
        }
    }
    private fun manageAddons() {
        val body=screen("manageAddons","Manage addons"); backAction={settings()}
        task("Loading addons…") {
            val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
            urls.forEachIndexed { i,url ->
                val key=addons.providerKey(url)
                val label="Addon ${i+1} · ${runCatching { java.net.URI(url).host }.getOrNull().orEmpty()}"
                toggle(body,label,key !in prefs.disabledAddons).setOnCheckedChangeListener { _, enabled ->
                    prefs.disabledAddons=if(enabled) prefs.disabledAddons-key else prefs.disabledAddons+key
                    searchCache.clear(); status.text="Saved · sync to TV when ready"
                }
            }
            status.text=if(urls.isEmpty()) "Add manifest URLs in Settings first" else "Disabled addons are skipped in search and stream resolution."
        }
    }
    private fun mergeInto(source: Channel, returnTo: () -> Unit) {
        val body=screen("merge","Merge ${source.label} into channel",false); backAction=returnTo
        val q=field(body,"Find primary channel",source.label)
        val list=ListView(this)
        fun load()=task("Finding channels…") {
            val query=q.text.toString().trim()
            val rows=(repository.observeChannels(query.takeIf{it.isNotBlank()}).first()+prefs.library.filter{query.isBlank() || it.label.contains(query,true)})
                .distinctBy{it.id}.filter{it.id!=source.id}
            showChannels(list,rows){target ->
                AlertDialog.Builder(this@MainActivity).setTitle("Merge into ${target.label}?")
                    .setMessage("Use this channel as the collection entry and add ${source.label} as a fallback. Only merge matching language and channel variants.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Merge"){_,_ ->
                        val old=prefs.sourceGroups; val anchor=target.id.value; val id=source.id.value
                        val ids=((old[anchor]?:listOf(anchor))+(old[id]?:listOf(id))).distinct()
                        val updated=(old-id)+(anchor to ids)
                        if(runCatching{ChannelSources.validate(updated)}.isFailure){status.text="Source is already merged elsewhere or the source limit was reached";return@setPositiveButton}
                        if(!saveAddon(source)||!saveAddon(target))return@setPositiveButton
                        prefs.sourceGroups=updated
                        val sourceKey=ChannelNumbers.key(source);val targetKey=ChannelNumbers.key(target)
                        if(sourceKey!=targetKey && sourceKey in prefs.channelNumbers){
                            val numbers=prefs.channelNumbers;val sourceNumber=numbers.getValue(sourceKey)
                            prefs.channelNumbers=(numbers-sourceKey).let{if(targetKey in it)it else it+(targetKey to sourceNumber)}
                        }
                        val replaced=old[id]?:listOf(id)
                        fun remap(values:List<String>)=values.map{if(it in replaced)anchor else it}.distinct()
                        prefs.favourites=remap(prefs.favourites);prefs.groups=prefs.groups.map{it.copy(ids=remap(it.ids))}
                        if(prefs.lastId?.let { it in replaced } == true)prefs.lastId=anchor
                        sourceEditor(target,returnTo)
                    }.show()
            }
            status.text="${rows.size} matching channels"
        }
        button(body,"Find channel"){load()};body.addView(list,LinearLayout.LayoutParams(-1,0,1f));load()
    }
    private fun sourceEditor(c:Channel,returnTo:()->Unit){
        val body=screen("sources","Sources · ${c.label}");backAction=returnTo
        task("Loading sources…"){
            val anchor=c.id.value;val ids=prefs.sourceGroups[anchor]?:listOf(anchor)
            val rows=groupChannels(ids).associateBy{it.id.value}
            fun save(next:List<String>){prefs.sourceGroups=if(next.size<2)prefs.sourceGroups-anchor else prefs.sourceGroups+(anchor to next);sourceEditor(c,returnTo)}
            ids.forEachIndexed{i,id ->
                val row=rows[id];body.addView(TextView(this@MainActivity).apply{setTextColor(Color.WHITE);text="${i+1}. ${row?.label?:"Unavailable channel"} · ${row?.group?:"IPTV"}"})
                if(i>0)button(body,"Move up"){val next=ids.toMutableList();java.util.Collections.swap(next,i,i-1);save(next)}
                if(i<ids.lastIndex)button(body,"Move down"){val next=ids.toMutableList();java.util.Collections.swap(next,i,i+1);save(next)}
                if(id!=anchor)button(body,"Remove fallback"){save(ids-id)}
            }
            status.text="Top source is tried first. Search for another channel and use Merge to add it."
        }
    }
    private fun channelOptions(c:Channel, returnTo:()->Unit){
        val body=screen("channelOptions",c.label,false);backAction=returnTo
        val controls=actionRow(body)
        smallAction(controls,"Play",true){play(c,false,returnTo)}
        smallAction(controls,"Edit channel"){channel(c,returnTo)}
        smallAction(controls,"Priorities"){sourceEditor(c){channelOptions(c,returnTo)}}
        body.addView(TextView(this).apply{text="Available streams";textSize=18f;setTextColor(Color.WHITE);setPadding(0,dp(12),0,dp(8))})
        val list=ListView(this);body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val cancel=styleButton(Button(this)).apply{text="Cancel search";setOnClickListener{cancelTask();status.text="Search stopped · choose a result or go back"}}
        body.addView(cancel,LinearLayout.LayoutParams(-1,-2))
        task("Finding playable streams…"){
            val urls=(credentials.current() as? StreamSourceConfig.Combined)?.addonUrls.orEmpty()
            val refs=prefs.prioritise(c,ChannelSources.references(c,prefs.sourceGroups,prefs.library,repository,urls,prefs.disabledAddons,addons)).take(16)
            val found=linkedMapOf<Pair<String,Map<String,String>>,PlaybackOption>()
            for((index,ref) in refs.withIndex()){
                val options=try{if(ref.startsWith("addon:"))addons.streams(ref,urls)else listOf(PlaybackOption(ref,title="IPTV · ${runCatching{java.net.URI(ref).host}.getOrNull().orEmpty()}"))}
                    catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
                currentCoroutineContext().ensureActive()
                options.take(12).forEach{if(found.size<120)found.putIfAbsent(it.url to it.headers,it)}
                val visible=found.values.toList()
                list.adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_list_item_1,visible.mapIndexed{i,o->o.title?.takeIf{it.isNotBlank()} ?: "Stream ${i+1}"})
                list.setOnItemClickListener{_,_,position,_->cancelTask();playSelected(c,visible[position]){channelOptions(c,returnTo)}}
                status.text="${visible.size} streams · ${index+1}/${refs.size} sources checked"
            }
            cancel.visibility=View.GONE
            status.text=if(found.isEmpty())"No compatible streams found" else "${found.size} streams · select to play"
        }
    }
    private fun playSelected(c:Channel, option:PlaybackOption, returnTo:()->Unit){
        val body=screen("player",c.label,false);backAction=returnTo
        val view=PlayerView(this);body.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        val p=factory.createPreview();player=p;view.player=p
        p.addListener(object:Player.Listener{
            override fun onPlayerError(error:PlaybackException){if(player===p)status.text="Playback failed · go back to choose another stream"}
            override fun onRenderedFirstFrame(){if(player===p)status.text="Playing selected stream"}
        })
        try{p.setMediaSource(factory.mediaSource(option));p.prepare();p.play();status.text="Connecting…"}
        catch(_:Exception){status.text="Unable to open selected stream"}
    }
    private fun channel(c: Channel, returnTo: () -> Unit = { home() }) {
        val body = screen("channel",c.label); backAction=returnTo
        button(body,"Play") { play(c,false){channel(c,returnTo)} }
        button(body,"Available streams") { channelOptions(c){channel(c,returnTo)} }
        button(body,"Remote number: ${prefs.numbered(c).remoteNumber.takeIf { it > 0 } ?: "Unassigned"}") { editNumber(c, returnTo) }
        button(body,"Merge as source into another channel") { mergeInto(c){channel(c,returnTo)} }
        button(body,"Manage playback sources") { sourceEditor(c){channel(c,returnTo)} }
        button(body,if (c.id.value in prefs.favourites) "Remove favourite" else "Add favourite") {
            if (c.id.value in prefs.favourites) prefs.favourites = prefs.favourites - c.id.value
            else { if(!saveAddon(c)) return@button; prefs.favourites = prefs.favourites + c.id.value }
            channel(c,returnTo)
        }
        if(c.id.value.startsWith("addon:")) button(body,"Save to addon library") { if(saveAddon(c)) status.text="Saved" }
        button(body,"Add / remove custom groups") { chooseGroups(c,returnTo) }
        prefs.groups.filter { c.id.value in it.ids }.forEach { g ->
            fun move(delta:Int) { val ids=g.ids.toMutableList(); val i=ids.indexOf(c.id.value); val j=i+delta; if(j in ids.indices){java.util.Collections.swap(ids,i,j);prefs.groups=prefs.groups.map{if(it.key==g.key)it.copy(ids=ids) else it};channel(c,returnTo)} }
            button(body,"${g.name}: move up") { move(-1) }; button(body,"${g.name}: move down") { move(1) }
        }
        button(body,"Set as TV startup channel") { if(!saveAddon(c)) return@button; prefs.lastId=c.id.value; status.text="Startup channel saved" }
        if(c.id.value in prefs.favourites) {
            fun move(delta:Int) { val f=prefs.favourites.toMutableList(); val i=f.indexOf(c.id.value); val j=i+delta; if(j in f.indices){ java.util.Collections.swap(f,i,j); prefs.favourites=f }; status.text="Favourite order: ${f.indexOf(c.id.value)+1}" }
            button(body,"Move favourite up") { move(-1) }; button(body,"Move favourite down") { move(1) }
        }
        button(body,"Programme guide") { task("Loading programme guide…") {
            val now=System.currentTimeMillis()/1000
            val items=epg.timeline(c,now,now+86400)
            val format=java.text.SimpleDateFormat("HH:mm",java.util.Locale.getDefault())
            val lines=items.map { "${format.format(java.util.Date(it.startEpochSec*1000))}  ${it.title}" }
            AlertDialog.Builder(this@MainActivity).setTitle("Next 24 hours").setMessage(lines.joinToString("\n").ifBlank{"No programme information"}).setPositiveButton("Close",null).show()
            status.text="Programme guide"
        } }
    }
    private fun editNumber(c: Channel, returnTo: () -> Unit) {
        if (!saveAddon(c)) return
        val key = ChannelNumbers.key(c)
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.numbered(c).remoteNumber.takeIf{it>0}?.toString().orEmpty()); hint="1–99999" }
        val dialog = AlertDialog.Builder(this).setTitle("Remote number · ${c.label}").setView(input)
            .setMessage("Custom numbers take priority over playlist numbers. A displaced playlist channel can be assigned another number.")
            .setNegativeButton("Cancel",null).setNeutralButton("Reset"){_,_->prefs.channelNumbers=prefs.channelNumbers-key;channel(c,returnTo)}.setPositiveButton("Save",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = input.text.toString().toIntOrNull()
            if(n == null || n !in 1..99999) { input.error="Enter 1–99999";return@setOnClickListener }
            val result = runCatching { ChannelNumbers.assign(prefs.channelNumbers,key,n) }
            if(result.isFailure) { input.error="Number already assigned; reset that channel first";return@setOnClickListener }
            prefs.channelNumbers=result.getOrThrow();dialog.dismiss();channel(c,returnTo)
        } };dialog.show()
    }
    private var backupPassword: CharArray? = null
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val password = backupPassword; backupPassword = null
        if(uri != null && password != null) task("Writing encrypted backup…") {
            try { val snapshot = config.snapshot().toString().toByteArray(Charsets.UTF_8)
                withContext(Dispatchers.IO) { val bytes=ConfigBackup.encrypt(password,snapshot); requireNotNull(contentResolver.openOutputStream(uri)).use { it.write(bytes) } }
                status.text="Backup saved"
            } finally { password.fill('\u0000') }
        } else password?.fill('\u0000')
    }
    private val readBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val password=backupPassword; backupPassword=null
        if(uri != null && password != null) task("Restoring configuration…") {
            try { val snapshot=withContext(Dispatchers.IO) {
                val bytes=requireNotNull(contentResolver.openInputStream(uri)).use { stream ->
                    val buffer=java.io.ByteArrayOutputStream(); val chunk=ByteArray(8192)
                    while(true){val n=stream.read(chunk);if(n<0)break;require(buffer.size()+n<=ConfigBackup.MAX_FILE);buffer.write(chunk,0,n)};buffer.toByteArray()
                };JSONObject(ConfigBackup.decrypt(password,bytes).toString(Charsets.UTF_8))
            }; config.apply(snapshot);status.text="Restored. Sync to TV when ready."
            } finally { password.fill('\u0000') }
        } else password?.fill('\u0000')
    }
    private fun backups() {
        val body=screen("backup","Encrypted configuration backup");backAction={settings()}
        fun ask(restore:Boolean) {
            val input=EditText(this).apply{inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;hint="Password (8+ characters)"}
            val dialog=AlertDialog.Builder(this).setTitle(if(restore)"Restore replaces phone configuration" else "Encrypt backup").setView(input)
                .setNegativeButton("Cancel",null).setPositiveButton("Continue",null).create()
            dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if(input.length()<8){input.error="Use at least 8 characters";return@setOnClickListener}
                backupPassword?.fill('\u0000');backupPassword=input.text.toString().toCharArray();input.text.clear();dialog.dismiss()
                if(restore)readBackup.launch(arrayOf("*/*")) else createBackup.launch("strix-settings.strixbackup")
            } };dialog.show()
        }
        button(body,"Export encrypted backup"){ask(false)};button(body,"Restore encrypted backup"){ask(true)}
        status.text="Includes sources, groups, favourites, numbers and settings. Keep the password safe. Does not include video or guide caches."
    }
    private var vodId: String? = null
    private val history by lazy { getSharedPreferences("mobile_watch_positions",MODE_PRIVATE) }
    private fun play(c: Channel, vod: Boolean = false, returnTo: () -> Unit = { home() }) {
        val body = screen("player",c.label,false); backAction=returnTo
        val view = PlayerView(this); body.addView(view,LinearLayout.LayoutParams(-1,0,1f))
        task("Resolving stream…") {
            val source=credentials.current() as? StreamSourceConfig.Combined
            val urls=source?.addonUrls.orEmpty()
            val refs=if(vod) (listOf(c.streamUrl)+addons.alternateReferences(c.streamUrl,urls)).filter{ChannelSources.allowed(it,urls,prefs.disabledAddons,addons)}
                else prefs.prioritise(c,ChannelSources.references(c,prefs.sourceGroups,prefs.library,repository,urls,prefs.disabledAddons,addons))
            suspend fun resolve(ref:String):List<PlaybackOption> = if(ref.startsWith("addon:")) {
                if(ChannelSources.allowed(ref,urls,prefs.disabledAddons,addons)) addons.streams(ref,urls,allowMetadataFallback=!vod) else emptyList()
            } else listOf(PlaybackOption(ref,title="IPTV · ${runCatching{java.net.URI(ref).host}.getOrNull().orEmpty()}"))
            if(!vod && prefs.autoStream){
                val p=factory.createPreview();player=p;view.player=p
                val controller=StreamPlaybackController(p,lifecycleScope,factory::mediaSource);liveController=controller
                controller.configureBuffer(source?.bufferSeconds?:10,source?.lowRam?:true)
                pictureJob=lifecycleScope.launch{controller.picture.collect{status.text=when(it){StreamPlaybackController.Picture.Connecting->"Connecting…";StreamPlaybackController.Picture.Playing->"Playing";StreamPlaybackController.Picture.Unavailable->"No working stream"}}}
                controller.play(c.id.value,{refs},{resolve(it)},onWorking={prefs.remember(c,it)});return@task
            }
            val opts=refs.flatMap{ref->try{resolve(ref)}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}}.distinctBy{it.url to it.headers}.take(60)
            if(opts.isEmpty()){ status.text="No compatible stream"; return@task }
            val p=if(vod)factory.create() else factory.createPreview(); player=p; view.player=p; vodId=if(vod)c.id.value else null
            var index=0
            fun start(i:Int){index=i; p.setMediaSource(factory.mediaSource(opts[i])); p.prepare(); if(vod) p.seekTo(history.getLong(c.id.value,0L)); p.play(); status.text="Stream ${i+1}/${opts.size}"}
            p.addListener(object:Player.Listener{override fun onPlayerError(error:PlaybackException){if(player !== p) return; if(prefs.autoStream && index+1<opts.size)start(index+1) else status.text="Playback failed"}; override fun onPlaybackStateChanged(state:Int){ if(vod && state==Player.STATE_ENDED) history.edit().remove(c.id.value).apply() }})
            if(prefs.autoStream || opts.size==1)start(0) else android.app.AlertDialog.Builder(this@MainActivity).setTitle("Choose stream").setItems(opts.mapIndexed{i,o->o.title?:"Stream ${i+1}"}.toTypedArray()){_,i->start(i)}.show()
        }
    }
    private fun savePosition(){ val id=vodId ?: return; val p=player ?: return; if(p.playbackState != Player.STATE_ENDED && p.currentPosition>0) history.edit().putLong(id,p.currentPosition).apply() }
    private fun release(){savePosition();pictureJob?.cancel();pictureJob=null;val live=liveController;if(live!=null)live.release() else player?.release();liveController=null;player=null;vodId=null}
    override fun onStop(){super.onStop();savePosition();if(liveController!=null)liveController?.pause() else player?.pause()}
    override fun onStart(){super.onStart();liveController?.resume()}
    override fun onDestroy(){backupPassword?.fill('\u0000');backupPassword=null;job?.cancel();release();super.onDestroy()}
}
