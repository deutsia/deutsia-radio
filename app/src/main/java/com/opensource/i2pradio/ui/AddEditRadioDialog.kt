package com.opensource.i2pradio.ui

import android.app.Dialog
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.fragment.app.DialogFragment
import coil.load
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.util.loadSecure
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.StreamRouter
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class AddEditRadioDialog : DialogFragment() {
    private lateinit var repository: RadioRepository
    private var stationToEdit: RadioStation? = null
    private var onSaveCallback: ((RadioStation) -> Unit)? = null
    private var selectedImageUri: Uri? = null

    private var coverArtPreview: ImageView? = null
    private var coverArtPreviewCard: MaterialCardView? = null
    private var clearImageButton: MaterialButton? = null
    private var coverArtInput: TextInputEditText? = null

    // Custom proxy fields
    private var customProxyContainer: View? = null
    private var customProxyProtocolInput: AutoCompleteTextView? = null
    private var proxyUsernameInput: TextInputEditText? = null
    private var proxyPasswordInput: TextInputEditText? = null
    private var proxyAuthTypeInput: AutoCompleteTextView? = null
    private var advancedProxyContainer: View? = null
    private var proxyConnectionTimeoutInput: TextInputEditText? = null

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri -> importPickedImage(selectedUri) }
    }

    // The system photo picker (including GrapheneOS's) hands back a transient content:// URI
    // whose read grant can't be persisted via takePersistableUriPermission. Copy the bytes
    // into app-private storage up front so the cover survives app restarts.
    private fun importPickedImage(sourceUri: Uri) {
        val appContext = requireContext().applicationContext
        lifecycleScope.launch {
            val localUri = withContext(Dispatchers.IO) {
                try {
                    val bytes = appContext.contentResolver.openInputStream(sourceUri)
                        ?.use { it.readBytes() }
                        ?: return@withContext null
                    val ext = when (appContext.contentResolver.getType(sourceUri)?.lowercase()) {
                        "image/png" -> "png"
                        "image/jpeg", "image/jpg" -> "jpg"
                        "image/gif" -> "gif"
                        "image/webp" -> "webp"
                        else -> "img"
                    }
                    val dir = File(appContext.filesDir, "imported_covers").apply { mkdirs() }
                    val file = File(dir, "${UUID.randomUUID()}.$ext")
                    file.outputStream().use { it.write(bytes) }
                    Uri.fromFile(file).toString()
                } catch (_: Exception) {
                    null
                }
            }
            if (localUri != null) {
                selectedImageUri = Uri.parse(localUri)
                updateImagePreview(localUri)
            } else if (isAdded) {
                Toast.makeText(
                    requireContext(),
                    R.string.error_import_image_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    companion object {
        fun newInstance(station: RadioStation? = null): AddEditRadioDialog {
            val dialog = AddEditRadioDialog()
            val args = Bundle()
            station?.let { args.putLong("station_id", it.id) }
            dialog.arguments = args
            return dialog
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        repository = RadioRepository(requireContext())

        val view = layoutInflater.inflate(R.layout.dialog_add_edit_radio, null)

        val nameInput = view.findViewById<TextInputEditText>(R.id.nameInput)
        val urlInput = view.findViewById<TextInputEditText>(R.id.urlInput)
        val genreInput = view.findViewById<AutoCompleteTextView>(R.id.genreInput)
        val proxyTypeInput = view.findViewById<AutoCompleteTextView>(R.id.proxyTypeInput)
        val proxySettingsContainer = view.findViewById<View>(R.id.proxySettingsContainer)
        val embeddedTorInfoContainer = view.findViewById<View>(R.id.embeddedTorInfoContainer)
        val proxyHostInput = view.findViewById<TextInputEditText>(R.id.proxyHostInput)
        val proxyPortInput = view.findViewById<TextInputEditText>(R.id.proxyPortInput)
        coverArtInput = view.findViewById(R.id.coverArtInput)
        val pickImageButton = view.findViewById<MaterialButton>(R.id.pickImageButton)
        clearImageButton = view.findViewById(R.id.clearImageButton)
        coverArtPreview = view.findViewById(R.id.coverArtPreview)
        coverArtPreviewCard = view.findViewById(R.id.coverArtPreviewCard)

        // Check if embedded Tor is enabled
        val isEmbeddedTorEnabled = PreferencesHelper.isEmbeddedTorEnabled(requireContext())

        // Setup genre dropdown with autocomplete - users can type custom genres or pick from list
        genreInput.threshold = 1
        val genres = arrayOf(
            getString(R.string.genre_alternative),
            getString(R.string.genre_ambient),
            getString(R.string.genre_blues),
            getString(R.string.genre_christian),
            getString(R.string.genre_classical),
            getString(R.string.genre_comedy),
            getString(R.string.genre_country),
            getString(R.string.genre_dance),
            getString(R.string.genre_edm),
            getString(R.string.genre_electronic),
            getString(R.string.genre_folk),
            getString(R.string.genre_funk),
            getString(R.string.genre_gospel),
            getString(R.string.genre_hip_hop),
            getString(R.string.genre_indie),
            getString(R.string.genre_jazz),
            getString(R.string.genre_k_pop),
            getString(R.string.genre_latin),
            getString(R.string.genre_lo_fi),
            getString(R.string.genre_metal),
            getString(R.string.genre_news),
            getString(R.string.genre_oldies),
            getString(R.string.genre_pop),
            getString(R.string.genre_punk),
            getString(R.string.genre_r_and_b),
            getString(R.string.genre_reggae),
            getString(R.string.genre_rock),
            getString(R.string.genre_soul),
            getString(R.string.genre_sports),
            getString(R.string.genre_talk),
            getString(R.string.genre_world),
            getString(R.string.genre_other)
        )
        val genreAdapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_text, genres)
        genreInput.setAdapter(genreAdapter)
        genreInput.setText(getString(R.string.genre_other), false)

        // Setup proxy type dropdown
        val proxyTypes = arrayOf(getString(R.string.default_proxy_none), getString(R.string.default_proxy_i2p), getString(R.string.default_proxy_tor), getString(R.string.default_proxy_custom))
        val proxyTypeAdapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_text, proxyTypes)
        proxyTypeInput.setAdapter(proxyTypeAdapter)
        proxyTypeInput.setText(getString(R.string.default_proxy_none), false)

        // Initialize custom proxy fields
        customProxyContainer = view.findViewById(R.id.customProxyContainer)
        customProxyProtocolInput = view.findViewById(R.id.customProxyProtocolInput)
        proxyUsernameInput = view.findViewById(R.id.proxyUsernameInput)
        proxyPasswordInput = view.findViewById(R.id.proxyPasswordInput)
        proxyAuthTypeInput = view.findViewById(R.id.proxyAuthTypeInput)
        advancedProxyContainer = view.findViewById(R.id.advancedProxyContainer)
        proxyConnectionTimeoutInput = view.findViewById(R.id.proxyConnectionTimeoutInput)

        // Setup custom proxy protocol dropdown
        val protocols = arrayOf(
            getString(R.string.default_protocol_http),
            getString(R.string.default_protocol_https),
            getString(R.string.default_protocol_socks4),
            getString(R.string.default_protocol_socks5)
        )
        val protocolAdapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_text, protocols)
        customProxyProtocolInput?.setAdapter(protocolAdapter)
        customProxyProtocolInput?.setText(getString(R.string.default_protocol_http), false)

        // Setup auth type dropdown, in the order of ProxyAuthType
        val authTypes = arrayOf(
            getString(R.string.default_proxy_none),
            getString(R.string.default_auth_basic),
            getString(R.string.default_auth_digest)
        )
        val authTypeAdapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_text, authTypes)
        proxyAuthTypeInput?.setAdapter(authTypeAdapter)
        proxyAuthTypeInput?.setText(getString(R.string.default_proxy_none), false)

        fun showFieldsFor(proxyTypeText: String) {
            val custom = proxyTypeText == getString(R.string.default_proxy_custom)
            val integratedTor = proxyTypeText == getString(R.string.default_proxy_tor) && isEmbeddedTorEnabled
            val none = proxyTypeText == getString(R.string.default_proxy_none)
            embeddedTorInfoContainer?.visibility = if (integratedTor) View.VISIBLE else View.GONE
            proxySettingsContainer.visibility = if (none || integratedTor) View.GONE else View.VISIBLE
            customProxyContainer?.visibility = if (custom) View.VISIBLE else View.GONE
        }

        // Toggle proxy settings visibility based on proxy type selection
        proxyTypeInput.setOnItemClickListener { _, _, position, _ ->
            val selectedType = proxyTypes[position]
            showFieldsFor(selectedType)
            when {
                selectedType == getString(R.string.default_proxy_none) -> Unit
                selectedType == getString(R.string.default_proxy_tor) && isEmbeddedTorEnabled -> Unit
                selectedType == getString(R.string.default_proxy_custom) -> {
                    // Set default values for custom proxy
                    proxyHostInput.setText("")
                    proxyPortInput.setText(getString(R.string.default_port_8080))
                    customProxyProtocolInput?.setText(getString(R.string.default_protocol_http), false)
                    proxyAuthTypeInput?.setText(getString(R.string.default_proxy_none), false)
                    proxyConnectionTimeoutInput?.setText(getString(R.string.default_timeout_30))
                }
                else -> {
                    // Presets for I2P, or for Tor when embedded Tor is disabled
                    val proxyType = ProxyType.fromString(selectedType)
                    proxyHostInput.setText(proxyType.getDefaultHost())
                    proxyPortInput.setText(proxyType.getDefaultPort().toString())
                }
            }
        }

        // Image picker button
        pickImageButton.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        // Clear image button
        clearImageButton?.setOnClickListener {
            selectedImageUri = null
            coverArtInput?.setText("")
            coverArtPreviewCard?.visibility = View.GONE
            clearImageButton?.visibility = View.GONE
        }

        // Load station data if editing
        val stationId = arguments?.getLong("station_id", -1L) ?: -1L
        if (stationId != -1L) {
            lifecycleScope.launch(Dispatchers.Main) {
                val station = repository.getStationById(stationId)
                station?.let {
                    stationToEdit = it
                    nameInput.setText(it.name)
                    urlInput.setText(it.streamUrl)
                    genreInput.setText(it.genre, false)

                    // Set proxy type dropdown
                    val proxyType = it.getProxyTypeEnum()
                    val proxyTypeDisplay = when (proxyType) {
                        ProxyType.I2P -> getString(R.string.default_proxy_i2p)
                        ProxyType.TOR -> getString(R.string.default_proxy_tor)
                        ProxyType.CUSTOM -> getString(R.string.default_proxy_custom)
                        ProxyType.NONE -> getString(R.string.default_proxy_none)
                    }
                    proxyTypeInput.setText(proxyTypeDisplay, false)

                    // Show proxy settings if using a proxy
                    if (it.useProxy && proxyType != ProxyType.NONE) {
                        if (proxyType == ProxyType.TOR && isEmbeddedTorEnabled) {
                            // Show embedded Tor info for Tor stations when embedded Tor is enabled
                            embeddedTorInfoContainer?.visibility = View.VISIBLE
                            proxySettingsContainer.visibility = View.GONE
                            customProxyContainer?.visibility = View.GONE
                        } else if (proxyType == ProxyType.CUSTOM) {
                            // Show custom proxy settings
                            proxySettingsContainer.visibility = View.VISIBLE
                            customProxyContainer?.visibility = View.VISIBLE
                            embeddedTorInfoContainer?.visibility = View.GONE
                            proxyHostInput.setText(it.proxyHost)
                            proxyPortInput.setText(it.proxyPort.toString())

                            // Load custom proxy fields
                            customProxyProtocolInput?.setText(it.customProxyProtocol, false)
                            proxyUsernameInput?.setText(it.proxyUsername)
                            // Decrypt password for display
                            val decryptedPassword = RadioStationPasswordHelper.getDecryptedPassword(requireContext(), it)
                            proxyPasswordInput?.setText(decryptedPassword)
                            proxyAuthTypeInput?.setText(authTypes[it.getProxyAuthTypeEnum().ordinal], false)
                            proxyConnectionTimeoutInput?.setText(it.proxyConnectionTimeout.toString())
                        } else {
                            // Show basic proxy settings for I2P or manual Tor
                            proxySettingsContainer.visibility = View.VISIBLE
                            customProxyContainer?.visibility = View.GONE
                            embeddedTorInfoContainer?.visibility = View.GONE
                            proxyHostInput.setText(it.proxyHost)
                            proxyPortInput.setText(it.proxyPort.toString())
                        }
                    }

                    it.coverArtUri?.let { uri ->
                        coverArtInput?.setText(uri)
                        updateImagePreview(uri)
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (stationId == -1L) getString(R.string.dialog_add_station) else getString(R.string.dialog_edit_station))
            .setView(view)
            .setPositiveButton(getString(R.string.button_save), null)
            .setNegativeButton(getString(R.string.button_cancel), null)
            .create()

        // Set here, not in the builder: that one closes the dialog whatever happens.
        dialog.setOnShowListener {
            // After a rotation the texts are restored, but not which fields are visible.
            showFieldsFor(proxyTypeInput.text.toString())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener save@{
                // The station to edit is still being loaded. Saving would add a copy of it.
                if (stationId != -1L && stationToEdit == null) return@save
                val name = nameInput.text.toString()
                val url = urlInput.text.toString()
                val genre = genreInput.text.toString().ifEmpty { "Other" }

                // Get proxy type from dropdown
                val proxyTypeText = proxyTypeInput.text.toString()
                val proxyType = when (proxyTypeText) {
                    getString(R.string.default_proxy_i2p) -> ProxyType.I2P
                    getString(R.string.default_proxy_tor) -> ProxyType.TOR
                    getString(R.string.default_proxy_custom) -> ProxyType.CUSTOM
                    else -> ProxyType.NONE
                }
                val useProxy = proxyType != ProxyType.NONE
                var proxyHost = if (useProxy) proxyHostInput.text.toString().trim() else ""
                var proxyPort = if (useProxy) proxyPortInput.text.toString().toIntOrNull() ?: proxyType.getDefaultPort() else proxyType.getDefaultPort()
                if (proxyType == ProxyType.TOR &&
                    (isEmbeddedTorEnabled || StreamRouter.isI2PPreset(proxyHost, proxyPort))
                ) {
                    // With Tor integration on the fields are hidden and hold the I2P
                    // preset from the layout. Keep what the station had, if anything.
                    val saved = stationToEdit?.takeIf {
                        it.getProxyTypeEnum() == ProxyType.TOR && it.proxyHost.isNotBlank() &&
                            it.proxyPort in 1..65535 && !StreamRouter.isI2PPreset(it.proxyHost, it.proxyPort)
                    }
                    proxyHost = saved?.proxyHost ?: ProxyType.TOR.getDefaultHost()
                    proxyPort = saved?.proxyPort ?: ProxyType.TOR.getDefaultPort()
                }
                if (proxyType == ProxyType.CUSTOM) {
                    // Without these the station could never be played.
                    proxyHostInput.error = if (proxyHost.isEmpty()) getString(R.string.error_proxy_host_required) else null
                    proxyPortInput.error = if (proxyPort !in 1..65535) getString(R.string.error_proxy_port_invalid) else null
                    val invalid = listOf(proxyHostInput, proxyPortInput).firstOrNull { it.error != null }
                    if (invalid != null) {
                        invalid.requestFocus()
                        return@save
                    }
                }

                // Get custom proxy fields
                val customProxyProtocol = if (proxyType == ProxyType.CUSTOM) {
                    customProxyProtocolInput?.text.toString().uppercase()
                } else {
                    ProxyProtocol.HTTP.name
                }
                val proxyUsername = if (proxyType == ProxyType.CUSTOM) {
                    proxyUsernameInput?.text.toString()
                } else {
                    ""
                }
                val proxyPassword = if (proxyType == ProxyType.CUSTOM) {
                    proxyPasswordInput?.text.toString()
                } else {
                    ""
                }
                val proxyAuthType = if (proxyType == ProxyType.CUSTOM) {
                    ProxyAuthType.fromString(proxyAuthTypeInput?.text?.toString()).name
                } else {
                    ProxyAuthType.NONE.name
                }
                val proxyConnectionTimeout = if (proxyType == ProxyType.CUSTOM) {
                    proxyConnectionTimeoutInput?.text.toString().toIntOrNull() ?: 30
                } else {
                    30
                }

                // Prefer local image over URL
                val coverArt = selectedImageUri?.toString()
                    ?: coverArtInput?.text.toString().ifEmpty { null }

                if (name.isNotEmpty() && url.isNotEmpty()) {
                    // Create station without password first
                    var station = RadioStation(
                        id = stationToEdit?.id ?: 0,
                        name = name,
                        streamUrl = url,
                        genre = genre,
                        useProxy = useProxy,
                        proxyType = proxyType.name,
                        proxyHost = proxyHost,
                        proxyPort = proxyPort,
                        coverArtUri = coverArt,
                        isPreset = stationToEdit?.isPreset ?: false,
                        // Preserve stateful fields on edit so changing a station's details
                        // doesn't wipe its liked state, added time, or custom sort position.
                        isLiked = stationToEdit?.isLiked ?: false,
                        addedTimestamp = stationToEdit?.addedTimestamp ?: System.currentTimeMillis(),
                        lastPlayedAt = stationToEdit?.lastPlayedAt ?: 0L,
                        displayOrder = stationToEdit?.displayOrder ?: 0,
                        // Preserve existing fields for RadioBrowser stations
                        source = stationToEdit?.source ?: com.opensource.i2pradio.data.StationSource.USER.name,
                        radioBrowserUuid = stationToEdit?.radioBrowserUuid,
                        lastVerified = stationToEdit?.lastVerified ?: 0L,
                        cachedAt = stationToEdit?.cachedAt ?: 0L,
                        bitrate = stationToEdit?.bitrate ?: 0,
                        codec = stationToEdit?.codec ?: "",
                        // These describe the stream itself, so another address voids them.
                        hlsHint = stationToEdit?.takeIf { it.streamUrl == url }?.hlsHint ?: false,
                        codecHint = stationToEdit?.takeIf { it.streamUrl == url }?.codecHint ?: "",
                        country = stationToEdit?.country ?: "",
                        countryCode = stationToEdit?.countryCode ?: "",
                        homepage = stationToEdit?.homepage ?: "",
                        // Custom proxy fields (password will be encrypted below)
                        customProxyProtocol = customProxyProtocol,
                        proxyUsername = proxyUsername,
                        proxyPassword = "",  // Will be set below with encryption
                        proxyAuthType = proxyAuthType,
                        proxyConnectionTimeout = proxyConnectionTimeout
                    )

                    // Encrypt password before storing
                    station = RadioStationPasswordHelper.withNewPassword(requireContext(), station, proxyPassword)

                    val isNew = stationToEdit == null
                    // Not in this dialog's scope: the dialog closes now.
                    appScope.launch {
                        if (isNew) {
                            repository.insertStation(station)
                        } else {
                            repository.updateStation(station)
                        }
                    }

                    ViewModelProvider(requireActivity())[RadioViewModel::class.java].onStationEdited(station)
                    onSaveCallback?.invoke(station)
                }
                dialog.dismiss()
            }
        }
        return dialog
    }

    private fun updateImagePreview(uri: String) {
        // loadSecure picks the route: Tor or nothing for the logos of Tor and I2P stations.
        // Local content URIs (file://, content://) bypass the proxy automatically.
        coverArtPreview?.loadSecure(uri, isHiddenStation = stationToEdit?.isHiddenService() ?: true) {
            crossfade(true)
            error(R.drawable.ic_radio)
        }
        coverArtPreviewCard?.visibility = View.VISIBLE
        clearImageButton?.visibility = View.VISIBLE
    }

    fun setOnSaveCallback(callback: (RadioStation) -> Unit) {
        onSaveCallback = callback
    }
}
