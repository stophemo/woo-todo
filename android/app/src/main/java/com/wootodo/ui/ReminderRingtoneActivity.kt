package com.wootodo.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.wootodo.R
import com.wootodo.reminder.AlarmTonePlayer
import com.wootodo.reminder.ReminderSoundPreferences

/** 选择提醒铃声：支持系统闹钟铃声与本地音频文件，并可即时试听。 */
class ReminderRingtoneActivity : AppCompatActivity() {
    private data class Entry(val uri: Uri?, val title: String, val isLocal: Boolean = false)

    private data class RowHolder(
        val entry: Entry,
        val row: View,
        val title: TextView,
        val check: ImageView,
        val play: ImageButton,
    )

    private val density by lazy { resources.displayMetrics.density }
    private val previewPlayer by lazy { AlarmTonePlayer(this) }
    private lateinit var systemList: LinearLayout
    private lateinit var localList: LinearLayout
    private val rows = mutableListOf<RowHolder>()
    private var entries: List<Entry> = emptyList()
    private var localEntry: Entry? = null
    private var selectedUri: Uri? = null
    private var selectedTitle: String = ""
    private var previewingKey: String? = null
    private var selectableBackgroundRes = 0

    private val pickLocalAudio = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onLocalPicked(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reminder_ringtone)
        applySystemBarInsets(findViewById(R.id.ringtone_root))
        val typedValue = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)
        selectableBackgroundRes = typedValue.resourceId
        systemList = findViewById(R.id.ringtone_system_list)
        localList = findViewById(R.id.ringtone_local_list)
        findViewById<View>(R.id.ringtone_back).setOnClickListener { cancelAndFinish() }
        findViewById<View>(R.id.ringtone_cancel).setOnClickListener { cancelAndFinish() }
        findViewById<View>(R.id.ringtone_confirm).setOnClickListener { confirmSelection() }
        findViewById<View>(R.id.ringtone_choose_local).setOnClickListener {
            pickLocalAudio.launch(arrayOf("audio/*"))
        }
        loadInitialSelection()
        loadSystemEntries()
        renderAllRows()
    }

    override fun onStop() {
        previewPlayer.stop()
        previewingKey = null
        super.onStop()
    }

    override fun onDestroy() {
        previewPlayer.stop()
        super.onDestroy()
    }

    private fun loadInitialSelection() {
        val current = ReminderSoundPreferences.current(this)
        if (current.isDefault) {
            selectedUri = null
            selectedTitle = getString(R.string.reminder_ringtone_default)
        } else {
            selectedUri = current.uri
            selectedTitle = current.title
        }
    }

    private fun loadSystemEntries() {
        val defaultUri = ReminderSoundPreferences.defaultAlarmUri()
        val list = mutableListOf(
            Entry(null, getString(R.string.reminder_ringtone_default)),
        )
        val seen = mutableSetOf(defaultUri)
        // 用 Application Context 构造，避免 Activity 托管铃声 Cursor 后在返回时 requery 崩溃。
        val manager = RingtoneManager(applicationContext).apply { setType(RingtoneManager.TYPE_ALARM) }
        val cursor = runCatching { manager.cursor }.getOrNull()
        if (cursor != null) {
            try {
                while (cursor.moveToNext()) {
                    val uri = manager.getRingtoneUri(cursor.position) ?: continue
                    if (!seen.add(uri)) continue
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)
                        ?.takeIf { it.isNotBlank() } ?: continue
                    list.add(Entry(uri, title))
                }
            } finally {
                cursor.close()
            }
        }
        entries = list
        val currentUri = selectedUri
        if (currentUri != null && entries.none { it.uri == currentUri }) {
            localEntry = Entry(currentUri, selectedTitle, isLocal = true)
        }
    }

    private fun renderAllRows() {
        systemList.removeAllViews()
        localList.removeAllViews()
        rows.clear()
        entries.forEachIndexed { index, entry ->
            if (index > 0) systemList.addView(divider())
            val holder = createRow(entry)
            rows += holder
            systemList.addView(holder.row)
        }
        localEntry?.let { entry ->
            val holder = createRow(entry)
            rows += holder
            localList.addView(holder.row)
            localList.addView(divider())
        }
        updateRowStates()
    }

    private fun createRow(entry: Entry): RowHolder {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * density).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectableBackgroundRes)
        }
        val check = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (22 * density).toInt(),
                (22 * density).toInt(),
            )
            setImageResource(R.drawable.ic_notification)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this@ReminderRingtoneActivity, R.color.primary),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val title = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = entry.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding((10 * density).toInt(), 0, (6 * density).toInt(), 0)
        }
        val play = ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (44 * density).toInt(),
                (44 * density).toInt(),
            )
            setBackgroundResource(selectableBackgroundRes)
            setImageResource(R.drawable.ic_play_arrow)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.reminder_ringtone_preview)
        }
        row.addView(check)
        row.addView(title)
        row.addView(play)
        row.setOnClickListener {
            selectEntry(entry)
            startPreview(entry)
        }
        play.setOnClickListener {
            if (previewingKey == keyOf(entry)) {
                stopPreview()
            } else {
                selectEntry(entry)
                startPreview(entry)
            }
        }
        return RowHolder(entry, row, title, check, play)
    }

    private fun divider(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (1 * density).toInt(),
        )
        setBackgroundColor(ContextCompat.getColor(this@ReminderRingtoneActivity, R.color.line))
    }

    private fun keyOf(entry: Entry): String = entry.uri?.toString() ?: "default"

    private fun selectEntry(entry: Entry) {
        selectedUri = entry.uri
        selectedTitle = entry.title
        updateRowStates()
    }

    private fun startPreview(entry: Entry) {
        val uri = entry.uri ?: ReminderSoundPreferences.defaultAlarmUri()
        val started = runCatching { previewPlayer.play(uri, loop = true) }.getOrDefault(false)
        previewingKey = if (started) keyOf(entry) else null
        if (!started) {
            Toast.makeText(this, R.string.reminder_ringtone_play_failed, Toast.LENGTH_SHORT).show()
        }
        updateRowStates()
    }

    private fun stopPreview() {
        previewPlayer.stop()
        previewingKey = null
        updateRowStates()
    }

    private fun updateRowStates() {
        val primary = ContextCompat.getColor(this, R.color.primary)
        val titleColor = ContextCompat.getColor(this, R.color.task_text)
        val muted = ContextCompat.getColor(this, R.color.muted)
        val selectedKey = selectedUri?.toString() ?: "default"
        val primaryTint = ColorStateList.valueOf(primary)
        val mutedTint = ColorStateList.valueOf(muted)
        rows.forEach { holder ->
            val key = keyOf(holder.entry)
            val selected = key == selectedKey
            holder.check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            holder.title.setTextColor(if (selected) primary else titleColor)
            holder.title.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            val playing = previewingKey == key
            holder.play.setImageResource(
                if (playing) R.drawable.ic_stop else R.drawable.ic_play_arrow,
            )
            holder.play.imageTintList = if (playing) primaryTint else mutedTint
            holder.play.contentDescription = getString(
                if (playing) R.string.reminder_ringtone_stop_preview
                else R.string.reminder_ringtone_preview,
            )
        }
    }

    private fun onLocalPicked(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val title = ReminderSoundPreferences.displayNameForUri(this, uri)
            ?: getString(R.string.reminder_ringtone_local_default)
        val entry = Entry(uri, title, isLocal = true)
        localEntry = entry
        selectedUri = uri
        selectedTitle = title
        renderAllRows()
        startPreview(entry)
    }

    private fun confirmSelection() {
        previewPlayer.stop()
        ReminderSoundPreferences.save(this, selectedUri, selectedTitle)
        setResult(RESULT_OK)
        finish()
    }

    private fun cancelAndFinish() {
        previewPlayer.stop()
        setResult(RESULT_CANCELED)
        finish()
    }
}
