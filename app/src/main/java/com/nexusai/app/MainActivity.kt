
package com.nexusai.app

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.provider.MediaStore
import android.provider.CalendarContract
import android.widget.Toast
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// NEXUS AI COLORS

private val NexusNavy = Color(0xFF070B1D)
private val NexusPanel = Color(0xFF111A35)
private val NexusBlue = Color(0xFF397BFF)
private val NexusCyan = Color(0xFF48E0FF)
private val NexusPurple = Color(0xFF9B55FF)
private val LightBackground = Color(0xFFF1F5FF)
private val LightPanel = Color.White
private val InkBlue = Color(0xFF142746)

private const val PREFS_NAME = "nexus_local_data"
private const val KEY_CHAT = "chat_messages"
private const val KEY_CHAT_HISTORY = "chat_conversations_v1"
private const val CHAT_IMAGE_FILE_MARKER = "NEXUS_IMAGE_FILE:"

private fun saveGeneratedChatImage(context: Context, base64: String): String {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    require(bytes.isNotEmpty() && bytes.size <= 6_000_000) { "Invalid generated image" }
    val directory = java.io.File(context.filesDir, "generated_chat_images")
    if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("Could not save generated image")
    val file = java.io.File(directory, "nexus_image_${System.currentTimeMillis()}.jpg")
    file.writeBytes(bytes)
    return file.absolutePath
}
private const val KEY_NOTES = "notes"
private const val KEY_SCRIPTS = "saved_scripts"
private const val KEY_MEMORIES = "nexus_smart_memories"
private const val KEY_ALIAS = "NEXUS_AI_ENCRYPTION_KEY"

private const val BACKEND_URL =
    BuildConfig.BACKEND_BASE_URL + "/chat"

// MAIN ACTIVITY

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            NexusRoot()
        }
    }
}

// ENCRYPTION

private fun getEncryptionKey(): SecretKey {

    val keyStore = KeyStore.getInstance("AndroidKeyStore")
    keyStore.load(null)

    val existing = keyStore.getKey(KEY_ALIAS, null)

    if (existing != null) {
        return existing as SecretKey
    }

    val generator = KeyGenerator.getInstance(
        KeyProperties.KEY_ALGORITHM_AES,
        "AndroidKeyStore"
    )

    val spec = KeyGenParameterSpec.Builder(
        KEY_ALIAS,
        KeyProperties.PURPOSE_ENCRYPT or
            KeyProperties.PURPOSE_DECRYPT
    )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(
            KeyProperties.ENCRYPTION_PADDING_NONE
        )
        .setKeySize(256)
        .build()

    generator.init(spec)

    return generator.generateKey()
}

internal fun encryptData(value: String): String {

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")

    cipher.init(
        Cipher.ENCRYPT_MODE,
        getEncryptionKey()
    )

    val encrypted = cipher.doFinal(
        value.toByteArray(Charsets.UTF_8)
    )

    return Base64.encodeToString(
        cipher.iv + encrypted,
        Base64.NO_WRAP
    )
}

internal fun decryptData(value: String): String {

    val combined = Base64.decode(
        value,
        Base64.NO_WRAP
    )

    require(combined.size >= 28) {
        "Invalid encrypted data"
    }

    val iv = combined.copyOfRange(0, 12)

    val encrypted = combined.copyOfRange(
        12,
        combined.size
    )

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")

    cipher.init(
        Cipher.DECRYPT_MODE,
        getEncryptionKey(),
        GCMParameterSpec(128, iv)
    )

    return String(
        cipher.doFinal(encrypted),
        Charsets.UTF_8
    )
}

// ENCRYPTED LOCAL STORAGE

private fun readStringList(
    context: Context,
    key: String,
    fallback: List<String> = emptyList()
): List<String> {

    val prefs = context.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    val raw = prefs.getString(key, null)
        ?: return fallback

    return try {

        val array = JSONArray(decryptData(raw))

        List(array.length()) {
            array.optString(it)
        }

    } catch (_: Exception) {

        // Backward compatibility with old unencrypted data.

        try {

            val array = JSONArray(raw)

            val oldData = List(array.length()) {
                array.optString(it)
            }

            writeStringList(
                context,
                key,
                oldData
            )

            oldData

        } catch (_: Exception) {

            fallback
        }
    }
}

private fun writeStringList(
    context: Context,
    key: String,
    values: List<String>
) {

    try {

        val array = JSONArray()

        values.forEach {
            array.put(it)
        }

        val encrypted = encryptData(array.toString())

        context.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )
            .edit()
            .putString(key, encrypted)
            .apply()

    } catch (_: Exception) {
        // Preserve existing data if encryption fails.
    }
}

// CHAT HISTORY MODEL

private data class ChatConversation(
    val id: String,
    val title: String,
    val messages: List<String>,
    val updatedAt: Long
)

private fun createChatTitle(messages: List<String>): String {
    val firstUserMessage = messages.firstOrNull {
        it.startsWith("ඔබ: ") || it.startsWith("You: ")
    }?.removePrefix("ඔබ: ")?.removePrefix("You: ")?.trim().orEmpty()

    if (firstUserMessage.isBlank()) return "නව සංවාදය"

    return if (firstUserMessage.length > 42) {
        firstUserMessage.take(42).trimEnd() + "…"
    } else {
        firstUserMessage
    }
}

private fun loadChatConversations(context: Context): List<ChatConversation> {
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val encryptedHistory = prefs.getString(KEY_CHAT_HISTORY, null)

    if (!encryptedHistory.isNullOrBlank()) {
        try {
            val array = JSONArray(decryptData(encryptedHistory))
            val conversations = mutableListOf<ChatConversation>()

            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val messagesArray = item.optJSONArray("messages") ?: JSONArray()
                val messages = List(messagesArray.length()) {
                    messagesArray.optString(it)
                }

                if (messages.isNotEmpty()) {
                    conversations.add(
                        ChatConversation(
                            id = item.optString("id").ifBlank {
                                java.util.UUID.randomUUID().toString()
                            },
                            title = item.optString("title").ifBlank {
                                createChatTitle(messages)
                            },
                            messages = messages,
                            updatedAt = item.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )
                }
            }

            if (conversations.isNotEmpty()) {
                return conversations.sortedByDescending { it.updatedAt }
            }
        } catch (_: Exception) {
            // Fall back to the previous single-chat storage without deleting it.
        }
    }

    // One-time migration: preserve the existing conversation as the first history item.
    val oldMessages = readStringList(context, KEY_CHAT).ifEmpty {
        listOf("NEXUS AI වෙත සාදරයෙන් පිළිගනිමු! 💙")
    }

    return listOf(
        ChatConversation(
            id = java.util.UUID.randomUUID().toString(),
            title = createChatTitle(oldMessages),
            messages = oldMessages,
            updatedAt = System.currentTimeMillis()
        )
    )
}

private fun saveChatConversations(
    context: Context,
    conversations: List<ChatConversation>
) {
    try {
        val array = JSONArray()

        conversations.forEach { conversation ->
            val messages = JSONArray()
            conversation.messages.forEach { messages.put(it) }

            array.put(
                JSONObject()
                    .put("id", conversation.id)
                    .put("title", conversation.title)
                    .put("updatedAt", conversation.updatedAt)
                    .put("messages", messages)
            )
        }

        val encrypted = encryptData(array.toString())
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CHAT_HISTORY, encrypted)
            .apply()
    } catch (_: Exception) {
        // Keep the last successfully saved encrypted conversation history.
    }
}

// NAVIGATION

private enum class Tab {
    CHAT,
    CREATE,
    NOTES,
    SAVED,
    MEMORY,
    TOOLS,
    PROGRESS,
    SETTINGS
}

