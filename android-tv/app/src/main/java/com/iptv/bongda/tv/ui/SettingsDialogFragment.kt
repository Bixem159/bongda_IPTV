package com.iptv.bongda.tv.ui

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.iptv.bongda.tv.data.HttpClientProvider
import com.iptv.bongda.tv.data.RemoteConfigManager
import com.iptv.bongda.tv.data.SettingsStore
import com.iptv.bongda.tv.databinding.DialogSettingsBinding
import com.iptv.bongda.tv.model.FetchMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

class SettingsDialogFragment(
    private val onSaved: () -> Unit
) : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogSettingsBinding.inflate(LayoutInflater.from(requireContext()))
        val store = SettingsStore(requireContext())

        binding.etConfigUrl.setText(store.configUrl)
        binding.etBackendUrl.setText(store.backendUrl)
        when (store.fetchMode) {
            FetchMode.DIRECT -> binding.rbDirect.isChecked = true
            FetchMode.AUTO -> binding.rbAuto.isChecked = true
            FetchMode.BACKEND -> binding.rbBackend.isChecked = true
        }

        binding.btnTestConfig.setOnClickListener {
            val url = binding.etConfigUrl.text?.toString()?.trim().orEmpty()
            if (!url.startsWith("http")) {
                binding.tvTestResult.text = "URL phải bắt đầu bằng http:// hoặc https://"
                return@setOnClickListener
            }
            binding.tvTestResult.text = "Đang kiểm tra…"
            lifecycleScope.launch {
                val msg = withContext(Dispatchers.IO) {
                    runCatching {
                        val client = HttpClientProvider.get(requireContext())
                        val req = Request.Builder().url(url).build()
                        val body = client.newCall(req).execute().use { r ->
                            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                            r.body?.string().orEmpty()
                        }
                        val cfg = RemoteConfigManager.parseConfig(body)
                        "OK v${cfg.version}: ${cfg.domains.size} nhóm domain, ${cfg.extraFeeds.size} extraFeeds"
                    }.getOrElse { e -> "Lỗi: ${e.message}" }
                }
                binding.tvTestResult.text = msg
            }
        }

        val dialog = AlertDialog.Builder(requireContext())
            .setView(binding.root)
            .create()

        binding.btnCancel.setOnClickListener { dialog.dismiss() }
        binding.btnSave.setOnClickListener {
            store.configUrl = binding.etConfigUrl.text?.toString().orEmpty()
            store.backendUrl = binding.etBackendUrl.text?.toString().orEmpty()
            store.fetchMode = when (binding.rgMode.checkedRadioButtonId) {
                binding.rbAuto.id -> FetchMode.AUTO
                binding.rbBackend.id -> FetchMode.BACKEND
                else -> FetchMode.DIRECT
            }
            dialog.dismiss()
            onSaved()
        }

        return dialog
    }
}
