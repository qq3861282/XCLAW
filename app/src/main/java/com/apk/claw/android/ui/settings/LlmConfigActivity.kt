package com.apk.claw.android.ui.settings

import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.apk.claw.android.ClawApplication
import com.apk.claw.android.R
import com.apk.claw.android.agent.LlmProvider
import com.apk.claw.android.agent.runtime.*
import com.apk.claw.android.base.BaseActivity
import com.apk.claw.android.utils.ProviderProfiles
import com.apk.claw.android.widget.CommonToolbar
import com.apk.claw.android.widget.KButton
import com.google.gson.Gson
import com.google.gson.JsonObject
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class LlmConfigActivity : BaseActivity() {
    private var probe: Call? = null
    private var probeGeneration = 0
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private lateinit var key: EditText
    private lateinit var base: EditText
    private lateinit var model: AutoCompleteTextView
    private lateinit var vendor: Spinner
    private lateinit var backend: Spinner
    private lateinit var protocol: Spinner
    private lateinit var probeButton: KButton
    private lateinit var current: ProviderProfile
    private val drafts = mutableMapOf<String, ProviderProfile>()
    private var rendering = false
    private var boundOrigin: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_llm_config)
        findViewById<CommonToolbar>(R.id.toolbar).apply {
            setTitle(getString(R.string.provider_vendor)); showBackButton(true) { finish() }
        }
        key = findViewById(R.id.etApiKey); base = findViewById(R.id.etBaseUrl)
        model = findViewById(R.id.etModelName); vendor = findViewById(R.id.spinnerProvider)
        backend = findViewById(R.id.spinnerRuntimeBackend); protocol = findViewById(R.id.spinnerApiProtocol)
        probeButton = findViewById(R.id.btnProbeModels)
        current = ProviderProfiles.active()
        // Preserve the previously active gateway before the first vendor switch.
        if (current.apiKey.isNotBlank()) ProviderProfiles.save(current)
        backend.adapter = adapter(listOf(getString(R.string.runtime_native), getString(R.string.runtime_phone_cli)))
        vendor.adapter = adapter(listOf(R.string.provider_custom, R.string.provider_anthropic, R.string.provider_minimax,
            R.string.provider_deepseek, R.string.provider_kimi).map(::getString))
        protocol.adapter = adapter(listOf(getString(R.string.provider_openai), getString(R.string.provider_anthropic_protocol)))
        render()
        vendor.onItemSelectedListener = selection { position ->
            val next = ModelVendor.entries[position]
            if (next != current.vendor) select(next, if (next == ModelVendor.KIMI_CODE) "PHONE_CLI" else current.backend)
        }
        backend.onItemSelectedListener = selection { position ->
            val next = if (position == 1) "PHONE_CLI" else "NATIVE"
            if (next != current.backend) {
                if (current.vendor == ModelVendor.KIMI_CODE && next != "PHONE_CLI") {
                    toast(getString(R.string.provider_kimi_cli_required)); render()
                } else select(current.vendor, next)
            }
        }
        protocol.onItemSelectedListener = selection { position ->
            if (current.vendor == ModelVendor.CUSTOM && current.backend == "NATIVE")
                current = readForm().copy(protocol = if (position == 1) LlmProvider.ANTHROPIC else LlmProvider.OPENAI)
        }
        base.doAfterTextChanged {
            if (!rendering) {
                cancelProbe()
                val next = ProviderCatalog.origin(base.text.toString())
                if (boundOrigin != null && next != boundOrigin && key.text.isNotBlank()) {
                    key.setText(""); toast(getString(R.string.provider_host_changed))
                }
                boundOrigin = next
            }
        }
        key.doAfterTextChanged { if (!rendering) cancelProbe() }
        probeButton.setOnClickListener { probeModels() }
        findViewById<KButton>(R.id.btnSave).setOnClickListener {
            val value = validated() ?: return@setOnClickListener
            if (value.model.isBlank()) { toast(getString(R.string.claude_required)); return@setOnClickListener }
            try {
                cancelProbe(); ProviderProfiles.activate(value)
                ClawApplication.appViewModelInstance.updateAgentConfig()
                ClawApplication.appViewModelInstance.afterInit()
                toast(getString(R.string.llm_config_saved)); finish()
            } catch (_: Exception) { toast(getString(R.string.claude_probe_failed, "secure storage")) }
        }
    }
    private fun adapter(values: List<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values)
    private fun selection(action: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (!rendering) action(position)
        }
    }
    private fun readForm() = current.copy(baseUrl = base.text.toString().trim().trimEnd('/'),
        model = model.text.toString().trim(), apiKey = key.text.toString().trim())
    private fun select(nextVendor: ModelVendor, nextBackend: String) {
        cancelProbe()
        val old = readForm(); drafts[ProviderCatalog.slot(old.vendor, old.backend)] = old
        val slot = ProviderCatalog.slot(nextVendor, nextBackend)
        current = drafts[slot] ?: ProviderProfiles.load(nextVendor, nextBackend).let { loaded ->
            if (nextVendor == old.vendor && !ProviderProfiles.has(nextVendor, nextBackend)) {
                if (nextVendor == ModelVendor.CUSTOM) loaded.copy(baseUrl = old.baseUrl, model = old.model, apiKey = old.apiKey)
                else if (ProviderCatalog.origin(loaded.baseUrl) == ProviderCatalog.origin(old.baseUrl))
                    loaded.copy(model = old.model, apiKey = old.apiKey) else loaded
            } else loaded
        }
        render()
    }
    private fun render() {
        rendering = true
        try {
            boundOrigin = ProviderCatalog.origin(current.baseUrl)
            vendor.setSelection(current.vendor.ordinal); backend.setSelection(if (current.backend == "PHONE_CLI") 1 else 0)
            protocol.setSelection(if (current.protocol == LlmProvider.ANTHROPIC) 1 else 0)
            base.setText(current.baseUrl); key.setText(current.apiKey); model.setText(current.model, false)
            model.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, ProviderCatalog.models(current.vendor, current.backend)))
            findViewById<View>(R.id.protocolGroup).visibility = if (current.vendor == ModelVendor.CUSTOM && current.backend == "NATIVE") View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.tvProviderHint).setText(when {
                current.vendor == ModelVendor.KIMI_CODE -> R.string.provider_kimi_hint
                current.backend == "PHONE_CLI" -> R.string.provider_cli_hint
                else -> R.string.provider_native_hint
            })
        } finally { rendering = false }
    }
    private fun validated(): ProviderProfile? {
        val value = readForm()
        val error = when {
            ProviderCatalog.origin(value.baseUrl) == null -> R.string.provider_https_required
            value.vendor != ModelVendor.CUSTOM && ProviderCatalog.detect(value.baseUrl) != value.vendor -> R.string.provider_wrong_host
            value.vendor == ModelVendor.KIMI_CODE && value.backend != "PHONE_CLI" -> R.string.provider_kimi_cli_required
            value.apiKey.isBlank() -> R.string.llm_config_api_key_required
            else -> null
        }
        if (error != null) { toast(getString(error)); return null }
        return value.copy(protocol = if (value.backend == "PHONE_CLI") LlmProvider.ANTHROPIC else value.protocol)
    }
    private fun probeModels() {
        if (current.vendor == ModelVendor.KIMI_CODE) {
            model.showDropDown(); toast(getString(R.string.provider_kimi_hint)); return
        }
        val value = validated() ?: return
        cancelProbe()
        val generation = probeGeneration
        val builder = Request.Builder().url(ProviderCatalog.route(value.baseUrl, value.protocol, models = true))
            .header("User-Agent", "XCLAW/" + com.apk.claw.android.BuildConfig.VERSION_NAME)
        if (value.protocol == LlmProvider.ANTHROPIC) builder.header("x-api-key", value.apiKey).header("anthropic-version", "2023-06-01")
        else builder.header("Authorization", "Bearer ${value.apiKey}")
        probeButton.isEnabled = false; probeButton.text = getString(R.string.claude_probe_running)
        val request = client.newCall(builder.build()).also { probe = it }
        Thread {
            try {
                val models = request.execute().use { response ->
                    if (response.code in listOf(404, 405)) emptyList() else {
                        check(response.isSuccessful) { "HTTP ${response.code}" }
                        val json = Gson().fromJson(response.body?.string(), JsonObject::class.java)
                        json.getAsJsonArray("data")?.mapNotNull { it.asJsonObject.get("id")?.asString }
                            ?.filter { it.isNotBlank() }?.distinct().orEmpty()
                    }
                }
                runOnUiThread {
                    if (!isFinishing && generation == probeGeneration) {
                        if (models.isEmpty()) toast(getString(R.string.provider_no_models))
                        else {
                            model.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, models))
                            model.showDropDown()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { if (!isFinishing && generation == probeGeneration) toast(getString(R.string.claude_probe_failed,
                    if (e.message?.startsWith("HTTP ") == true) e.message else e.javaClass.simpleName)) }
            } finally {
                runOnUiThread { if (!isFinishing && generation == probeGeneration) resetProbeButton() }
            }
        }.start()
    }
    private fun cancelProbe() { probeGeneration++; probe?.cancel(); probe = null; if (::probeButton.isInitialized) resetProbeButton() }
    private fun resetProbeButton() { probeButton.isEnabled = true; probeButton.text = getString(R.string.claude_probe) }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { cancelProbe(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown(); super.onDestroy() }
}