// MAIN APP

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NexusApp(accessToken: String, onLogout: () -> Unit) {

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var themeMode by remember {
        mutableStateOf(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("nexus_theme_mode", null)
                ?: if (
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getBoolean("nexus_dark_theme", true)
                ) "dark" else "light"
        )
    }

    val systemDark = isSystemInDarkTheme()
    val dark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }

    LaunchedEffect(themeMode, systemDark) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("nexus_theme_mode", themeMode)
            .putBoolean("nexus_dark_theme", dark)
            .apply()
    }

    var sinhala by remember {
        mutableStateOf(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean("nexus_sinhala_language", true)
        )
    }

    LaunchedEffect(sinhala) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("nexus_sinhala_language", sinhala)
            .apply()
    }

    var tab by remember {
        mutableStateOf(Tab.CHAT)
    }

    var voiceEngineEnabled by remember {
        mutableStateOf(false)
    }

    var voicePermissionDenied by remember {
        mutableStateOf(false)
    }

    // MICROPHONE PERMISSION

    val microphonePermissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->

            if (granted) {

                try {

                    val serviceIntent = Intent(
                        context,
                        NexusVoiceService::class.java
                    ).apply {
                        action = NexusVoiceService.ACTION_START
                        putExtra(
                            NexusVoiceService.EXTRA_LANGUAGE,
                            if (sinhala) "si-LK" else "en-US"
                        )
                    }

                    ContextCompat.startForegroundService(
                        context,
                        serviceIntent
                    )

                    voiceEngineEnabled = true
                    voicePermissionDenied = false

                } catch (e: Exception) {

                    voiceEngineEnabled = false

                    Toast.makeText(
                        context,
                        "Voice Engine Error: ${e.localizedMessage}",
                        Toast.LENGTH_LONG
                    ).show()
                }

            } else {

                voiceEngineEnabled = false
                voicePermissionDenied = true

                Toast.makeText(
                    context,
                    "Microphone permission required.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    // VOICE ENGINE CONTROL

    fun startVoiceEngine() {

        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {

            try {

                val serviceIntent = Intent(
                    context,
                    NexusVoiceService::class.java
                ).apply {
                    action = NexusVoiceService.ACTION_START
                    putExtra(
                        NexusVoiceService.EXTRA_LANGUAGE,
                        if (sinhala) "si-LK" else "en-US"
                    )
                }

                ContextCompat.startForegroundService(
                    context,
                    serviceIntent
                )

                voiceEngineEnabled = true
                voicePermissionDenied = false

            } catch (e: Exception) {

                voiceEngineEnabled = false

                Toast.makeText(
                    context,
                    "Voice Error: ${e.localizedMessage}",
                    Toast.LENGTH_LONG
                ).show()
            }

        } else {

            microphonePermissionLauncher.launch(
                Manifest.permission.RECORD_AUDIO
            )
        }
    }

    fun stopVoiceEngine() {

        val stopIntent = Intent(
            context,
            NexusVoiceService::class.java
        ).apply {
            action = NexusVoiceService.ACTION_STOP
        }

        try {
            context.startService(stopIntent)
        } catch (_: Exception) {
            context.stopService(
                Intent(context, NexusVoiceService::class.java)
            )
        }

        voiceEngineEnabled = false
    }

    // LOCAL DATA

    val notes = remember {
        mutableStateListOf<String>().apply {
            addAll(readStringList(context, KEY_NOTES))
        }
    }

    val savedScripts = remember {
        mutableStateListOf<String>().apply {
            addAll(readStringList(context, KEY_SCRIPTS))
        }
    }

    val memories = remember {
        mutableStateListOf<String>().apply {
            addAll(readStringList(context, KEY_MEMORIES))
        }
    }

    val pendingMemories = remember {
        mutableStateListOf<String>()
    }

    var memoryText by remember {
        mutableStateOf("")
    }

    var noteText by remember {
        mutableStateOf("")
    }

    var imagePrompt by remember { mutableStateOf("") }
    var referenceImageBase64 by remember { mutableStateOf<String?>(null) }
    var referenceImagePayloads by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var referenceImagePreview by remember { mutableStateOf<Bitmap?>(null) }
    var imageAspectRatio by remember { mutableStateOf("1:1") }
    var imageQuality by remember { mutableStateOf("high") }
    var chatImageMode by remember { mutableStateOf(false) }
    var isGeneratingImage by remember { mutableStateOf(false) }
    var generatedImage by remember { mutableStateOf<Bitmap?>(null) }
    var imageGenerationMessage by remember { mutableStateOf("") }
    var imageUsage by remember { mutableStateOf<JSONObject?>(null) }
    var isLoadingImageUsage by remember { mutableStateOf(false) }
    var imageUsageError by remember { mutableStateOf("") }
    var lastGeneratedPrompt by remember { mutableStateOf("") }
    var lastGeneratedRatio by remember { mutableStateOf("1:1") }
    var lastGeneratedQuality by remember { mutableStateOf("high") }
    val imageHistory = remember { mutableStateListOf<String>().apply { addAll(readStringList(context, "nexus_image_history")) } }

    var calendarEventTitle by remember {
        mutableStateOf("")
    }


    var chatReferenceImages by remember { mutableStateOf<List<Triple<String, String, Bitmap>>>(emptyList()) }

    var prompt by remember {
        mutableStateOf("")
    }

    var isSending by remember {
        mutableStateOf(false)
    }

    var chatHistory by remember {
        mutableStateOf(loadChatConversations(context))
    }

    var currentChatId by remember {
        mutableStateOf(chatHistory.first().id)
    }

    var chatMessages by remember {
        mutableStateOf(chatHistory.first().messages)
    }

    var showChatHistory by remember {
        mutableStateOf(false)
    }

    val chatState = rememberLazyListState()

    val chatReferencePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                try {
                    val encodedImages = withContext(Dispatchers.IO) {
                        uris.take(3).map { uri ->
                            val original = context.contentResolver.openInputStream(uri)?.use {
                                BitmapFactory.decodeStream(it)
                            } ?: throw IllegalStateException("Could not read selected image")
                            val scale = minOf(510f / original.width, 510f / original.height, 1f)
                            val resized = if (scale < 1f) Bitmap.createScaledBitmap(
                                original, (original.width * scale).toInt().coerceAtLeast(1),
                                (original.height * scale).toInt().coerceAtLeast(1), true
                            ) else original
                            val imageFormat = if (original.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                            val imageMimeType = if (imageFormat == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg"
                            val bytes = java.io.ByteArrayOutputStream().use { output ->
                                if (imageFormat == Bitmap.CompressFormat.PNG) resized.compress(imageFormat, 100, output)
                                else resized.compress(imageFormat, 76, output)
                                output.toByteArray()
                            }
                            if (bytes.size > 800_000) throw IllegalStateException("Each reference image must be under 800 KB after compression")
                            Triple(Base64.encodeToString(bytes, Base64.NO_WRAP), imageMimeType, resized)
                        }
                    }
                    chatReferenceImages = encodedImages
                    if (uris.size > 3) Toast.makeText(context, if (sinhala) "පළමු රූප 3 පමණක් අමුණා ඇත" else "Only the first 3 reference images were attached", Toast.LENGTH_LONG).show()
                } catch (error: Exception) {
                    Toast.makeText(context, "Image attach failed: ${error.localizedMessage ?: "Unknown error"}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // SAVE THE ACTIVE CHAT AND THE ENCRYPTED CHAT HISTORY

    LaunchedEffect(chatMessages, currentChatId) {
        val activeConversation = ChatConversation(
            id = currentChatId,
            title = createChatTitle(chatMessages),
            messages = chatMessages,
            updatedAt = System.currentTimeMillis()
        )

        chatHistory = (
            chatHistory.filterNot { it.id == currentChatId } + activeConversation
        ).sortedByDescending { it.updatedAt }

        // Keep the legacy active-chat key for backward compatibility.
        writeStringList(context, KEY_CHAT, chatMessages)

        if (chatMessages.isNotEmpty()) {
            chatState.animateScrollToItem(chatMessages.lastIndex)
        }
    }

    LaunchedEffect(chatHistory) {
        saveChatConversations(context, chatHistory)
    }

    LaunchedEffect(notes.toList()) {
        writeStringList(
            context,
            KEY_NOTES,
            notes.toList()
        )
    }

    LaunchedEffect(savedScripts.toList()) {
        writeStringList(
            context,
            KEY_SCRIPTS,
            savedScripts.toList()
        )
    }

    LaunchedEffect(memories.toList()) {
        writeStringList(
            context,
            KEY_MEMORIES,
            memories.toList()
        )
    }

    // THEME

    val colors = if (dark) {

        darkColorScheme(
            primary = NexusBlue,
            onPrimary = Color.White,
            secondary = NexusPurple,
            onSecondary = Color.White,
            tertiary = NexusCyan,
            background = NexusNavy,
            onBackground = Color.White,
            surface = NexusPanel,
            onSurface = Color.White,
            surfaceVariant = Color(0xFF1B2A4B),
            onSurfaceVariant = Color(0xFFB8C9E8),
            outline = Color(0xFF42577C)
        )

    } else {

        lightColorScheme(
            primary = Color(0xFF1769D2),
            onPrimary = Color.White,
            secondary = NexusPurple,
            tertiary = Color(0xFF008DA8),
            background = LightBackground,
            onBackground = InkBlue,
            surface = LightPanel,
            onSurface = InkBlue,
            surfaceVariant = Color(0xFFE2ECFF),
            onSurfaceVariant = Color(0xFF405675),
            outline = Color(0xFFB9C9E0)
        )
    }

    // VOICE INPUT

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->

        val spoken = result.data
            ?.getStringArrayListExtra(
                RecognizerIntent.EXTRA_RESULTS
            )
            ?.firstOrNull()

        if (!spoken.isNullOrBlank()) {

            when (tab) {

                Tab.NOTES -> noteText = spoken

                Tab.MEMORY -> memoryText = spoken

                else -> prompt = spoken
            }
        }
    }

    // CAMERA

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {

        Toast.makeText(
            context,
            if (sinhala)
                "Camera වෙතින් ආපසු පැමිණියා."
            else
                "Returned from Camera.",
            Toast.LENGTH_SHORT
        ).show()
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                try {
                    if (uris.size > 4) Toast.makeText(context, if (sinhala) "පළමු රූප 4 පමණක් යවනු ඇත" else "Only the first 4 reference images will be sent", Toast.LENGTH_LONG).show()
                    val selectedBitmaps = withContext(Dispatchers.IO) {
                        uris.take(4).mapNotNull { uri ->
                            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                        }.map { loaded ->
                            val scale = minOf(480f / loaded.width, 480f / loaded.height, 1f)
                            if (scale < 1f) Bitmap.createScaledBitmap(
                                loaded, (loaded.width * scale).toInt().coerceAtLeast(1),
                                (loaded.height * scale).toInt().coerceAtLeast(1), true
                            ) else loaded
                        }
                    }
                    if (selectedBitmaps.isEmpty()) throw IllegalStateException("Could not read selected images.")
                    // Keep a contact sheet for the preview only; send each reference separately
                    // because FLUX.2 Klein supports up to four distinct reference inputs.
                    val tileSize = 500
                    val gutter = 20
                    val columns = if (selectedBitmaps.size == 1) 1 else 2
                    val rows = (selectedBitmaps.size + columns - 1) / columns
                    val sheet = Bitmap.createBitmap(
                        columns * tileSize, rows * tileSize, Bitmap.Config.ARGB_8888
                    )
                    val canvas = android.graphics.Canvas(sheet)
                    canvas.drawColor(android.graphics.Color.BLACK)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
                    selectedBitmaps.forEachIndexed { index, bitmap ->
                        val col = index % columns
                        val row = index / columns
                        val areaLeft = col * tileSize + gutter / 2
                        val areaTop = row * tileSize + gutter / 2
                        val areaSize = tileSize - gutter
                        val scale = minOf(areaSize.toFloat() / bitmap.width, areaSize.toFloat() / bitmap.height)
                        val drawWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
                        val drawHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
                        val left = areaLeft + (areaSize - drawWidth) / 2
                        val top = areaTop + (areaSize - drawHeight) / 2
                        canvas.drawBitmap(bitmap, null, android.graphics.Rect(left, top, left + drawWidth, top + drawHeight), paint)
                    }
                    val separateReferencePayloads = selectedBitmaps.take(4).map { bitmap ->
                        val bytes = java.io.ByteArrayOutputStream().use { output ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output)
                            output.toByteArray()
                        }
                        if (bytes.size > 800_000) {
                            throw IllegalStateException("Each reference image must be under 800 KB after compression")
                        }
                        Base64.encodeToString(bytes, Base64.NO_WRAP) to "image/jpeg"
                    }
                    val encoded = java.io.ByteArrayOutputStream().use { output ->
                        sheet.compress(Bitmap.CompressFormat.JPEG, 82, output)
                        Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                    }
                    if (separateReferencePayloads.sumOf { it.first.length } > 7_500_000) {
                        throw IllegalStateException("Reference images are too large. Please choose fewer or smaller images.")
                    }
                    referenceImageBase64 = encoded
                    referenceImagePayloads = separateReferencePayloads
                    referenceImagePreview = sheet
                    imageGenerationMessage = if (sinhala) {
                        "${separateReferencePayloads.size} Reference රූප වෙන වෙනම සූදානම් (උපරිම 4)."
                    } else {
                        "${separateReferencePayloads.size} reference images ready separately (up to 4)."
                    }
                } catch (e: Exception) {
                    imageGenerationMessage = if (sinhala) "රූප කියවිය නොහැක: ${e.localizedMessage}" else "Could not read images: ${e.localizedMessage}"
                }
            }
        }
    }

    // COPY

    fun copyText(text: String) {

        val clipboard = context.getSystemService(
            Context.CLIPBOARD_SERVICE
        ) as ClipboardManager

        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                "NEXUS AI",
                text
            )
        )

        Toast.makeText(
            context,
            if (sinhala) "Copy කළා." else "Copied.",
            Toast.LENGTH_SHORT
        ).show()
    }



    // SAVE SCRIPT

    fun saveScript(text: String) {

        if (savedScripts.none { it == text }) {

            savedScripts.add(0, text)

            Toast.makeText(
                context,
                if (sinhala)
                    "පිළිතුර සුරැකුවා."
                else
                    "Script saved.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // SUGGEST MEMORY

    fun suggestMemory(text: String) {

        val clean = text
            .removePrefix("ඔබ: ")
            .removePrefix("You: ")
            .trim()

        if (
            clean.isNotBlank() &&
            memories.none { it == clean } &&
            pendingMemories.none { it == clean }
        ) {

            pendingMemories.add(clean)

            Toast.makeText(
                context,
                if (sinhala)
                    "මතක යෝජනාවක් සූදානම්. Memory Center එකෙන් අනුමත කරන්න."
                else
                    "Memory suggestion created. Approve it in Memory Center.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // APPROVE MEMORY

    fun approveMemory(text: String) {

        if (memories.none { it == text }) {

            if (memories.size >= 30) {

                Toast.makeText(
                    context,
                    if (sinhala)
                        "මතක සීමාව 30කි. පැරණි මතකයක් මකන්න."
                    else
                        "Memory limit reached. Delete an existing memory.",
                    Toast.LENGTH_LONG
                ).show()

                return
            }

            memories.add(0, text)

            Toast.makeText(
                context,
                if (sinhala)
                    "මතකය ආරක්ෂිතව සුරැකුවා."
                else
                    "Memory saved securely.",
                Toast.LENGTH_SHORT
            ).show()
        }

        pendingMemories.remove(text)
    }

    // NEW CHAT AND CHAT HISTORY

    fun startNewChat() {
        if (isSending) return

        val newConversation = ChatConversation(
            id = java.util.UUID.randomUUID().toString(),
            title = "නව සංවාදය",
            messages = listOf("NEXUS AI වෙත සාදරයෙන් පිළිගනිමු! 💙"),
            updatedAt = System.currentTimeMillis()
        )

        chatHistory = chatHistory + newConversation
        currentChatId = newConversation.id
        chatMessages = newConversation.messages
        prompt = ""
        showChatHistory = false
    }

    fun openChatConversation(conversation: ChatConversation) {
        if (isSending) return

        currentChatId = conversation.id
        chatMessages = conversation.messages
        prompt = ""
        showChatHistory = false
        tab = Tab.CHAT
    }

    // Convert a Gemini Image Director action into an actual FLUX request.
    suspend fun generateImageFromChatAction(
        imagePrompt: String,
        attachedReferences: List<Triple<String, String, Bitmap>>,
        locationReference: JSONObject?
    ): String {
        if (imagePrompt.isBlank()) throw IllegalStateException("Image prompt was empty.")
        if (imagePrompt.length > 1900) throw IllegalStateException("Image prompt exceeds the 1900 character limit.")

        return withContext(Dispatchers.IO) {
            val referenceImagesBase64 = JSONArray()
            val referenceImageMimeTypes = JSONArray()
            val referenceImageRoles = JSONArray()

            if (attachedReferences.isNotEmpty()) {
                attachedReferences.take(3).forEachIndexed { index, reference ->
                    referenceImagesBase64.put(reference.first)
                    referenceImageMimeTypes.put(reference.second)
                    referenceImageRoles.put(
                        when (index) {
                            0 -> "primary real-world landmark and layout reference"
                            1 -> "supporting architectural or geographic detail reference"
                            else -> "additional supporting visual reference"
                        }
                    )
                }
            } else {
                val researchedImage = locationReference?.optString("imageBase64").orEmpty()
                if (researchedImage.isNotBlank()) {
                    referenceImagesBase64.put(researchedImage)
                    referenceImageMimeTypes.put(locationReference?.optString("mimeType", "image/jpeg") ?: "image/jpeg")
                    referenceImageRoles.put("location research factual landmark reference")
                }
            }

            val connection = (URL(BuildConfig.BACKEND_BASE_URL + "/generate-image")
                .openConnection() as HttpURLConnection)
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 20000
                connection.readTimeout = 100000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty(
                    "Authorization",
                    "Bearer ${NexusAuthManager.refreshAccessToken(context, accessToken)}"
                )
                val qualityGuidance = when (imageQuality) {
                    "high" -> "High detail, intricate textures, refined lighting, carefully rendered details."
                    "cinematic" -> "Premium cinematic visual quality, dramatic professional lighting, rich composition, highly refined details."
                    else -> "Balanced clean image quality with clear subject and natural details."
                }
                val body = JSONObject()
                    .put("prompt", imagePrompt)
                    .put("aspectRatio", imageAspectRatio)
                    .put("qualityGuidance", qualityGuidance)
                    .put("quality", imageQuality)
                    .apply {
                        if (referenceImagesBase64.length() > 0) {
                            put("referenceImagesBase64", referenceImagesBase64)
                            put("referenceImageMimeTypes", referenceImageMimeTypes)
                            put("referenceImageRoles", referenceImageRoles)
                        }
                    }
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val error = try { JSONObject(responseText).optString("error") } catch (_: Exception) { "" }
                    throw IllegalStateException(error.ifBlank { "HTTP $code" })
                }
                val json = JSONObject(responseText)
                if (!json.optBoolean("success", false)) {
                    throw IllegalStateException(json.optString("error").ifBlank { "Image generation failed." })
                }
                json.optString("imageBase64").takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Image data was empty.")
            } finally {
                connection.disconnect()
            }
        }
    }

    // SEND CHAT

    fun sendMessage() {

        val userText = prompt.trim()

        if (userText.isEmpty() || isSending) return

        val previousHistory = chatMessages.toList()
        val memorySnapshot = memories.toList()
        val attachedReferenceImages = chatReferenceImages.toList()
        chatReferenceImages = emptyList()

        chatMessages = chatMessages +
            ((if (sinhala) "ඔබ: " else "You: ") + userText)

        prompt = ""
        isSending = true

        scope.launch {
            val backendResult = withContext(Dispatchers.IO) {
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(BACKEND_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 20000
                        // The backend may run Gemini and then Cloudflare FLUX before returning the chat response.
                        readTimeout = 150000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty(
                            "Authorization",
                            "Bearer ${NexusAuthManager.refreshAccessToken(context, accessToken)}"
                        )
                    }

                    val memoryArray = JSONArray()
                    memorySnapshot.take(30).forEach { memoryArray.put(it.take(500)) }

                    val historyArray = JSONArray()
                    previousHistory.takeLast(12).forEach { item ->
                        val isUser = item.startsWith("ඔබ: ") || item.startsWith("You: ")
                        // Do not send private local image paths back to the backend.
                        val text = item.substringBefore(CHAT_IMAGE_FILE_MARKER)
                            .removePrefix("ඔබ: ")
                            .removePrefix("You: ")
                            .trim()
                        historyArray.put(
                            JSONObject()
                                .put("role", if (isUser) "user" else "model")
                                .put("text", text)
                        )
                    }

                    val previousImageEditIntent = Regex("(?i)\\b(edit|change|modify|remove|add|replace|transform|retouch|make|create|style|enhance|improve|turn|upscale|brand|branding|logo|apply|overlay|put|place|this image|that image)\\b").containsMatchIn(userText) ||
                        listOf("මේ රූපය", "මේක", "මෙහි", "වෙනස්", "එකතු", "දාන්න", "අයින්", "ඉවත්", "කරන්න", "කරලා", "වගේ", "තව", "ලෝගෝ", "ලාංඡනය", "බ්‍රෑන්ඩ්", "බ්‍රෑන්ඩින්", "යොදන්න", "අලංකාර").any { userText.contains(it, ignoreCase = true) }
                    val previousImagePath = if (previousImageEditIntent) {
                        previousHistory.lastOrNull { it.contains(CHAT_IMAGE_FILE_MARKER) }
                            ?.substringAfter(CHAT_IMAGE_FILE_MARKER)?.trim().orEmpty()
                    } else ""
                    val previousImageBase64 = if (previousImagePath.isNotBlank()) {
                        val previousImageFile = java.io.File(previousImagePath)
                        if (previousImageFile.isFile && previousImageFile.length() > 0L) {
                            val original = BitmapFactory.decodeFile(previousImagePath)
                            if (original != null) {
                                val scale = minOf(510f / original.width, 510f / original.height, 1f)
                                val resized = if (scale < 1f) Bitmap.createScaledBitmap(
                                    original, (original.width * scale).toInt().coerceAtLeast(1),
                                    (original.height * scale).toInt().coerceAtLeast(1), true
                                ) else original
                                java.io.ByteArrayOutputStream().use { output ->
                                    resized.compress(Bitmap.CompressFormat.JPEG, 72, output)
                                    val bytes = output.toByteArray()
                                    if (bytes.size <= 700_000) Base64.encodeToString(bytes, Base64.NO_WRAP) else null
                                }
                            } else null
                        } else null
                    } else null
                    val baseImageBase64 = previousImageBase64
                    val referenceImageArray = JSONArray()
                    attachedReferenceImages.forEach { (encoded, mimeType, _) ->
                        referenceImageArray.put(JSONObject().put("base64", encoded).put("mimeType", mimeType))
                    }

                    val bodyJson = JSONObject()
                        .put("message", userText)
                        .put("memory", memoryArray)
                        .put("history", historyArray)
                        .put("imageAspectRatio", imageAspectRatio)
                        .put("imageQuality", imageQuality)
                    if (!baseImageBase64.isNullOrBlank()) {
                        bodyJson.put("baseImageBase64", baseImageBase64)
                        bodyJson.put("baseImageMimeType", "image/jpeg")
                    }
                    if (referenceImageArray.length() > 0) {
                        bodyJson.put("referenceImages", referenceImageArray)
                    }
                    val body = bodyJson.toString()

                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

                    if (code in 200..299) {
                        try {
                            JSONObject(response)
                        } catch (_: Exception) {
                            JSONObject().put(
                                "reply",
                                response.ifBlank { "AI වෙතින් වලංගු පිළිතුරක් ලැබුණේ නැහැ." }
                            )
                        }
                    } else {
                        JSONObject().put("reply", "AI සේවාවේ දෝෂයක්: $code\n$response")
                    }
                } catch (e: Exception) {
                    JSONObject().put(
                        "reply",
                        "සම්බන්ධතාවය අසාර්ථකයි: " +
                            (e.localizedMessage ?: "නොදන්නා දෝෂයක්")
                    )
                } finally {
                    connection?.disconnect()
                }
            }

            val rawReply = backendResult.optString("reply", backendResult.optString("response", ""))
            val actionStart = rawReply.indexOf("[[NEXUS_IMAGE_REQUEST]]")
            val actionEndMarker = "[[/NEXUS_IMAGE_REQUEST]]"
            val actionEnd = if (actionStart >= 0) rawReply.indexOf(actionEndMarker, actionStart) else -1
            val imageActionPrompt = if (actionStart >= 0 && actionEnd > actionStart) {
                rawReply.substring(actionStart + "[[NEXUS_IMAGE_REQUEST]]".length, actionEnd).trim()
            } else null
            val reply = if (imageActionPrompt != null) {
                (rawReply.substring(0, actionStart) + rawReply.substring(actionEnd + actionEndMarker.length)).trim()
            } else rawReply

            var imageBase64 = backendResult.optString("imageBase64")
            var actionImageError = ""
            if (!imageActionPrompt.isNullOrBlank()) {
                try {
                    imageBase64 = generateImageFromChatAction(
                        imageActionPrompt,
                        attachedReferenceImages,
                        backendResult.optJSONObject("imageReference")
                    )
                } catch (error: Exception) {
                    actionImageError = error.localizedMessage ?: "Unknown image generation error"
                }
            }
            val hasGeneratedImage = backendResult.optBoolean("imageGeneration", false) ||
                (!imageActionPrompt.isNullOrBlank() && actionImageError.isBlank())

            if (hasGeneratedImage && imageBase64.isNotBlank()) {
                val visibleReply = reply.ifBlank {
                    if (sinhala) "ඔබ ඉල්ලූ රූපය නිර්මාණය කළා." else "Your image was generated."
                }
                chatMessages = chatMessages + visibleReply

                try {
                    val imagePath = withContext(Dispatchers.IO) {
                        saveGeneratedChatImage(context, imageBase64)
                    }
                    val imageReference = backendResult.optJSONObject("imageReference")
                    val attribution = listOf(
                        imageReference?.optString("title").orEmpty(),
                        imageReference?.optString("license").orEmpty(),
                        imageReference?.optString("artist").orEmpty(),
                        imageReference?.optString("pageUrl").orEmpty()
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    val imageMessage = (if (attribution.isNotBlank()) "Reference: $attribution\n" else "") +
                        CHAT_IMAGE_FILE_MARKER + imagePath
                    chatMessages = chatMessages + imageMessage
                } catch (error: Exception) {
                    chatMessages = chatMessages + if (sinhala) {
                        "නිර්මාණය කළ රූපය සුරැකීමට නොහැකි වුණා: ${error.localizedMessage ?: "නොදන්නා දෝෂයක්"}"
                    } else {
                        "Could not save the generated image: ${error.localizedMessage ?: "Unknown error"}"
                    }
                }
            } else {
                val imageError = backendResult.optString("imageError")
                val finalReply = when {
                    actionImageError.isNotBlank() -> {
                        if (sinhala) "රූපය නිර්මාණය කිරීමට නොහැකි වුණා: $actionImageError"
                        else "Image generation failed: $actionImageError"
                    }
                    imageError.isNotBlank() && reply.isBlank() -> {
                        if (sinhala) "රූපය නිර්මාණය කිරීමට නොහැකි වුණා. නැවත උත්සාහ කරන්න."
                        else "Image generation failed. Please try again."
                    }
                    else -> reply.ifBlank { "AI වෙතින් හිස් පිළිතුරක් ලැබුණි." }
                }
                if (reply.isNotBlank() && actionImageError.isNotBlank()) chatMessages = chatMessages + reply
                chatMessages = chatMessages + finalReply
            }

            isSending = false
        }
    }

    fun refreshImageUsage() {
        if (isLoadingImageUsage) return
        isLoadingImageUsage = true
        imageUsageError = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val connection = (URL(BuildConfig.BACKEND_BASE_URL + "/image-usage")
                        .openConnection() as HttpURLConnection)
                    try {
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 15000
                        connection.readTimeout = 20000
                        connection.setRequestProperty("Accept", "application/json")
                        connection.setRequestProperty("Authorization", "Bearer ${NexusAuthManager.refreshAccessToken(context, accessToken)}")
                        val code = connection.responseCode
                        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        if (code !in 200..299) {
                            val message = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
                            throw IllegalStateException(message.ifBlank { "HTTP $code" })
                        }
                        JSONObject(body).takeIf { it.optBoolean("success", false) }
                            ?: throw IllegalStateException("Usage data unavailable")
                    } finally { connection.disconnect() }
                }
                imageUsage = result
            } catch (e: Exception) {
                imageUsageError = e.localizedMessage ?: "Usage unavailable"
            } finally { isLoadingImageUsage = false }
        }
    }

    // IMAGE GENERATION

    fun generateImage() {
        val cleanPrompt = imagePrompt.trim()
        if (cleanPrompt.isEmpty() || isGeneratingImage) return
        if (cleanPrompt.length > 1900) {
            imageGenerationMessage = if (sinhala) "විස්තරය අක්ෂර 1900කට වඩා දිගුයි." else "Prompt must be 1900 characters or less."
            return
        }

        isGeneratingImage = true
        generatedImage = null
        lastGeneratedPrompt = cleanPrompt
        lastGeneratedRatio = imageAspectRatio
        lastGeneratedQuality = imageQuality
        imageGenerationMessage = if (sinhala) "ඔබගේ රූපය නිර්මාණය කරමින්..." else "Creating your image..."

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val connection = (URL(BuildConfig.BACKEND_BASE_URL + "/generate-image")
                        .openConnection() as HttpURLConnection)
                    try {
                        connection.requestMethod = "POST"
                        connection.connectTimeout = 20000
                        connection.readTimeout = 100000
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        connection.setRequestProperty("Accept", "application/json")
                        connection.setRequestProperty(
                            "Authorization",
                            "Bearer ${NexusAuthManager.refreshAccessToken(context, accessToken)}"
                        )
                        val qualityGuidance = when (imageQuality) {
                            "high" -> "High detail, intricate textures, refined lighting, carefully rendered details."
                            "cinematic" -> "Premium cinematic visual quality, dramatic professional lighting, rich composition, highly refined details."
                            else -> "Balanced clean image quality with clear subject and natural details."
                        }
                        val body = JSONObject()
                            .put("prompt", "$cleanPrompt\n\nImage quality guidance: $qualityGuidance")
                            .put("aspectRatio", imageAspectRatio)
                            .put("qualityGuidance", qualityGuidance)
                            .put("quality", imageQuality)
                            .apply {
                                if (referenceImagePayloads.isNotEmpty()) {
                                    put("referenceImagesBase64", JSONArray().apply {
                                        referenceImagePayloads.forEach { put(it.first) }
                                    })
                                    put("referenceImageMimeTypes", JSONArray().apply {
                                        referenceImagePayloads.forEach { put(it.second) }
                                    })
                                    put("referenceImageRoles", JSONArray().apply {
                                        referenceImagePayloads.indices.forEach { index ->
                                            put(if (index == 0) "primary layout/landmark reference" else "supporting visual reference")
                                        }
                                    })
                                } else {
                                    referenceImageBase64?.let { put("referenceImageBase64", it) }
                                }
                            }
                        connection.outputStream.use {
                            it.write(body.toString().toByteArray(Charsets.UTF_8))
                        }
                        val code = connection.responseCode
                        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                        val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        if (code !in 200..299) {
                            val error = try {
                                JSONObject(responseText).optString("error")
                            } catch (_: Exception) {
                                ""
                            }
                            throw IllegalStateException(error.ifBlank { "HTTP $code" })
                        }
                        val json = JSONObject(responseText)
                        if (!json.optBoolean("success", false)) {
                            throw IllegalStateException(json.optString("error").ifBlank { "Image generation failed." })
                        }
                        val encoded = json.optString("imageBase64")
                        if (encoded.isBlank()) throw IllegalStateException("Image data was empty.")
                        val bytes = Base64.decode(encoded, Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?: throw IllegalStateException("Could not decode generated image.")
                    } finally {
                        connection.disconnect()
                    }
                }
                generatedImage = result
                try {
                    val fileName = "nexus_image_${System.currentTimeMillis()}.png"
                    val imageFile = java.io.File(context.filesDir, fileName)
                    imageFile.outputStream().use { output ->
                        if (!result.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            throw IllegalStateException("Image history save failed")
                        }
                    }
                    val entry = JSONObject()
                        .put("file", fileName)
                        .put("prompt", cleanPrompt)
                        .put("ratio", imageAspectRatio)
                        .put("quality", imageQuality)
                        .put("createdAt", System.currentTimeMillis())
                    imageHistory.add(0, entry.toString())
                    while (imageHistory.size > 30) {
                        val removed = JSONObject(imageHistory.removeAt(imageHistory.lastIndex))
                        context.deleteFile(removed.optString("file"))
                    }
                    writeStringList(context, "nexus_image_history", imageHistory.toList())
                } catch (_: Exception) {
                    // Keep the generated image available even if local history storage fails.
                }
                imageGenerationMessage = if (sinhala) "රූපය සාර්ථකව නිර්මාණය කළා." else "Image generated successfully."
                refreshImageUsage()
            } catch (error: Exception) {
                imageGenerationMessage = if (sinhala) {
                    "රූපය නිර්මාණය කළ නොහැකි වුණා: ${error.localizedMessage ?: "නොදන්නා දෝෂයක්"}"
                } else {
                    "Could not generate image: ${error.localizedMessage ?: "Unknown error"}"
                }
            } finally {
                isGeneratingImage = false
            }
        }
    }

    suspend fun persistGeneratedImage(bitmap: Bitmap): android.net.Uri? {
        return withContext(Dispatchers.IO) {
            var uri: android.net.Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "NEXUS_AI_${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NEXUS AI")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val imageUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Unable to create image file.")
                uri = imageUri
                context.contentResolver.openOutputStream(imageUri)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw IllegalStateException("Image encoding failed.")
                    }
                } ?: throw IllegalStateException("Unable to write image file.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    context.contentResolver.update(imageUri, ready, null, null)
                }
                imageUri
            } catch (_: Exception) {
                uri?.let { context.contentResolver.delete(it, null, null) }
                null
            }
        }
    }

    fun saveGeneratedImage(bitmap: Bitmap) {
        scope.launch {
            val uri = persistGeneratedImage(bitmap)
            Toast.makeText(
                context,
                if (uri != null) {
                    if (sinhala) "රූපය Gallery එකට සුරැකුවා." else "Image saved to Gallery."
                } else {
                    if (sinhala) "රූපය සුරැකීමට නොහැකි වුණා." else "Could not save image."
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun shareGeneratedImage(bitmap: Bitmap) {
        scope.launch {
            val uri = persistGeneratedImage(bitmap)
            if (uri == null) {
                Toast.makeText(
                    context,
                    if (sinhala) "රූපය බෙදාගැනීමට නොහැකි වුණා." else "Could not prepare image to share.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newUri(context.contentResolver, "NEXUS AI image", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(
                    sendIntent,
                    if (sinhala) "රූපය බෙදාගන්න" else "Share image"
                )
            )
        }
    }

    // UI

    MaterialTheme(colorScheme = colors) {

        Scaffold(
            containerColor = Color.Transparent,

            topBar = {

                TopAppBar(

                    title = {

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {

                            NexusLogo(46)

                            Column {

                                Text(
                                    "NEXUS AI",
                                    fontWeight = FontWeight.Black,
                                    style = MaterialTheme.typography.titleLarge
                                )

                                Text(
                                    if (sinhala)
                                        "ඔබේ බුද්ධිමත් පුද්ගලික සහායකයා"
                                    else
                                        "Your Intelligent Personal Assistant",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },

                    actions = {

                        IconButton(
                            onClick = {
                                themeMode = if (dark) "light" else "dark"
                            }
                        ) {

                            Icon(
                                if (dark)
                                    Icons.Default.LightMode
                                else
                                    Icons.Default.DarkMode,
                                contentDescription = "Theme",
                                tint = NexusCyan
                            )
                        }
                    },

                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },

            bottomBar = {

                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    tonalElevation = 12.dp
                ) {

                    NavigationBarItem(
                        selected = tab == Tab.CHAT,
                        onClick = { tab = Tab.CHAT },
                        icon = { Icon(Icons.Default.Chat, null) },
                        label = {
                            Text(if (sinhala) "චැට්" else "Chat", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )

                    NavigationBarItem(
                        selected = tab == Tab.NOTES,
                        onClick = { tab = Tab.NOTES },
                        icon = { Icon(Icons.Default.Notes, null) },
                        label = {
                            Text(if (sinhala) "සටහන්" else "Notes", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )

                    NavigationBarItem(
                        selected = tab == Tab.SAVED,
                        onClick = { tab = Tab.SAVED },
                        icon = { Icon(Icons.Default.Bookmark, null) },
                        label = {
                            Text(if (sinhala) "සුරැකි" else "Saved", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )

                    NavigationBarItem(
                        selected = tab == Tab.MEMORY,
                        onClick = { tab = Tab.MEMORY },
                        icon = { Icon(Icons.Default.Psychology, null) },
                        label = {
                            Text(if (sinhala) "මතකය" else "Memory", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )

                    NavigationBarItem(
                        selected = tab == Tab.TOOLS,
                        onClick = { tab = Tab.TOOLS },
                        icon = { Icon(Icons.Default.Build, null) },
                        label = {
                            Text(if (sinhala) "මෙවලම්" else "Tools", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )

                    NavigationBarItem(
                        selected = tab == Tab.SETTINGS,
                        onClick = { tab = Tab.SETTINGS },
                        icon = { Icon(Icons.Default.Settings, null) },
                        label = {
                            Text(if (sinhala) "සැකසුම්" else "Settings", fontWeight = FontWeight.SemiBold)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusCyan,
                            selectedTextColor = NexusCyan,
                            indicatorColor = NexusBlue.copy(alpha = 0.22f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }

        ) { padding ->

            if (showChatHistory) {
                AlertDialog(
                    onDismissRequest = { showChatHistory = false },
                    title = {
                        Text(if (sinhala) "චැට් ඉතිහාසය" else "Chat History")
                    },
                    text = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            chatHistory
                                .sortedByDescending { it.updatedAt }
                                .forEach { conversation ->
                                    TextButton(
                                        onClick = {
                                            openChatConversation(conversation)
                                        },
                                        enabled = !isSending,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                conversation.title,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                conversation.messages.lastOrNull().orEmpty()
                                                    .take(76),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2
                                            )
                                            Text(
                                                if (sinhala) {
                                                    "${conversation.messages.size} පණිවිඩ"
                                                } else {
                                                    "${conversation.messages.size} messages"
                                                },
                                                color = NexusCyan,
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    }
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant
                                    )
                                }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showChatHistory = false }) {
                            Text(if (sinhala) "වසන්න" else "Close")
                        }
                    }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            if (dark) {

                                listOf(
                                    Color(0xFF070B1D),
                                    Color(0xFF142451),
                                    Color(0xFF25134B),
                                    Color(0xFF070B1D)
                                )

                            } else {

                                listOf(
                                    Color(0xFFF1F5FF),
                                    Color(0xFFDCE8FF),
                                    Color(0xFFF8F5FF)
                                )
                            }
                        )
                    )
                    .padding(padding)
                    .padding(
                        horizontal = 14.dp,
                        vertical = 12.dp
                    )
                    .then(
                        if (tab == Tab.CHAT) Modifier
                        else Modifier.verticalScroll(rememberScrollState())
                    )
            ) {

                when (tab) {

                    // CHAT

                    Tab.CHAT -> {

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = Color.Transparent
                            ),
                            elevation = CardDefaults.cardElevation(8.dp)
                        ) {

                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                NexusBlue.copy(alpha = if (dark) 0.30f else 0.16f),
                                                NexusPurple.copy(alpha = if (dark) 0.24f else 0.12f),
                                                NexusCyan.copy(alpha = if (dark) 0.12f else 0.10f)
                                            )
                                        )
                                    )
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {

                                NexusLogo(54)

                                Spacer(Modifier.width(14.dp))

                                Column {

                                    Text(
                                        if (sinhala)
                                            "NEXUS AI සහායකයා"
                                        else
                                            "NEXUS AI Assistant",
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleLarge
                                    )

                                    Spacer(Modifier.height(4.dp))

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {

                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF39D98A))
                                        )

                                        Spacer(Modifier.width(6.dp))

                                        Text(
                                            if (sinhala)
                                                "ඔබ වෙනුවෙන් සූදානම්"
                                            else
                                                "Ready to assist",
                                            color = NexusCyan,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = { showChatHistory = true }, enabled = !isSending, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.History, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (sinhala) "පැරණි චැට්" else "History")
                            }
                            Button(onClick = { startNewChat() }, enabled = !isSending, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (sinhala) "අලුත් චැට්" else "New Chat")
                            }
                        }
                        Spacer(Modifier.height(12.dp))

                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            state = chatState
                        ) {

                            itemsIndexed(chatMessages) { index, message ->

                                val isUser =
                                    message.startsWith("ඔබ: ") ||
                                        message.startsWith("You: ")

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = if (isUser)
                                        Arrangement.End
                                    else
                                        Arrangement.Start
                                ) {

                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth(0.91f)
                                            .padding(vertical = 5.dp),

                                        shape = RoundedCornerShape(
                                            topStart = 18.dp,
                                            topEnd = 18.dp,
                                            bottomStart = if (isUser) 18.dp else 4.dp,
                                            bottomEnd = if (isUser) 4.dp else 18.dp
                                        ),

                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isUser)
                                                Color(0xFF244E91)
                                            else
                                                MaterialTheme.colorScheme.surface
                                        ),

                                        elevation = CardDefaults.cardElevation(2.dp)
                                    ) {

                                        Column(
                                            Modifier.padding(14.dp)
                                        ) {

                                            val imagePath = message.substringAfter(CHAT_IMAGE_FILE_MARKER, "").substringBefore("\n").trim()
                                            val visibleMessage = message.substringBefore(CHAT_IMAGE_FILE_MARKER).trim()
                                            val generatedBitmap = remember(imagePath) {
                                                if (imagePath.isNotBlank() && java.io.File(imagePath).exists()) BitmapFactory.decodeFile(imagePath) else null
                                            }
                                            if (visibleMessage.isNotBlank()) {
                                                Text(visibleMessage, color = if (isUser || dark) Color.White else InkBlue)
                                            }
                                            if (generatedBitmap != null) {
                                                Spacer(Modifier.height(10.dp))
                                                Image(bitmap = generatedBitmap.asImageBitmap(), contentDescription = if (sinhala) "NEXO විසින් නිර්මාණය කළ රූපය" else "Image generated by NEXO", modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    OutlinedButton(
                                                        onClick = { saveGeneratedImage(generatedBitmap) },
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Icon(Icons.Default.Download, contentDescription = null)
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(if (sinhala) "බාගන්න" else "Download")
                                                    }
                                                    OutlinedButton(
                                                        onClick = { shareGeneratedImage(generatedBitmap) },
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Icon(Icons.Default.Share, contentDescription = null)
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(if (sinhala) "බෙදාගන්න" else "Share")
                                                    }
                                                }
                                            }

                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {

                                                if (isUser) {

                                                    TextButton(
                                                        onClick = {
                                                            suggestMemory(message)
                                                        }
                                                    ) {

                                                        Icon(
                                                            Icons.Default.Lightbulb,
                                                            null,
                                                            tint = NexusCyan
                                                        )

                                                        Text(
                                                            if (sinhala)
                                                                "මතකයට යෝජනා කරන්න"
                                                            else
                                                                "Suggest Memory"
                                                        )
                                                    }

                                                } else if (index != 0) {

                                                    TextButton(
                                                        onClick = {
                                                            copyText(message)
                                                        }
                                                    ) {

                                                        Icon(
                                                            Icons.Default.ContentCopy,
                                                            null,
                                                            tint = NexusCyan
                                                        )

                                                        Text("Copy")
                                                    }

                                                    TextButton(
                                                        onClick = {
                                                            saveScript(message)
                                                        }
                                                    ) {

                                                        Icon(
                                                            Icons.Default.BookmarkAdd,
                                                            null,
                                                            tint = NexusCyan
                                                        )

                                                        Text(
                                                            if (sinhala)
                                                                "සුරකින්න"
                                                            else
                                                                "Save"
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (isSending) {
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        horizontalArrangement = Arrangement.Start,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                            color = NexusCyan
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            if (sinhala) "NEXO ඔබගේ ඉල්ලීම සකස් කරමින්..." else "NEXO is working on your request...",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = !chatImageMode,
                                onClick = { chatImageMode = false },
                                label = { Text(if (sinhala) "චැට්" else "Chat") },
                                leadingIcon = { Icon(Icons.Default.Chat, null) }
                            )
                            FilterChip(
                                selected = chatImageMode,
                                onClick = { chatImageMode = true },
                                label = { Text(if (sinhala) "රූපයක් සාදන්න" else "Create image") },
                                leadingIcon = { Icon(Icons.Default.AutoAwesome, null) }
                            )
                        }

                        if (chatImageMode) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    onClick = { galleryLauncher.launch("image/*") },
                                    enabled = !isGeneratingImage
                                ) {
                                    Icon(Icons.Default.PhotoLibrary, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (sinhala) "Reference රූප කිහිපයක්" else "Attach reference images (up to 6)")
                                }
                                referenceImagePreview?.let { preview ->
                                    Image(
                                        bitmap = preview.asImageBitmap(),
                                        contentDescription = "Reference image",
                                        modifier = Modifier.size(58.dp),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                    )
                                    IconButton(onClick = {
                                        referenceImageBase64 = null
                                        referenceImagePayloads = emptyList()
                                        referenceImagePreview = null
                                    }) { Icon(Icons.Default.Close, contentDescription = "Remove image") }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = prompt,
                            onValueChange = {
                                prompt = it
                                if (chatImageMode) imagePrompt = it
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp),
                            minLines = 1,
                            maxLines = 5,
                            placeholder = {
                                Text(
                                    if (sinhala)
                                        "NEXUS වෙත පණිවිඩයක් ලියන්න..."
                                    else
                                        "Message NEXUS..."
                                )
                            },
                            shape = RoundedCornerShape(20.dp),
                            trailingIcon = {

                                IconButton(
                                    onClick = {

                                        try {

                                            val intent = Intent(
                                                RecognizerIntent.ACTION_RECOGNIZE_SPEECH
                                            ).apply {

                                                putExtra(
                                                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                                                )

                                                putExtra(
                                                    RecognizerIntent.EXTRA_LANGUAGE,
                                                    if (sinhala) "si-LK" else "en-US"
                                                )
                                            }

                                            voiceLauncher.launch(intent)

                                        } catch (_: Exception) {

                                            Toast.makeText(
                                                context,
                                                "Voice input unavailable.",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                ) {

                                    Icon(
                                        Icons.Default.Mic,
                                        null,
                                        tint = NexusCyan
                                    )
                                }
                            }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(onClick = { chatReferencePicker.launch("image/*") }) {
                                Icon(Icons.Default.Image, contentDescription = if (sinhala) "රූපයක් අමුණන්න" else "Attach image", tint = NexusCyan)
                            }
                            if (chatReferenceImages.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    chatReferenceImages.take(3).forEach { (_, _, bitmap) ->
                                        Image(bitmap = bitmap.asImageBitmap(), contentDescription = if (sinhala) "අමුණා ඇති reference image" else "Attached reference image", modifier = Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                                    }
                                    Text(if (sinhala) "Reference ${chatReferenceImages.size}/3" else "References ${chatReferenceImages.size}/3", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    IconButton(onClick = { chatReferenceImages = emptyList() }) {
                                        Icon(Icons.Default.Close, contentDescription = if (sinhala) "සියල්ල ඉවත් කරන්න" else "Remove references")
                                    }
                                }
                            } else Text(
                                if (sinhala) "රූප 3ක් දක්වා අමුණන්න" else "Attach up to 3 reference images",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(Modifier.height(9.dp))

                        Button(
                            onClick = {
                                if (chatImageMode) {
                                    val request = prompt.trim()
                                    chatImageMode = false
                                    prompt = "Create an image based on this request: $request"
                                    sendMessage()
                                } else {
                                    sendMessage()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .background(
                                    Brush.horizontalGradient(
                                        if (prompt.isNotBlank() && !isSending)
                                            listOf(NexusBlue, NexusPurple, NexusCyan)
                                        else
                                            listOf(
                                                NexusBlue.copy(alpha = 0.38f),
                                                NexusPurple.copy(alpha = 0.38f)
                                            )
                                    ),
                                    RoundedCornerShape(18.dp)
                                ),
                            enabled = prompt.isNotBlank() && !isSending && (!chatImageMode || !isGeneratingImage),
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Transparent,
                                contentColor = Color.White,
                                disabledContainerColor = Color.Transparent,
                                disabledContentColor = Color.White.copy(alpha = 0.75f)
                            ),
                            elevation = ButtonDefaults.buttonElevation(
                                defaultElevation = 0.dp,
                                pressedElevation = 0.dp
                            )
                        ) {

                            if (isSending) {

                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )

                                Spacer(Modifier.width(8.dp))
                            }

                            Icon(if (chatImageMode) Icons.Default.AutoAwesome else Icons.Default.Send, null)

                            Spacer(Modifier.width(8.dp))

                            Text(
                                if (chatImageMode) {
                                    if (sinhala) "රූපය සාදන්න" else "Generate image"
                                } else {
                                    if (sinhala) "යවන්න" else "Send"
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (chatImageMode && imageGenerationMessage.isNotBlank()) {
                            Text(imageGenerationMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (chatImageMode) {
                            generatedImage?.let { bitmap ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.padding(10.dp)) {
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = if (sinhala) "නිර්මාණය කළ රූපය" else "Generated image",
                                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Fit
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = { saveGeneratedImage(bitmap) }) {
                                                Text(if (sinhala) "සුරකින්න" else "Save")
                                            }
                                            TextButton(onClick = { shareGeneratedImage(bitmap) }) {
                                                Text(if (sinhala) "බෙදාගන්න" else "Share")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // IMAGE CREATION STUDIO

                    Tab.CREATE -> {
                        ScreenTitle(if (sinhala) "නිර්මාණ මැදිරිය" else "Create Studio")

                        OutlinedButton(
                            onClick = { tab = Tab.TOOLS },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.ArrowBack, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (sinhala) "මෙවලම් වෙත ආපසු" else "Back to Tools")
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                LaunchedEffect(Unit) { refreshImageUsage() }
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                                    shape = RoundedCornerShape(18.dp)
                                ) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.DataUsage, null)
                                            Spacer(Modifier.width(8.dp))
                                            Text(if (sinhala) "Cloudflare දෛනික AI Neurons" else "Cloudflare Daily AI Neurons", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                            IconButton(onClick = { refreshImageUsage() }, enabled = !isLoadingImageUsage) {
                                                if (isLoadingImageUsage) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                                else Icon(Icons.Default.Refresh, contentDescription = "Refresh usage")
                                            }
                                        }
                                        val usage = imageUsage
                                        if (usage != null) {
                                            val used = usage.optDouble("usedNeurons", 0.0)
                                            val remaining = usage.optDouble("remainingNeurons", 0.0)
                                            val total = usage.optDouble("dailyFreeNeurons", 10000.0)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Column {
                                                    Text(if (sinhala) "භාවිත කළ ප්‍රමාණය" else "Used", style = MaterialTheme.typography.labelSmall)
                                                    Text(String.format(java.util.Locale.US, "%,.0f", used), fontWeight = FontWeight.Bold)
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(if (sinhala) "ඉතිරි ප්‍රමාණය" else "Remaining", style = MaterialTheme.typography.labelSmall)
                                                    Text(String.format(java.util.Locale.US, "%,.0f", remaining), fontWeight = FontWeight.Bold, color = Color(0xFF39D98A))
                                                }
                                            }
                                            LinearProgressIndicator(progress = { (used / total).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                            Text(String.format(java.util.Locale.US, "%.1f%% used • %,.0f / day", usage.optDouble("usagePercent", 0.0), total), style = MaterialTheme.typography.bodySmall)
                                            Text(if (sinhala) "මෙය Cloudflare ගිණුමේ සියලු Workers AI භාවිතයයි. Analytics දත්ත යාවත්කාලීන වීමට ප්‍රමාදයක් තිබිය හැක." else "Account-wide Workers AI usage. Analytics data may be delayed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        } else {
                                            Text(if (imageUsageError.isNotBlank()) "Usage unavailable: $imageUsageError" else if (sinhala) "Usage දත්ත ලබාගනිමින්..." else "Loading usage...", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.AutoAwesome, null, tint = NexusCyan, modifier = Modifier.size(28.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(if (sinhala) "AI රූප නිර්මාණය" else "AI Image Generation", fontWeight = FontWeight.Bold)
                                        Text(
                                            if (sinhala) "ඔබේ අදහස රූපයක් බවට පත් කරන්න." else "Turn your idea into an image.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                OutlinedButton(
                                    onClick = { galleryLauncher.launch("image/*") },
                                    enabled = !isGeneratingImage,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.PhotoLibrary, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (sinhala) "Reference රූප 6ක් දක්වා Upload කරන්න" else "Upload up to 6 reference images")
                                }
                                referenceImagePreview?.let { preview ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Image(
                                            bitmap = preview.asImageBitmap(),
                                            contentDescription = if (sinhala) "තෝරාගත් Reference රූපය" else "Selected reference image",
                                            modifier = Modifier.size(104.dp),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(if (sinhala) "තෝරාගත් Reference රූප සියල්ල එකට භාවිතා කරයි" else "All selected reference images will guide generation", modifier = Modifier.weight(1f))
                                        IconButton(onClick = {
                                            referenceImageBase64 = null
                                        referenceImagePayloads = emptyList()
                                            referenceImagePreview = null
                                        }) { Icon(Icons.Default.Close, contentDescription = "Remove image") }
                                    }
                                }

                                OutlinedTextField(
                                    value = imagePrompt,
                                    onValueChange = { imagePrompt = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 3,
                                    maxLines = 6,
                                    enabled = !isGeneratingImage,
                                    label = { Text(if (sinhala) "ඔබට අවශ්‍ය රූපය විස්තර කරන්න" else "Describe the image you want") },
                                    placeholder = {
                                        Text(if (sinhala) "උදා: ශ්‍රී ලංකාවේ වෙරළ තීරයක හිරු බැස යන සිනමාත්මක දර්ශනයක්..." else "Example: A cinematic sunset over a tropical Sri Lankan beach...")
                                    },
                                    shape = RoundedCornerShape(18.dp)
                                )

                                Text(if (sinhala) "රූපයේ හැඩය" else "Aspect ratio", fontWeight = FontWeight.SemiBold)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf("1:1", "16:9", "9:16").forEach { ratio ->
                                        FilterChip(
                                            selected = imageAspectRatio == ratio,
                                            onClick = { imageAspectRatio = ratio },
                                            enabled = !isGeneratingImage,
                                            label = { Text(ratio) }
                                        )
                                    }
                                }

                                Text(if (sinhala) "රූපයේ ගුණාත්මකභාවය" else "Image quality", fontWeight = FontWeight.SemiBold)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        "standard" to (if (sinhala) "සාමාන්‍ය" else "Standard"),
                                        "high" to (if (sinhala) "උසස්" else "High detail"),
                                        "cinematic" to (if (sinhala) "සිනමාත්මක" else "Cinematic")
                                    ).forEach { (value, label) ->
                                        FilterChip(
                                            selected = imageQuality == value,
                                            onClick = { imageQuality = value },
                                            enabled = !isGeneratingImage,
                                            label = { Text(label) }
                                        )
                                    }
                                }

                                Button(
                                    onClick = { generateImage() },
                                    enabled = imagePrompt.isNotBlank() && !isGeneratingImage,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    if (isGeneratingImage) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(10.dp))
                                    } else {
                                        Icon(Icons.Default.AutoAwesome, null)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(
                                        if (isGeneratingImage) {
                                            if (sinhala) "නිර්මාණය කරමින්..." else "Generating..."
                                        } else {
                                            if (sinhala) "රූපය නිර්මාණය කරන්න" else "Generate Image"
                                        }
                                    )
                                }

                                if (generatedImage != null && !isGeneratingImage) {
                                    OutlinedButton(
                                        onClick = {
                                            imagePrompt = lastGeneratedPrompt
                                            imageAspectRatio = lastGeneratedRatio
                                            imageQuality = lastGeneratedQuality
                                            generateImage()
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Refresh, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (sinhala) "නැවත නිර්මාණය කරන්න" else "Regenerate")
                                    }
                                }

                                if (imageHistory.isNotEmpty()) {
                                    HorizontalDivider()
                                    Text(if (sinhala) "පෙර නිර්මාණ" else "Image history", fontWeight = FontWeight.Bold)
                                    imageHistory.take(10).forEach { raw ->
                                        val entry = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                entry.optString("prompt").take(55),
                                                modifier = Modifier.weight(1f),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2
                                            )
                                            TextButton(onClick = {
                                                val file = java.io.File(context.filesDir, entry.optString("file"))
                                                val restored = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                                                if (restored != null) {
                                                    generatedImage = restored
                                                    imagePrompt = entry.optString("prompt")
                                                    imageAspectRatio = entry.optString("ratio", "1:1")
                                                    imageQuality = entry.optString("quality", "standard")
                                                    lastGeneratedPrompt = imagePrompt
                                                    lastGeneratedRatio = imageAspectRatio
                                                    lastGeneratedQuality = imageQuality
                                                    imageGenerationMessage = if (sinhala) "ඉතිහාසයෙන් රූපය විවෘත කළා." else "Restored from history."
                                                } else {
                                                    imageGenerationMessage = if (sinhala) "මෙම රූප ගොනුව හමු නොවීය." else "Image file not found."
                                                }
                                            }) { Text(if (sinhala) "විවෘත" else "Open") }
                                            TextButton(onClick = {
                                                imagePrompt = entry.optString("prompt")
                                                imageAspectRatio = entry.optString("ratio", "1:1")
                                                imageQuality = entry.optString("quality", "standard")
                                                lastGeneratedPrompt = imagePrompt
                                                lastGeneratedRatio = imageAspectRatio
                                                lastGeneratedQuality = imageQuality
                                                generateImage()
                                            }) { Icon(Icons.Default.Refresh, null) }
                                        }
                                    }
                                }

                                if (imageGenerationMessage.isNotBlank()) {
                                    Text(
                                        imageGenerationMessage,
                                        color = if (generatedImage != null) Color(0xFF39D98A) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }

                                generatedImage?.let { bitmap ->
                                    HorizontalDivider()
                                    Image(
                                        bitmap = bitmap.asImageBitmap(),
                                        contentDescription = if (sinhala) "AI මගින් නිර්මාණය කළ රූපය" else "AI generated image",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 440.dp)
                                            .clip(RoundedCornerShape(18.dp)),
                                        contentScale = ContentScale.Fit
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { saveGeneratedImage(bitmap) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.Download, null)
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (sinhala) "සුරකින්න" else "Save")
                                        }
                                        OutlinedButton(
                                            onClick = { shareGeneratedImage(bitmap) },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.Share, null)
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (sinhala) "බෙදාගන්න" else "Share")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // NOTES

                    Tab.NOTES -> {

                        ScreenTitle(
                            if (sinhala) "මගේ සටහන්" else "My Notes"
                        )

                        OutlinedTextField(
                            value = noteText,
                            onValueChange = {
                                noteText = it
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    if (sinhala)
                                        "ඔබේ සටහන මෙහි ලියන්න..."
                                    else
                                        "Write your note..."
                                )
                            },
                            minLines = 3,
                            shape = RoundedCornerShape(18.dp)
                        )

                        Spacer(Modifier.height(8.dp))

                        Button(
                            onClick = {

                                if (noteText.isNotBlank()) {

                                    notes.add(0, noteText.trim())
                                    noteText = ""

                                    Toast.makeText(
                                        context,
                                        "සටහන සුරැකුවා.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            enabled = noteText.isNotBlank(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NexusPurple,
                                contentColor = Color.White,
                                disabledContainerColor = NexusPurple.copy(alpha = 0.35f)
                            ),
                            elevation = ButtonDefaults.buttonElevation(
                                defaultElevation = 4.dp,
                                pressedElevation = 1.dp
                            )
                        ) {

                            Icon(Icons.Default.Save, null)

                            Spacer(Modifier.width(8.dp))

                            Text(
                                if (sinhala) "සුරකින්න" else "Save Note"
                            )
                        }

                        Spacer(Modifier.height(12.dp))

                        LazyColumn(
                            Modifier.weight(1f)
                        ) {

                            itemsIndexed(notes) { index, note ->

                                Card(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 5.dp),
                                    shape = RoundedCornerShape(18.dp)
                                ) {

                                    Column(
                                        Modifier.padding(14.dp)
                                    ) {

                                        Text(note)

                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {

                                            TextButton(
                                                onClick = {
                                                    copyText(note)
                                                }
                                            ) {
                                                Text("Copy")
                                            }

                                            TextButton(
                                                onClick = {
                                                    notes.removeAt(index)
                                                }
                                            ) {
                                                Text(
                                                    if (sinhala)
                                                        "මකන්න"
                                                    else
                                                        "Delete"
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // SAVED SCRIPTS

                    Tab.SAVED -> {

                        ScreenTitle(
                            if (sinhala)
                                "සුරැකි පිටපත්"
                            else
                                "Saved Scripts"
                        )

                        if (savedScripts.isEmpty()) {

                            EmptyState(
                                Icons.Default.BookmarkBorder,
                                if (sinhala)
                                    "තවමත් කිසිවක් සුරැකී නැහැ."
                                else
                                    "Nothing saved yet."
                            )

                        } else {

                            LazyColumn(
                                Modifier.weight(1f)
                            ) {

                                itemsIndexed(savedScripts) { index, script ->

                                    Card(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 5.dp),
                                        shape = RoundedCornerShape(18.dp)
                                    ) {

                                        Column(
                                            Modifier.padding(14.dp)
                                        ) {

                                            Text(script)

                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {

                                                TextButton(
                                                    onClick = {
                                                        copyText(script)
                                                    }
                                                ) {
                                                    Text("Copy")
                                                }

                                                TextButton(
                                                    onClick = {

                                                        notes.add(0, script)
                                                        tab = Tab.NOTES

                                                        Toast.makeText(
                                                            context,
                                                            "සටහන් වෙත එක් කළා.",
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                ) {

                                                    Text(
                                                        if (sinhala)
                                                            "සටහන්"
                                                        else
                                                            "To Notes"
                                                    )
                                                }

                                                TextButton(
                                                    onClick = {
                                                        savedScripts.removeAt(index)
                                                    }
                                                ) {

                                                    Text(
                                                        if (sinhala)
                                                            "මකන්න"
                                                        else
                                                            "Delete"
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // SMART MEMORY CENTER

                    Tab.MEMORY -> {

                        ScreenTitle("NEXUS Smart Memory")

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(22.dp)
                        ) {

                            Column(
                                Modifier.padding(16.dp)
                            ) {

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Icon(
                                        Icons.Default.Psychology,
                                        null,
                                        tint = NexusCyan,
                                        modifier = Modifier.size(30.dp)
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Text(
                                        if (sinhala)
                                            "ඔබේ පුද්ගලික මතක මධ්‍යස්ථානය"
                                        else
                                            "Your Personal Memory Center",
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Spacer(Modifier.height(8.dp))

                                Text(
                                    if (sinhala)
                                        "ඔබ අනුමත කරන තොරතුරු පමණක් මතකයට සුරැකේ. ඒවා Chat අතරතුර AI වෙත යවනු ලැබේ."
                                    else
                                        "Only information you approve is saved. Approved memories are sent to the AI during chats.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )

                                Spacer(Modifier.height(12.dp))

                                OutlinedTextField(
                                    value = memoryText,
                                    onValueChange = {
                                        memoryText = it
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = {
                                        Text(
                                            if (sinhala)
                                                "NEXUS මතක තබාගත යුතු දෙයක් ලියන්න..."
                                            else
                                                "Write something for NEXUS to remember..."
                                        )
                                    },
                                    minLines = 2,
                                    shape = RoundedCornerShape(16.dp)
                                )

                                Spacer(Modifier.height(8.dp))

                                Button(
                                    onClick = {

                                        val value = memoryText.trim()

                                        if (value.isNotBlank()) {

                                            if (memories.none { it == value }) {

                                                if (memories.size >= 30) {

                                                    Toast.makeText(
                                                        context,
                                                        "Memory limit reached.",
                                                        Toast.LENGTH_LONG
                                                    ).show()

                                                    return@Button
                                                }

                                                memories.add(0, value)
                                            }

                                            memoryText = ""

                                            Toast.makeText(
                                                context,
                                                if (sinhala)
                                                    "මතකයට සුරැකුවා."
                                                else
                                                    "Memory saved.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    enabled = memoryText.isNotBlank(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NexusBlue,
                                        contentColor = Color.White,
                                        disabledContainerColor = NexusBlue.copy(alpha = 0.35f)
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(
                                        defaultElevation = 4.dp,
                                        pressedElevation = 1.dp
                                    )
                                ) {

                                    Icon(Icons.Default.Add, null)

                                    Spacer(Modifier.width(8.dp))

                                    Text(
                                        if (sinhala)
                                            "මතකයට සුරකින්න"
                                        else
                                            "Save Memory"
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        if (pendingMemories.isNotEmpty()) {

                            Text(
                                if (sinhala)
                                    "අනුමැතිය බලාපොරොත්තු වන යෝජනා"
                                else
                                    "Pending Memory Suggestions",
                                fontWeight = FontWeight.Bold,
                                color = NexusCyan
                            )

                            Spacer(Modifier.height(6.dp))

                            LazyColumn(
                                modifier = Modifier.heightIn(max = 220.dp)
                            ) {

                                itemsIndexed(
                                    pendingMemories.toList()
                                ) { _, suggestion ->

                                    Card(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    ) {

                                        Column(
                                            Modifier.padding(12.dp)
                                        ) {

                                            Text(suggestion)

                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {

                                                TextButton(
                                                    onClick = {
                                                        pendingMemories.remove(suggestion)
                                                    }
                                                ) {

                                                    Text(
                                                        if (sinhala)
                                                            "ප්‍රතික්ෂේප කරන්න"
                                                        else
                                                            "Reject"
                                                    )
                                                }

                                                TextButton(
                                                    onClick = {
                                                        approveMemory(suggestion)
                                                    }
                                                ) {

                                                    Icon(
                                                        Icons.Default.CheckCircle,
                                                        null,
                                                        tint = Color(0xFF39D98A)
                                                    )

                                                    Text(
                                                        if (sinhala)
                                                            "අනුමත කරන්න"
                                                        else
                                                            "Approve"
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {

                            Text(
                                if (sinhala)
                                    "සුරැකි මතකයන්"
                                else
                                    "Saved Memories",
                                fontWeight = FontWeight.Bold
                            )

                            Spacer(Modifier.weight(1f))

                            Text(
                                "${memories.size}/30",
                                color = NexusCyan
                            )
                        }

                        Spacer(Modifier.height(8.dp))

                        if (memories.isEmpty()) {

                            EmptyState(
                                Icons.Default.Psychology,
                                if (sinhala)
                                    "තවමත් මතකයන් නැහැ."
                                else
                                    "No memories saved yet."
                            )

                        } else {

                            LazyColumn(
                                Modifier.weight(1f)
                            ) {

                                itemsIndexed(
                                    memories.toList()
                                ) { index, memory ->

                                    Card(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 5.dp),
                                        shape = RoundedCornerShape(17.dp)
                                    ) {

                                        Column(
                                            Modifier.padding(13.dp)
                                        ) {

                                            Row(
                                                verticalAlignment = Alignment.Top
                                            ) {

                                                Icon(
                                                    Icons.Default.Lightbulb,
                                                    null,
                                                    tint = NexusCyan
                                                )

                                                Spacer(Modifier.width(8.dp))

                                                Text(
                                                    memory,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }

                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {

                                                TextButton(
                                                    onClick = {
                                                        copyText(memory)
                                                    }
                                                ) {
                                                    Text("Copy")
                                                }

                                                TextButton(
                                                    onClick = {

                                                        memoryText = memory
                                                        memories.removeAt(index)
                                                    }
                                                ) {

                                                    Text(
                                                        if (sinhala)
                                                            "සංස්කරණය"
                                                        else
                                                            "Edit"
                                                    )
                                                }

                                                TextButton(
                                                    onClick = {
                                                        memories.removeAt(index)
                                                    }
                                                ) {

                                                    Text(
                                                        if (sinhala)
                                                            "මකන්න"
                                                        else
                                                            "Delete"
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TOOLS

                    Tab.TOOLS -> {

                        ScreenTitle(
                            if (sinhala)
                                "NEXUS මෙවලම්"
                            else
                                "NEXUS Tools"
                        )

                        OutlinedButton(
                            onClick = { tab = Tab.PROGRESS },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Checklist, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (sinhala) "ව්‍යාපෘති ප්‍රගතිය සහ වැඩ සැලැස්ම" else "Project Progress & Roadmap")
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.ChevronRight, null)
                        }

                        OutlinedButton(
                            onClick = { tab = Tab.CREATE },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (sinhala) "AI රූප නිර්මාණ මැදිරිය" else "AI Image Creation Studio")
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.ChevronRight, null)
                        }

                        OutlinedTextField(
                            value = calendarEventTitle,
                            onValueChange = { calendarEventTitle = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = {
                                Text(if (sinhala) "සිදුවීමේ නම" else "Event title")
                            },
                            placeholder = {
                                Text(if (sinhala) "උදා: වෛද්‍ය හමුව" else "e.g. Doctor appointment")
                            }
                        )

                        Spacer(Modifier.height(8.dp))

                        ToolCard(
                            title = if (sinhala)
                                "දිනදර්ශන සිදුවීමක් එක් කරන්න"
                            else
                                "Add Calendar Event",

                            description = if (sinhala)
                                "දුරකථනයේ Calendar එකට නව සිදුවීමක් එක් කරන්න."
                            else
                                "Create an event in your phone's Calendar.",

                            icon = Icons.Default.CalendarMonth
                        ) {

                            try {
                                val start = System.currentTimeMillis() + 60 * 60 * 1000
                                val end = start + 60 * 60 * 1000

                                val calendarIntent = Intent(Intent.ACTION_INSERT).apply {
                                    setDataAndType(
                                        CalendarContract.Events.CONTENT_URI,
                                        "vnd.android.cursor.item/event"
                                    )
                                    putExtra(
                                        CalendarContract.Events.TITLE,
                                        calendarEventTitle.trim().ifBlank { "NEXUS AI Event" }
                                    )
                                    putExtra(
                                        CalendarContract.Events.DESCRIPTION,
                                        "Added using NEXUS AI."
                                    )
                                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                                }

                                Toast.makeText(
                                    context,
                                    if (sinhala) "Calendar Event පෝරමය විවෘත කරමින්..." else "Opening Calendar event form...",
                                    Toast.LENGTH_SHORT
                                ).show()

                                // Launch directly; package visibility can hide resolveActivity results.
                                context.startActivity(
                                    Intent.createChooser(
                                        calendarIntent,
                                        if (sinhala) "Calendar යෙදුම තෝරන්න" else "Choose Calendar app"
                                    )
                                )
                            } catch (e: ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    if (sinhala) "Calendar යෙදුමක් හමු වුණේ නැහැ." else "No compatible Calendar app found.",
                                    Toast.LENGTH_LONG
                                ).show()
                            } catch (e: Exception) {
                                Toast.makeText(
                                    context,
                                    if (sinhala) "Calendar දෝෂයක් ඇති වුණා. නැවත උත්සාහ කරන්න." else "Calendar error. Please try again.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }

                        ToolCard(
                            title = "Camera",

                            description = if (sinhala)
                                "දුරකථනයේ Camera යෙදුම විවෘත කරන්න."
                            else
                                "Open your phone's Camera.",

                            icon = Icons.Default.CameraAlt
                        ) {

                            try {

                                cameraLauncher.launch(
                                    Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                                )

                            } catch (_: Exception) {

                                Toast.makeText(
                                    context,
                                    "Camera unavailable.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        ToolCard(
                            title = if (sinhala) "Gallery වෙතින් ඡායාරූපයක් තෝරන්න" else "Choose from Gallery",
                            description = if (sinhala) "දුරකථනයේ Gallery එකෙන් ඡායාරූපයක් තෝරන්න." else "Select an image from your phone's Gallery.",
                            icon = Icons.Default.PhotoLibrary
                        ) {
                            try {
                                galleryLauncher.launch("image/*")
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    if (sinhala) "Gallery විවෘත කළ නොහැක." else "Gallery is unavailable.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }

                    // SETTINGS

                    Tab.PROGRESS -> {
                        val roadmap = listOf(
                            if (sinhala) "Voice Engine ස්ථාවර කිරීම" else "Stabilize Voice Engine",
                            if (sinhala) "Image Generation සහ Reference Image Editing" else "Image Generation and Reference Image Editing",
                            if (sinhala) "Image History සහ Restore" else "Image History and Restore",
                            if (sinhala) "Security, Permissions සහ සම්පූර්ණ පරීක්ෂණ" else "Security, Permissions and full testing"
                        )
                        val implementationStatus = listOf(
                            Triple(if (sinhala) "Chat Image Generation" else "Chat Image Generation", if (sinhala) "පවතිනවා" else "Available", true),
                            Triple(if (sinhala) "Reference Image Editing" else "Reference Image Editing", if (sinhala) "අලුත් කිරීම" else "New", false),
                            Triple(if (sinhala) "Image History සහ Regenerate" else "Image History and Regenerate", if (sinhala) "මූලික පහසුකම් පවතී" else "Core features present", true)
                        )
                        val roadmapPrefs = remember { context.getSharedPreferences("nexus_roadmap_progress", Context.MODE_PRIVATE) }
                        val completed = remember {
                            mutableStateListOf<Int>().apply {
                                addAll((roadmapPrefs.getStringSet("completed_items", emptySet()) ?: emptySet())
                                    .mapNotNull { it.toIntOrNull() }
                                    .filter { it in roadmap.indices })
                            }
                        }
                        ScreenTitle(if (sinhala) "NEXUS ව්‍යාපෘති ප්‍රගතිය" else "NEXUS Project Progress")
                        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(if (sinhala) "සැබෑ සංවර්ධන තත්ත්වය" else "Implementation Status", fontWeight = FontWeight.Bold)
                                implementationStatus.forEach { item ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Icon(
                                            if (item.third) Icons.Default.CheckCircle else Icons.Default.Schedule,
                                            null,
                                            tint = if (item.third) Color(0xFF35B779) else MaterialTheme.colorScheme.secondary
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(item.first, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                        Text(item.second, style = MaterialTheme.typography.labelSmall, color = if (item.third) Color(0xFF35B779) else MaterialTheme.colorScheme.secondary)
                                    }
                                }
                                Text(
                                    if (sinhala) "මෙම තත්ත්වයන් කේතය පරීක්ෂා කර සකස් කළ මූලික වාර්තාවකි; Build සහ දුරකථන පරීක්ෂණවලින් පසුව පමණක් අවසන් බව තහවුරු කරමු." else "This is a conservative code-review snapshot; final completion requires successful builds and device testing.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }

                        Text(
                            if (sinhala) "අපගේ Remote Control වැඩ සැලැස්ම මෙතැනින් නිරීක්ෂණය කරන්න." else "Track the NEXUS Remote Control roadmap here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (sinhala) "සම්පූර්ණයි" else "Completed", fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.weight(1f))
                                    Text("${completed.size}/${roadmap.size}", color = NexusCyan, fontWeight = FontWeight.Bold)
                                }
                                LinearProgressIndicator(
                                    progress = { completed.size.toFloat() / roadmap.size.toFloat() },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = NexusCyan
                                )
                                roadmap.forEachIndexed { index, item ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Checkbox(
                                            checked = index in completed,
                                            onCheckedChange = { checked ->
                                                if (checked && index !in completed) completed.add(index)
                                                else completed.remove(index)
                                                roadmapPrefs.edit()
                                                    .putStringSet("completed_items", completed.map { it.toString() }.toSet())
                                                    .apply()
                                            }
                                        )
                                        Text(item, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    }
                                    if (index != roadmap.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                }
                                Text(
                                    if (sinhala) "ඔබගේ සලකුණු මෙම දුරකථනයේ ස්ථිරව සුරැකේ. ඒවා GitHub හි වැඩ අවසන් බව ස්වයංක්‍රීයව තහවුරු නොකරයි." else "Your checkmarks are saved on this device and do not automatically verify implementation status in GitHub.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                        OutlinedButton(onClick = { tab = Tab.TOOLS }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.ArrowBack, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (sinhala) "මෙවලම් වෙත ආපසු" else "Back to Tools")
                        }
                    }

                    Tab.SETTINGS -> {

                        ScreenTitle(
                            if (sinhala)
                                "NEXUS සැකසුම්"
                            else
                                "NEXUS Settings"
                        )

                        Card(
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp)
                        ) {

                            Column(
                                Modifier.padding(18.dp)
                            ) {

                                // LANGUAGE

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Icon(
                                        Icons.Default.Language,
                                        null,
                                        tint = NexusCyan
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Text(
                                        if (sinhala)
                                            "භාෂාව"
                                        else
                                            "Language",
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Text("සිංහල")

                                    Spacer(Modifier.width(10.dp))

                                    Switch(
                                        checked = sinhala,
                                        onCheckedChange = {
                                            sinhala = it
                                        }
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Text("English")
                                }

                                HorizontalDivider()

                                Spacer(Modifier.height(16.dp))

                                // APPEARANCE

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Icon(
                                        Icons.Default.Palette,
                                        null,
                                        tint = NexusCyan
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Text(
                                        if (sinhala)
                                            "පෙනුම"
                                        else
                                            "Appearance",
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = themeMode == "system",
                                        onClick = { themeMode = "system" },
                                        label = {
                                            Text(if (sinhala) "පද්ධතිය" else "System")
                                        }
                                    )
                                    FilterChip(
                                        selected = themeMode == "light",
                                        onClick = { themeMode = "light" },
                                        label = {
                                            Text(if (sinhala) "ආලෝක" else "Light")
                                        }
                                    )
                                    FilterChip(
                                        selected = themeMode == "dark",
                                        onClick = { themeMode = "dark" },
                                        label = {
                                            Text(if (sinhala) "අඳුරු" else "Dark")
                                        }
                                    )
                                }

                                HorizontalDivider()

                                Spacer(Modifier.height(16.dp))

                                // NEXUS VOICE ENGINE

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Icon(
                                        if (voiceEngineEnabled)
                                            Icons.Default.Mic
                                        else
                                            Icons.Default.MicOff,
                                        null,
                                        tint = if (voiceEngineEnabled)
                                            Color(0xFF39D98A)
                                        else
                                            NexusCyan,
                                        modifier = Modifier.size(28.dp)
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Column(
                                        Modifier.weight(1f)
                                    ) {

                                        Text(
                                            "NEXUS Voice Engine",
                                            fontWeight = FontWeight.Bold
                                        )

                                        Text(
                                            if (voiceEngineEnabled) {
                                                if (sinhala)
                                                    "Voice Engine ක්‍රියාත්මකයි"
                                                else
                                                    "Voice Engine Active"
                                            } else {
                                                if (sinhala)
                                                    "Voice Engine අක්‍රියයි"
                                                else
                                                    "Voice Engine Disabled"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Switch(
                                        checked = voiceEngineEnabled,
                                        onCheckedChange = { enabled ->

                                            if (enabled) {
                                                startVoiceEngine()
                                            } else {
                                                stopVoiceEngine()
                                            }
                                        }
                                    )
                                }

                                if (voicePermissionDenied) {

                                    Text(
                                        if (sinhala)
                                            "Voice Engine භාවිතයට Microphone අවසරය ලබා දෙන්න."
                                        else
                                            "Microphone permission is required to use Voice Engine.",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }

                                Text(
                                    if (sinhala)
                                        "Switch එක ON කළ විට NEXUS Voice Engine ආරම්භ වේ. OFF කළ විට එය නතර වේ."
                                    else
                                        "Turn ON to start the NEXUS Voice Engine. Turn OFF to stop it.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                HorizontalDivider()

                                Spacer(Modifier.height(16.dp))

                                // DATA SECURITY

                                Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {

                                    Icon(
                                        Icons.Default.Security,
                                        null,
                                        tint = NexusCyan
                                    )

                                    Spacer(Modifier.width(10.dp))

                                    Text(
                                        if (sinhala)
                                            "දත්ත ආරක්ෂාව"
                                        else
                                            "Data Security",
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Spacer(Modifier.height(8.dp))

                                Text(
                                    if (sinhala)
                                        "Chat, Notes, Saved Scripts සහ Smart Memories AES-256-GCM Encryption මඟින් ආරක්ෂා කර ඇත. Encryption Key එක Android Keystore තුළ ගබඩා වේ."
                                    else
                                        "Chat, Notes, Saved Scripts and Smart Memories use AES-256-GCM encryption. The encryption key is stored in Android Keystore.",

                                    style = MaterialTheme.typography.bodyMedium,

                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(Modifier.height(18.dp))

                                // ACCOUNT SESSION

                                Text(
                                    if (sinhala) "ගිණුම" else "Account",
                                    fontWeight = FontWeight.Bold
                                )

                                Text(
                                    if (sinhala) "මෙම උපාංගයෙන් ඔබගේ NEXUS AI සැසියෙන් ඉවත් වන්න." else "Sign out of your NEXUS AI session on this device.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                OutlinedButton(
                                    onClick = onLogout,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (sinhala) "ගිණුමෙන් ඉවත් වන්න" else "Sign out")
                                }

                                Spacer(Modifier.height(18.dp))

                                // APP INFORMATION

                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    NexusBlue,
                                                    NexusPurple,
                                                    NexusCyan
                                                )
                                            )
                                        )
                                        .padding(16.dp)
                                ) {

                                    Column {

                                        Text(
                                            "NEXUS AI",
                                            color = Color.White,
                                            fontWeight = FontWeight.Black,
                                            style = MaterialTheme.typography.titleLarge
                                        )

                                        Text(
                                            "Personal Intelligence • Secure Workspace",
                                            color = Color.White
                                        )

                                        Spacer(Modifier.height(5.dp))

                                        Text(
                                            "Designed for your digital life.",
                                            color = Color.White.copy(alpha = 0.85f),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// REUSABLE COMPONENTS

@Composable
private fun NexusLogo(size: Int) {

    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.34f).dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF07152F),
                        Color(0xFF173B79),
                        Color(0xFF4A2B83)
                    )
                )
            )
            .then(
                Modifier
                    .padding((size * 0.035f).dp)
            )
            .clip(RoundedCornerShape((size * 0.30f).dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(NexusCyan.copy(alpha = 0.20f), NexusBlue.copy(alpha = 0.10f))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize(0.94f)
                .border(
                    1.5.dp,
                    Brush.sweepGradient(
                        listOf(NexusCyan, NexusPurple, NexusBlue, NexusCyan)
                    ),
                    CircleShape
                )
        )
        Box(
            modifier = Modifier
                .fillMaxSize(0.78f)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(NexusBlue, NexusPurple, NexusCyan)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "N",
                color = Color.White,
                fontWeight = FontWeight.Black,
                style = MaterialTheme.typography.headlineMedium
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding((size * 0.13f).dp)
                .size((size * 0.13f).dp)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

@Composable
private fun ScreenTitle(title: String) {

    Text(
        title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.ExtraBold,
        color = MaterialTheme.colorScheme.onBackground
    )

    Spacer(Modifier.height(16.dp))
}

@Composable
private fun EmptyState(
    icon: ImageVector,
    message: String
) {

    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 60.dp),
        contentAlignment = Alignment.Center
    ) {

        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {

            Icon(
                icon,
                null,
                tint = NexusCyan,
                modifier = Modifier.size(55.dp)
            )

            Spacer(Modifier.height(12.dp))

            Text(
                message,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// CLICKABLE TOOL CARD

@Composable
private fun ToolCard(
    title: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit
) {

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),

        shape = RoundedCornerShape(20.dp),

        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),

        elevation = CardDefaults.cardElevation(4.dp)
    ) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(17.dp),

            verticalAlignment = Alignment.CenterVertically
        ) {

            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(NexusBlue, NexusPurple)
                        )
                    ),

                contentAlignment = Alignment.Center
            ) {

                Icon(
                    icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }

            Spacer(Modifier.width(14.dp))

            Column(
                Modifier.weight(1f)
            ) {

                Text(
                    title,
                    fontWeight = FontWeight.Bold
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Icon(
                Icons.Default.ArrowForward,
                contentDescription = "Open",
                tint = NexusCyan
            )
        }
    }
}
