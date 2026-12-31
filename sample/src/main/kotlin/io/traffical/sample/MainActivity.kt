package io.traffical.sample

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.traffical.android.StateListener
import io.traffical.android.TrafficalClient
import java.io.Closeable

/** A button and a line of text that the config decides about. */
class MainActivity : Activity() {
    private val traffical get() = (application as SampleApplication).traffical

    private lateinit var status: TextView
    private lateinit var buy: Button
    private var listening: Closeable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this)
        buy = button("") { traffical.track("purchase", mapOf("value" to PRICE)) }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(status)
                addView(buy)
                addView(button("Log in as a new user") { change { identify("user-${System.currentTimeMillis()}") } })
                addView(button("Log out") { change { reset() } })
                addView(button("Upgrade to pro") { change { updateContext(mapOf("plan" to "pro")) } })
            },
        )
    }

    override fun onStart() {
        super.onStart()
        // Called on the main thread, now and whenever there is a new config.
        listening = traffical.addStateListener(StateListener { show() })
    }

    override fun onStop() {
        listening?.close()
        super.onStop()
    }

    private fun change(action: TrafficalClient.() -> Unit) {
        traffical.action()
        show()
    }

    private fun show() {
        val label = traffical.getStringDetails("checkout.button.label", default = "Buy")
        buy.text = label.value
        status.text =
            listOf(
                "Config: ${traffical.state.value}",
                "Allocation: ${label.layer?.allocationName ?: "none"} (${label.reason})",
                "Free shipping: ${traffical.getBoolean("checkout.free_shipping", default = false)}",
            ).joinToString("\n")
    }

    private fun button(
        label: String,
        onClick: () -> Unit,
    ) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private companion object {
        const val PRICE = 9.99
    }
}
