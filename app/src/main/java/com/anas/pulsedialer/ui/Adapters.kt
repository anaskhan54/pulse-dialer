package com.anas.pulsedialer.ui

import android.content.Context
import android.provider.CallLog
import android.provider.ContactsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.anas.pulsedialer.CallEntry
import com.anas.pulsedialer.Contact
import com.anas.pulsedialer.R
import com.anas.pulsedialer.RecordingItem
import com.anas.pulsedialer.agent.AiCall
import com.anas.pulsedialer.agent.AiCallActivity
import java.io.File

class ContactAdapter(
    private val onClick: (Contact) -> Unit,
    private val onLongClick: (Contact) -> Unit,
) : ListAdapter<Contact, ContactAdapter.VH>(DIFF) {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: AvatarView = view.findViewById(R.id.avatar)
        val name: TextView = view.findViewById(R.id.name)
        val number: TextView = view.findViewById(R.id.number)
        val call: ImageView = view.findViewById(R.id.callIcon)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_contact, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        holder.name.text = item.name
        val ctx = holder.itemView.context
        val typeLabel = try {
            ContactsContract.CommonDataKinds.Phone.getTypeLabel(ctx.resources, item.type, item.label)?.toString()
        } catch (_: Exception) {
            null
        }
        holder.number.text = if (!typeLabel.isNullOrBlank()) "$typeLabel · ${item.number}" else item.number
        holder.avatar.bind(item.contactId, item.name)
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item)
            true
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Contact>() {
            override fun areItemsTheSame(a: Contact, b: Contact) = a.contactId == b.contactId && a.number == b.number
            override fun areContentsTheSame(a: Contact, b: Contact) = a == b
        }
    }
}

class CallLogAdapter(
    private val lookup: (String) -> Contact?,
    private val onClick: (String) -> Unit,
    private val onLongClick: (String) -> Unit,
) : ListAdapter<CallEntry, CallLogAdapter.VH>(DIFF) {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: AvatarView = view.findViewById(R.id.avatar)
        val name: TextView = view.findViewById(R.id.name)
        val meta: TextView = view.findViewById(R.id.meta)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_calllog, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val ctx = holder.itemView.context
        val contact = lookup(item.number)
        val displayName = item.cachedName?.takeIf { it.isNotBlank() }
            ?: contact?.name
            ?: item.number.ifBlank { "Unknown" }
        val bad = item.type == CallLog.Calls.MISSED_TYPE ||
            item.type == CallLog.Calls.REJECTED_TYPE ||
            item.type == CallLog.Calls.BLOCKED_TYPE
        holder.name.text = displayName
        holder.name.setTextColor(ctx.getColor(if (bad) R.color.red else R.color.text_primary))
        val duration = if (item.duration > 0) " · " + formatDurationShort(item.duration) else ""
        holder.meta.text = "${callTypeLabel(item.type)} · ${formatCallTime(item.date)}$duration"
        holder.avatar.bind(contact?.contactId ?: -1L, displayName)
        holder.itemView.setOnClickListener { onClick(item.number) }
        holder.itemView.setOnLongClickListener {
            onLongClick(item.number)
            true
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<CallEntry>() {
            override fun areItemsTheSame(a: CallEntry, b: CallEntry) = a.id == b.id
            override fun areContentsTheSame(a: CallEntry, b: CallEntry) = a == b
        }
    }
}

class AiCallsAdapter(
    private val lookup: (String) -> Contact?,
    private val onClick: (AiCall) -> Unit,
) : ListAdapter<AiCall, AiCallsAdapter.VH>(DIFF) {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: AvatarView = view.findViewById(R.id.avatar)
        val name: TextView = view.findViewById(R.id.name)
        val meta: TextView = view.findViewById(R.id.meta)
        val summary: TextView = view.findViewById(R.id.summary)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_ai_call, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val contact = lookup(item.number)
        val name = contact?.name ?: item.number.ifBlank { "Unknown" }
        holder.avatar.bind(contact?.contactId ?: -1L, name)
        holder.name.text = name
        holder.meta.text = "${AiCallActivity.label(item.mode)} · ${formatCallTime(item.start)}"
        holder.summary.text = item.summary ?: "Tap to see the conversation"
        holder.itemView.setOnClickListener { onClick(item) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AiCall>() {
            override fun areItemsTheSame(a: AiCall, b: AiCall) = a.id == b.id
            override fun areContentsTheSame(a: AiCall, b: AiCall) = a == b
        }
    }
}

class RecordingsAdapter(
    private val onPlay: (RecordingItem) -> Unit,
    private val onDelete: (RecordingItem) -> Unit,
    private val onShare: (RecordingItem) -> Unit,
) : ListAdapter<RecordingItem, RecordingsAdapter.VH>(DIFF) {

    var playingFile: File? = null
    var isPlaying: Boolean = false
    var positionMs: Long = 0L

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val playBtn: View = view.findViewById(R.id.playBtn)
        val playIcon: ImageView = view.findViewById(R.id.playIcon)
        val title: TextView = view.findViewById(R.id.title)
        val meta: TextView = view.findViewById(R.id.meta)
        val shareBtn: View = view.findViewById(R.id.shareBtn)
        val deleteBtn: View = view.findViewById(R.id.deleteBtn)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false)
        return VH(v)
    }

    private fun metaText(item: RecordingItem, playing: Boolean): String {
        return if (playing) {
            "${formatClock(positionMs)} / ${formatClock(item.durationMs)} · ${formatSize(item.size)}"
        } else {
            "${formatClock(item.durationMs)} · ${formatCallTime(item.date)} · ${formatSize(item.size)}"
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val playing = playingFile?.absolutePath == item.file.absolutePath
        holder.title.text = item.title
        holder.meta.text = metaText(item, playing)
        holder.playIcon.setImageResource(if (playing && isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        holder.playBtn.setOnClickListener { onPlay(item) }
        holder.itemView.setOnClickListener { onPlay(item) }
        holder.shareBtn.setOnClickListener { onShare(item) }
        holder.deleteBtn.setOnClickListener { onDelete(item) }
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) {
            val item = getItem(position)
            val playing = playingFile?.absolutePath == item.file.absolutePath
            holder.meta.text = metaText(item, playing)
            holder.playIcon.setImageResource(if (playing && isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    fun updatePlayback(file: File?, playing: Boolean, position: Long) {
        val oldPath = playingFile?.absolutePath
        val oldPlaying = isPlaying
        playingFile = file
        isPlaying = playing
        positionMs = position
        val newPath = file?.absolutePath
        val list = currentList
        val oldIdx = list.indexOfFirst { it.file.absolutePath == oldPath }
        val newIdx = list.indexOfFirst { it.file.absolutePath == newPath }
        if (oldIdx >= 0 && oldIdx != newIdx) notifyItemChanged(oldIdx)
        if (newIdx >= 0) {
            if (oldPlaying != playing && oldIdx == newIdx) notifyItemChanged(newIdx)
            else notifyItemChanged(newIdx, PAYLOAD_TICK)
        }
    }

    fun notifyPlayStateOnly() {
        val list = currentList
        val idx = list.indexOfFirst { it.file.absolutePath == playingFile?.absolutePath }
        if (idx >= 0) notifyItemChanged(idx)
    }

    companion object {
        private const val PAYLOAD_TICK = 1
        private val DIFF = object : DiffUtil.ItemCallback<RecordingItem>() {
            override fun areItemsTheSame(a: RecordingItem, b: RecordingItem) = a.file.absolutePath == b.file.absolutePath
            override fun areContentsTheSame(a: RecordingItem, b: RecordingItem) = a == b
        }
    }
}
