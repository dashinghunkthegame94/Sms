package com.example.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.databinding.ItemSmsHistoryBinding
import com.example.model.SmsMessage

class SmsHistoryAdapter :
    ListAdapter<SmsMessage, SmsHistoryAdapter.SmsViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SmsViewHolder {
        val binding = ItemSmsHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SmsViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SmsViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class SmsViewHolder(
        private val binding: ItemSmsHistoryBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SmsMessage) {
            binding.tvItemMessage.text = item.message
            binding.tvItemReceivedAt.text = item.receivedAt.ifBlank { "Pending timestamp" }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<SmsMessage>() {
        override fun areItemsTheSame(oldItem: SmsMessage, newItem: SmsMessage): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: SmsMessage, newItem: SmsMessage): Boolean {
            return oldItem == newItem
        }
    }
}
