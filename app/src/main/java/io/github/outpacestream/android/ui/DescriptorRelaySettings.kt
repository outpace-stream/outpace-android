package io.github.outpacestream.android.ui

import android.app.AlertDialog
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import io.github.outpacestream.android.R
import io.github.outpacestream.android.core.DescriptorRelay

/** Edits the local engine's optional descriptor relay. */
class DescriptorRelaySettings(private val host: MainActivity, private val row: View) {
    private val summary = row.findViewById<TextView>(R.id.summary)

    init {
        row.setOnClickListener { edit() }
        refresh()
    }

    fun setSupported(supported: Boolean) {
        row.visibility = if (supported) View.VISIBLE else View.GONE
    }

    fun refresh() {
        summary.text = host.prefs.settings.descriptorRelay?.url ?: host.getString(R.string.settings_relay_off)
    }

    private fun edit() {
        val view = LayoutInflater.from(host).inflate(R.layout.dialog_relay, null)
        val address = view.findViewById<EditText>(R.id.relay_address)
        val token = view.findViewById<EditText>(R.id.relay_token)
        val current = host.prefs.settings.descriptorRelay
        current?.let {
            address.setText(it.url)
            token.setText(it.token)
        }
        val builder = AlertDialog.Builder(host)
            .setTitle(R.string.settings_relay)
            .setView(view)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.cancel, null)
        if (current != null) builder.setNeutralButton(R.string.settings_relay_remove) { _, _ -> save(null) }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                address.error = null
                token.error = null
                val enteredToken = token.text.toString()
                if (!DescriptorRelay.validToken(enteredToken)) {
                    token.error = host.getString(R.string.settings_relay_token_invalid)
                    token.requestFocus()
                    return@setOnClickListener
                }
                val relay = DescriptorRelay.parse(address.text.toString(), enteredToken)
                if (relay == null) {
                    address.error = host.getString(R.string.settings_relay_address_invalid)
                    address.requestFocus()
                    return@setOnClickListener
                }
                dialog.dismiss()
                save(relay)
            }
        }
        dialog.show()
    }

    private fun save(relay: DescriptorRelay?) {
        val settings = host.prefs.settings
        if (relay == settings.descriptorRelay) return
        host.prefs.settings = settings.copy(descriptorRelay = relay)
        refresh()
        host.renderCurrent()
    }
}
