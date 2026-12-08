package com.nexusai.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val PREFS = "nexus_local_data"
private const val CHAT_KEY = "chat_messages"
private const val HISTORY_KEY = "nexus_clean_chat_history_v2"
private const val LEGACY_HISTORY_KEY = "chat_conversations_v1"
private const val MEMORY_KEY = "nexus_smart_memories"
private const val KEY_ALIAS = "NEXUS_AI_ENCRYPTION_KEY"
private val Bg = Color(0xFF070B1D)
private val Panel = Color(0xFF111A35)
private val Blue = Color(0xFF397BFF)
private val Cyan = Color(0xFF48E0FF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NexusRoot() }
    }
}

// Keep the existing Android Keystore alias and AES-GCM data format so encrypted auth tokens remain readable.
private fun encryptionKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore")
    store.load(null)
    (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(
        KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build())
    return generator.generateKey()
}

internal fun encryptData(value: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
    return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
}

internal fun decryptData(value: String): String {
    val all = Base64.decode(value, Base64.NO_WRAP)
    require(all.size >= 28) { "Invalid encrypted data" }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
    return String(cipher.doFinal(all.copyOfRange(12, all.size)), Charsets.UTF_8)
}

private fun loadChat(context: Context, userId: String?): MutableList<String> {
    val welcome = mutableListOf("NEXUS AI වෙත සාදරයෙන් පිළිගනිමු! 💙")
    if (userId.isNullOrBlank()) return welcome
    val storedOwner = loadEncryptedOwner(context, LOCAL_OWNER_KEY) ?: loadEncryptedOwner(context, LEGACY_HISTORY_OWNER_KEY)
    if (storedOwner != null && storedOwner != userId) return welcome
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val history = prefs.getString(HISTORY_KEY, null) ?: prefs.getString(LEGACY_HISTORY_KEY, null)
    if (!history.isNullOrBlank()) try {
        val conversations = JSONArray(decryptData(history))
        val first = conversations.optJSONObject(0)
        val arr = first?.optJSONArray("messages")
        if (arr != null && arr.length() > 0) return MutableList(arr.length()) { arr.optString(it) }
    } catch (_: Exception) { /* preserve legacy chat below */ }

    val old = prefs.getString(CHAT_KEY, null)
    if (!old.isNullOrBlank()) try {
        val arr = JSONArray(decryptData(old))
        if (arr.length() > 0) return MutableList(arr.length()) { arr.optString(it) }
    } catch (_: Exception) {
        try {
            val arr = JSONArray(old)
            if (arr.length() > 0) return MutableList(arr.length()) { arr.optString(it) }
        } catch (_: Exception) { }
    }
    return welcome
}

private fun saveChat(
    context: Context,
    messages: List<String>,
    localId: String? = null,
    serverId: String? = null,
    ownerId: String? = null
) {
    try {
        val msgArray = JSONArray()
        messages.forEach { msgArray.put(it) }
        val title = messages.firstOrNull { it.startsWith("ඔබ: ") || it.startsWith("You: ") }
            ?.removePrefix("ඔබ: ")?.removePrefix("You: ")?.take(40) ?: "NEXUS AI Chat"
        val convo = JSONObject()
            .put("id", serverId ?: localId ?: "nexus-clean-chat")
            .put("title", title)
            .put("updatedAt", System.currentTimeMillis())
            .put("messages", msgArray)
        val arr = JSONArray().put(convo)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(HISTORY_KEY, encryptData(arr.toString())).apply()
        if (!localId.isNullOrBlank()) archiveCurrentChat(context, localId, serverId, ownerId, messages)
    } catch (_: Exception) { /* never clear existing data on save failure */ }
}

private const val ACTIVE_CONVERSATION_KEY = "nexus_active_conversation_id"
private const val LOCAL_ARCHIVE_KEY = "nexus_local_chat_archive_v1"
private const val LOCAL_ACTIVE_CHAT_KEY = "nexus_local_active_chat_id"
private const val LOCAL_OWNER_KEY = "nexus_local_owner_id"
private const val LEGACY_HISTORY_OWNER_KEY = "nexus_legacy_history_owner_id"
private const val LOCAL_MEMORIES_OWNER_KEY = "nexus_local_memories_owner_id"

private fun loadConversationId(context: Context): String? {
    val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(ACTIVE_CONVERSATION_KEY, null) ?: return null
    return try { decryptData(encrypted).takeIf { it.isNotBlank() } } catch (_: Exception) { null }
}

private fun saveConversationId(context: Context, id: String?) {
    val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
    if (id.isNullOrBlank()) edit.remove(ACTIVE_CONVERSATION_KEY)
    else edit.putString(ACTIVE_CONVERSATION_KEY, encryptData(id))
    edit.apply()
}

private fun loadLocalChatId(context: Context): String? {
    val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(LOCAL_ACTIVE_CHAT_KEY, null) ?: return null
    return try { decryptData(encrypted).takeIf { it.isNotBlank() } } catch (_: Exception) { null }
}

private fun saveLocalChatId(context: Context, id: String) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString(LOCAL_ACTIVE_CHAT_KEY, encryptData(id)).apply()
}

private fun loadEncryptedOwner(context: Context, key: String): String? {
    val value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) ?: return null
    return try { decryptData(value).takeIf { it.isNotBlank() } } catch (_: Exception) { null }
}

private fun saveEncryptedOwner(context: Context, key: String, ownerId: String) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString(key, encryptData(ownerId)).apply()
}

private fun supabaseUserIdFromToken(token: String): String? {
    return try {
        val payload = token.split(".").getOrNull(1) ?: return null
        val decoded = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        JSONObject(String(decoded, Charsets.UTF_8)).optString("sub").takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }
}

private fun archiveCurrentChat(context: Context, localId: String, serverId: String?, ownerId: String?, messages: List<String>) {
    if (ownerId.isNullOrBlank() || messages.none { it.startsWith("ඔබ: ") || it.startsWith("You: ") }) return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val existing = try {
        prefs.getString(LOCAL_ARCHIVE_KEY, null)?.let { JSONArray(decryptData(it)) } ?: JSONArray()
    } catch (_: Exception) { JSONArray() }
    val title = messages.firstOrNull { it.startsWith("ඔබ: ") || it.startsWith("You: ") }
        ?.removePrefix("ඔබ: ")?.removePrefix("You: ")?.trim()?.take(42).orEmpty()
        .ifBlank { "NEXUS AI Chat" }
    val messageArray = JSONArray()
    messages.forEach { messageArray.put(it) }
    val entry = JSONObject()
        .put("id", localId)
        .put("serverId", serverId ?: JSONObject.NULL)
        .put("ownerId", ownerId)
        .put("title", title)
        .put("updatedAt", System.currentTimeMillis())
        .put("messages", messageArray)
    val result = JSONArray().put(entry)
    for (i in 0 until existing.length()) {
        val item = existing.optJSONObject(i) ?: continue
        if (item.optString("id") != localId) result.put(item)
        if (result.length() >= 30) break
    }
    try { prefs.edit().putString(LOCAL_ARCHIVE_KEY, encryptData(result.toString())).apply() } catch (_: Exception) { }
}

private data class RemoteConversation(val id: String, val title: String, val localMessages: List<String>? = null, val serverAvailable: Boolean = true, val localId: String? = null)
private data class MemoryItem(val id: String?, val text: String, val category: String, val importance: Int, val local: Boolean)
private data class ChatResult(val reply: String, val conversationId: String?, val error: String?, val imageBase64: String? = null)
private data class ImageGenerationResult(val imageBase64: String?, val error: String?)
private data class EncodedReference(val base64: String, val mimeType: String = "image/jpeg")

private fun migrateLegacyLocalData(context: Context, ownerId: String) {
    if (loadEncryptedOwner(context, LEGACY_HISTORY_OWNER_KEY) != null) return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val archive = try {
        prefs.getString(LOCAL_ARCHIVE_KEY, null)?.let { JSONArray(decryptData(it)) } ?: JSONArray()
    } catch (_: Exception) { JSONArray() }

    // Claim any archive records created before owner scoping by the account currently signed in.
    for (i in 0 until archive.length()) {
        val item = archive.optJSONObject(i) ?: continue
        if (item.optString("ownerId").isBlank()) item.put("ownerId", ownerId)
    }

    val legacyEncrypted = prefs.getString(LEGACY_HISTORY_KEY, null)
    if (!legacyEncrypted.isNullOrBlank()) {
        try {
            val legacy = JSONArray(decryptData(legacyEncrypted))
            for (index in 0 until legacy.length()) {
                val item = legacy.optJSONObject(index) ?: continue
                val messages = item.optJSONArray("messages") ?: JSONArray()
                if (messages.length() == 0) continue
                val id = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
                val exists = (0 until archive.length()).any { archive.optJSONObject(it)?.optString("id") == id }
                if (exists) continue
                archive.put(JSONObject()
                    .put("id", id)
                    .put("serverId", id)
                    .put("ownerId", ownerId)
                    .put("title", item.optString("title").ifBlank { "NEXUS AI Chat" })
                    .put("updatedAt", item.optLong("updatedAt", System.currentTimeMillis()))
                    .put("messages", messages))
            }
        } catch (_: Exception) { }
    }

    // Preserve the old single-chat key too, if it contains a conversation not already in history.
    val oldChat = prefs.getString(CHAT_KEY, null)
    if (!oldChat.isNullOrBlank()) {
        val messages = try { JSONArray(decryptData(oldChat)) } catch (_: Exception) {
            try { JSONArray(oldChat) } catch (_: Exception) { JSONArray() }
        }
        val hasUser = (0 until messages.length()).any {
            val line = messages.optString(it)
            line.startsWith("ඔබ: ") || line.startsWith("You: ")
        }
        val duplicate = (0 until archive.length()).any { index ->
            val saved = archive.optJSONObject(index)?.optJSONArray("messages")
            saved != null && saved.toString() == messages.toString()
        }
        if (hasUser && !duplicate) {
            val localId = java.util.UUID.randomUUID().toString()
            archive.put(JSONObject()
                .put("id", localId)
                .put("serverId", JSONObject.NULL)
                .put("ownerId", ownerId)
                .put("title", "Previous local chat")
                .put("updatedAt", System.currentTimeMillis())
                .put("messages", messages))
        }
    }

    try { prefs.edit().putString(LOCAL_ARCHIVE_KEY, encryptData(archive.toString())).apply() } catch (_: Exception) { }
    saveEncryptedOwner(context, LEGACY_HISTORY_OWNER_KEY, ownerId)
    if (loadEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY) == null) {
        saveEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY, ownerId)
    }
}

private fun loadLocalConversations(context: Context, ownerId: String?): List<RemoteConversation> {
    if (ownerId.isNullOrBlank()) return emptyList()
    val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(LOCAL_ARCHIVE_KEY, null) ?: return emptyList()
    return try {
        val array = JSONArray(decryptData(encrypted))
        val result = linkedMapOf<String, RemoteConversation>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("ownerId") != ownerId) continue
            val messagesArray = item.optJSONArray("messages") ?: JSONArray()
            val messages = List(messagesArray.length()) { messagesArray.optString(it) }.filter { it.isNotBlank() }
            if (messages.isEmpty()) continue
            val localId = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
            val serverId = item.optString("serverId").takeIf { it.isNotBlank() && it != "null" }
            val id = serverId ?: localId
            val title = item.optString("title").ifBlank {
                messages.firstOrNull { it.startsWith("ඔබ: ") || it.startsWith("You: ") }
                    ?.removePrefix("ඔබ: ")?.removePrefix("You: ")?.take(42) ?: "NEXUS AI Chat"
            }
            result[id] = RemoteConversation(id, title, messages, serverId != null, localId)
        }
        result.values.toList()
    } catch (_: Exception) { emptyList() }
}

private fun storeGeneratedImage(context: Context, id: String, imageBase64: String) {
    context.openFileOutput("nexus_generated_" + id + ".enc", Context.MODE_PRIVATE).use {
        it.write(encryptData(imageBase64).toByteArray(Charsets.UTF_8))
    }
}

private fun decodeGeneratedBitmap(imageBase64: String): Bitmap? {
    return try {
        val bytes = Base64.decode(imageBase64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) { null }
}

private fun loadGeneratedImageBitmaps(context: Context, messages: List<String>): Map<String, Bitmap> {
    val result = mutableMapOf<String, Bitmap>()
    messages.forEach { line ->
        if (line.startsWith("NEXUS_IMAGE:")) {
            val id = line.removePrefix("NEXUS_IMAGE:").trim()
            if (id.isBlank() || id.length > 80 || runCatching { java.util.UUID.fromString(id) }.isFailure) return@forEach
            try {
                val encrypted = context.openFileInput("nexus_generated_" + id + ".enc")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                decodeGeneratedBitmap(decryptData(encrypted))?.let { result[id] = it }
            } catch (_: Exception) { }
        } else if (line.startsWith("NEXUS_IMAGE_FILE:")) {
            val path = line.removePrefix("NEXUS_IMAGE_FILE:").trim()
            try {
                val imageDirectory = java.io.File(context.filesDir, "generated_chat_images").canonicalFile
                val file = java.io.File(path).canonicalFile
                if (file.path.startsWith(imageDirectory.path + java.io.File.separator) &&
                    file.isFile && file.length() in 1..6000000L) {
                    BitmapFactory.decodeFile(file.path)?.let { result["LEGACY_IMAGE:" + path.hashCode()] = it }
                }
            } catch (_: Exception) { }
        }
    }
    return result
}

private fun encodeReferenceImage(context: Context, uri: Uri): EncodedReference {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsStream = context.contentResolver.openInputStream(uri)
        ?: throw IllegalStateException("රූපය විවෘත කළ නොහැක.")
    boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 40000000L) {
        throw IllegalStateException("රූපයේ ප්‍රමාණය සහාය නොදක්වයි.")
    }
    var sample = 1
    while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: throw IllegalStateException("රූපය කියවිය නොහැක.")
    val maxDimension = maxOf(bitmap.width, bitmap.height)
    val resized = if (maxDimension > 511) {
        val scale = 511f / maxDimension
        Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    } else bitmap
    val output = ByteArrayOutputStream()
    resized.compress(Bitmap.CompressFormat.JPEG, 80, output)
    var bytes = output.toByteArray()
    if (bytes.size > 650000) {
        output.reset()
        resized.compress(Bitmap.CompressFormat.JPEG, 70, output)
        bytes = output.toByteArray()
    }
    if (bytes.size > 650000) {
        output.reset()
        resized.compress(Bitmap.CompressFormat.JPEG, 60, output)
        bytes = output.toByteArray()
    }
    if (resized !== bitmap) resized.recycle()
    bitmap.recycle()
    if (bytes.size > 650000) throw IllegalStateException("Reference image is too large after compression.")
    return EncodedReference(Base64.encodeToString(bytes, Base64.NO_WRAP))
}

private fun userMemoryKey(userId: String): String = MEMORY_KEY + "_user_" + userId

private fun readMemories(context: Context, userId: String?): JSONArray {
    if (userId.isNullOrBlank()) return JSONArray()
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val userEncrypted = prefs.getString(userMemoryKey(userId), null)
    if (!userEncrypted.isNullOrBlank()) {
        return try { JSONArray(decryptData(userEncrypted)) } catch (_: Exception) { JSONArray() }
    }
    val memoryOwner = loadEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY)
    if (memoryOwner == null) saveEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY, userId)
    else if (memoryOwner != userId) return JSONArray()
    val encrypted = prefs.getString(MEMORY_KEY, null) ?: return JSONArray()
    return try { JSONArray(decryptData(encrypted)) } catch (_: Exception) { JSONArray() }
}

private fun loadLocalMemoryItems(context: Context, userId: String?): List<MemoryItem> {
    val array = readMemories(context, userId)
    val result = mutableListOf<MemoryItem>()
    for (i in 0 until array.length()) {
        val item = array.opt(i)
        val memory = if (item is String) item else (item as? JSONObject)?.optString("memory").orEmpty()
        if (memory.isNotBlank()) result += MemoryItem(null, memory, "general", 3, true)
    }
    return result
}

private fun saveLocalMemory(context: Context, userId: String?, text: String): Boolean {
    if (userId.isNullOrBlank() || text.isBlank()) return false
    val current = readMemories(context, userId)
    val values = mutableListOf<String>()
    for (i in 0 until current.length()) {
        val item = current.opt(i)
        val value = if (item is String) item else (item as? JSONObject)?.optString("memory").orEmpty()
        if (value.isNotBlank()) values += value
    }
    if (values.any { it.equals(text.trim(), ignoreCase = true) }) return false
    values.add(0, text.trim().take(500))
    val array = JSONArray()
    values.take(30).forEach { array.put(it) }
    return try {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(userMemoryKey(userId), encryptData(array.toString())).apply()
        true
    } catch (_: Exception) { false }
}

private fun removeLocalMemory(context: Context, userId: String?, text: String) {
    if (userId.isNullOrBlank()) return
    val current = readMemories(context, userId)
    val array = JSONArray()
    for (i in 0 until current.length()) {
        val item = current.opt(i)
        val value = if (item is String) item else (item as? JSONObject)?.optString("memory").orEmpty()
        if (value.isNotBlank() && !value.equals(text, ignoreCase = true)) array.put(value)
    }
    try {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(userMemoryKey(userId), encryptData(array.toString())).apply()
    } catch (_: Exception) { }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CleanChatApp(accessToken: String, onLogout: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val currentUserId = remember(accessToken) { supabaseUserIdFromToken(accessToken) }
    val storedOwnerId = remember { loadEncryptedOwner(context, LOCAL_OWNER_KEY) ?: loadEncryptedOwner(context, LEGACY_HISTORY_OWNER_KEY) }
    val accountChanged = storedOwnerId != null && storedOwnerId != currentUserId
    var messages by remember { mutableStateOf(loadChat(context, currentUserId).toList()) }
    var conversationId by remember { mutableStateOf(if (accountChanged) null else loadConversationId(context)) }
    var localChatId by remember { mutableStateOf(if (accountChanged) java.util.UUID.randomUUID().toString() else loadLocalChatId(context) ?: java.util.UUID.randomUUID().toString()) }
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var historyLoading by remember { mutableStateOf(false) }
    var remoteConversations by remember { mutableStateOf(emptyList<RemoteConversation>()) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var memoryItems by remember { mutableStateOf(emptyList<MemoryItem>()) }
    var memoryText by remember { mutableStateOf("") }
    var memoryLoading by remember { mutableStateOf(false) }
    var memorySaving by remember { mutableStateOf(false) }
    var memoryError by remember { mutableStateOf("") }
    var showImageStudio by remember { mutableStateOf(false) }
    var imagePrompt by remember { mutableStateOf("") }
    var imageAspectRatio by remember { mutableStateOf("1:1") }
    var referenceImages by remember { mutableStateOf(emptyList<EncodedReference>()) }
    var imageGenerating by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf("") }
    var imageUsageInfo by remember { mutableStateOf("") }
    var imageUsageLoading by remember { mutableStateOf(false) }
    var imageBitmaps by remember { mutableStateOf(emptyMap<String, Bitmap>()) }

    val referencePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                imageError = ""
                try {
                    if (referenceImages.size >= 4) {
                        imageError = "එකවර reference images 4ක් පමණක් එක් කළ හැක."
                    } else {
                        val encoded = withContext(Dispatchers.IO) { encodeReferenceImage(context, uri) }
                        referenceImages = referenceImages + encoded
                    }
                } catch (e: Exception) {
                    imageError = e.localizedMessage ?: "Reference image කියවිය නොහැක."
                }
            }
        }
    }

    LaunchedEffect(currentUserId) {
        if (!currentUserId.isNullOrBlank()) {
            migrateLegacyLocalData(context, currentUserId)
            saveEncryptedOwner(context, LOCAL_OWNER_KEY, currentUserId)
            if (accountChanged) {
                saveConversationId(context, null)
                saveChat(context, messages, localChatId, null, currentUserId)
            }
            if (loadEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY) == null) {
                saveEncryptedOwner(context, LOCAL_MEMORIES_OWNER_KEY, currentUserId)
            }
        }
    }
    LaunchedEffect(localChatId) { saveLocalChatId(context, localChatId) }
    LaunchedEffect(messages) {
        imageBitmaps = withContext(Dispatchers.IO) { loadGeneratedImageBitmaps(context, messages) }
    }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex) }

    MaterialTheme(colorScheme = darkColorScheme(primary = Blue, secondary = Cyan, background = Bg, surface = Panel)) {
        Scaffold(
            containerColor = Bg,
            topBar = {
                TopAppBar(
                    title = { Column { Text("NEXUS AI", fontWeight = FontWeight.Bold); Text("Chat", style = MaterialTheme.typography.labelSmall, color = Cyan) } },
                    actions = {
                        TextButton(onClick = {
                            if (!sending) {
                                archiveCurrentChat(context, localChatId, conversationId, currentUserId, messages)
                                localChatId = java.util.UUID.randomUUID().toString()
                                saveLocalChatId(context, localChatId)
                                conversationId = null
                                saveConversationId(context, null)
                                messages = listOf("NEXUS AI වෙත සාදරයෙන් පිළිගනිමු! 💙")
                                saveChat(context, messages, localChatId, null, currentUserId)
                                error = ""
                            }
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("New", color = Color.White) }
                        TextButton(onClick = {
                            showMemoryDialog = true
                            scope.launch {
                                memoryLoading = true
                                memoryError = ""
                                val localItems = withContext(Dispatchers.IO) {
                                    loadLocalMemoryItems(context, currentUserId)
                                }
                                try {
                                    val json = withContext(Dispatchers.IO) {
                                        apiRequest(context, accessToken, "/memories")
                                    }
                                    val array = json.optJSONArray("memories") ?: JSONArray()
                                    val remoteItems = List(array.length()) { index ->
                                        val item = array.optJSONObject(index) ?: JSONObject()
                                        MemoryItem(
                                            item.optString("id").takeIf { it.isNotBlank() },
                                            item.optString("memory"),
                                            item.optString("category", "general"),
                                            item.optInt("importance", 3),
                                            false
                                        )
                                    }.filter { it.text.isNotBlank() }
                                    val remoteTexts = remoteItems.map { it.text.lowercase() }.toSet()
                                    memoryItems = remoteItems + localItems.filter { it.text.lowercase() !in remoteTexts }
                                } catch (e: Exception) {
                                    memoryItems = localItems
                                    memoryError = "Cloud memories unavailable; showing encrypted local memories."
                                }
                                memoryLoading = false
                            }
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Mem", color = Cyan) }
                        TextButton(onClick = {
                            showImageStudio = true
                            scope.launch {
                                imageUsageLoading = true
                                try {
                                    val usage = withContext(Dispatchers.IO) {
                                        apiRequest(context, accessToken, "/image-usage")
                                    }
                                    imageUsageInfo = "Neurons used: " + usage.optDouble("usedNeurons").toInt() +
                                        " / " + usage.optInt("dailyFreeNeurons") + " • remaining: " +
                                        usage.optDouble("remainingNeurons").toInt()
                                } catch (_: Exception) {
                                    imageUsageInfo = "Neurons usage unavailable"
                                }
                                imageUsageLoading = false
                            }
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Img", color = Cyan) }
                        TextButton(onClick = {
                            scope.launch {
                                historyLoading = true
                                val loaded = withContext(Dispatchers.IO) { fetchConversations(context, accessToken) }
                                val local = withContext(Dispatchers.IO) { loadLocalConversations(context, currentUserId) }
                                if (loaded.error == null) {
                                    val localById = local.associateBy { it.id }
                                    val remoteIds = loaded.items.map { it.id }.toSet()
                                    remoteConversations = loaded.items.map { remote ->
                                        localById[remote.id]?.copy(serverAvailable = true) ?: remote
                                    } + local.filter { it.id !in remoteIds }
                                } else {
                                    remoteConversations = local
                                    error = loaded.error
                                }
                                historyLoading = false
                                showHistory = true
                            }
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Hist", color = Cyan) }
                        TextButton(onClick = {
                            archiveCurrentChat(context, localChatId, conversationId, currentUserId, messages)
                            localChatId = java.util.UUID.randomUUID().toString()
                            saveLocalChatId(context, localChatId)
                            saveConversationId(context, null)
                            messages = listOf("NEXUS AI වෙත සාදරයෙන් පිළිගනිමු! 💙")
                            saveChat(context, messages, localChatId, null, currentUserId)
                            onLogout()
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Out", color = Color.White) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Panel)
                )
            },
            bottomBar = {
                Surface(color = Panel) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            OutlinedTextField(
                                value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                                placeholder = { Text("ඔබගේ පණිවිඩය...") }, maxLines = 5,
                                shape = RoundedCornerShape(20.dp), enabled = !sending
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                enabled = input.isNotBlank() && !sending,
                                onClick = {
                                    val text = input.trim()
                                    val previous = messages
                                    messages = previous + "ඔබ: $text"
                                    saveChat(context, messages, localChatId, conversationId, currentUserId)
                                    input = ""; error = ""; sending = true
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) { sendChat(context, accessToken, text, previous, conversationId, currentUserId) }
                                        if (result.conversationId != null) {
                                            conversationId = result.conversationId
                                            saveConversationId(context, result.conversationId)
                                        }
                                        if (result.error != null) {
                                            error = result.error
                                        } else {
                                            if (result.reply.isNotBlank()) messages = messages + result.reply
                                            if (result.imageBase64 != null) {
                                                val imageId = java.util.UUID.randomUUID().toString()
                                                val bitmap = withContext(Dispatchers.IO) {
                                                    try {
                                                        storeGeneratedImage(context, imageId, result.imageBase64)
                                                        decodeGeneratedBitmap(result.imageBase64)
                                                    } catch (_: Exception) { null }
                                                }
                                                if (bitmap != null) {
                                                    imageBitmaps = imageBitmaps + (imageId to bitmap)
                                                    messages = messages + "NEXUS_IMAGE:" + imageId
                                                } else {
                                                    error = "Generated image could not be opened."
                                                }
                                            }
                                            saveChat(context, messages, localChatId, conversationId, currentUserId)
                                        }
                                        sending = false
                                    }
                                },
                                modifier = Modifier.height(56.dp), shape = RoundedCornerShape(18.dp)
                            ) { if (sending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Send") }
                        }
                        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        ) { padding ->
            LazyColumn(
                state = listState, modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages) { line ->
                    if (line.startsWith("NEXUS_IMAGE:") || line.startsWith("NEXUS_IMAGE_FILE:")) {
                        val imageId = if (line.startsWith("NEXUS_IMAGE:")) {
                            line.removePrefix("NEXUS_IMAGE:").trim()
                        } else {
                            "LEGACY_IMAGE:" + line.removePrefix("NEXUS_IMAGE_FILE:").trim().hashCode()
                        }
                        val bitmap = imageBitmaps[imageId]
                        if (bitmap != null) {
                            Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Generated image",
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp).padding(8.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                        } else {
                            Text("Generated image preview is not available on this device.", color = Cyan, modifier = Modifier.padding(8.dp))
                        }
                    } else {
                        val user = line.startsWith("ඔබ: ") || line.startsWith("You: ")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
                            Surface(color = if (user) Blue else Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                                Text(line.removePrefix("ඔබ: ").removePrefix("You: "), color = Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp))
                            }
                        }
                    }
                }
                if (sending) item { Text("NEXUS AI පිළිතුර සකස් කරමින්...", color = Cyan, modifier = Modifier.padding(8.dp)) }
            }
        }
        if (showHistory) {
            AlertDialog(
                onDismissRequest = { showHistory = false },
                title = { Text("Chat History") },
                text = {
                    Column {
                        if (historyLoading) {
                            CircularProgressIndicator()
                        } else if (remoteConversations.isEmpty()) {
                            Text("පෙර සංවාද නොමැත.")
                        } else {
                            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                                items(remoteConversations, key = { it.id }) { item ->
                                    TextButton(onClick = {
                                        if (item.localMessages != null) {
                                            archiveCurrentChat(context, localChatId, conversationId, currentUserId, messages)
                                            messages = item.localMessages
                                            localChatId = item.localId ?: item.id
                                            saveLocalChatId(context, localChatId)
                                            conversationId = if (item.serverAvailable) item.id else null
                                            saveConversationId(context, conversationId)
                                            saveChat(context, messages, localChatId, conversationId, currentUserId)
                                            error = ""
                                            showHistory = false
                                        } else {
                                            scope.launch {
                                                archiveCurrentChat(context, localChatId, conversationId, currentUserId, messages)
                                                historyLoading = true
                                                val loaded = withContext(Dispatchers.IO) {
                                                    fetchConversationMessages(context, accessToken, item.id)
                                                }
                                                if (loaded.error == null) {
                                                    messages = loaded.messages
                                                    localChatId = item.id
                                                    saveLocalChatId(context, localChatId)
                                                    conversationId = item.id
                                                    saveConversationId(context, item.id)
                                                    saveChat(context, messages, localChatId, conversationId, currentUserId)
                                                    error = ""
                                                    showHistory = false
                                                } else error = loaded.error
                                                historyLoading = false
                                            }
                                        }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text(item.title, maxLines = 2, modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Close") } }
            )
        }
        if (showMemoryDialog) {
            AlertDialog(
                onDismissRequest = { if (!memorySaving) showMemoryDialog = false },
                title = { Text("Memory") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (memoryLoading) {
                            CircularProgressIndicator()
                        } else if (memoryItems.isEmpty()) {
                            Text("No saved memories yet.")
                        } else {
                            LazyColumn(Modifier.heightIn(max = 280.dp)) {
                                items(memoryItems, key = { it.id ?: it.text }) { item ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(item.text, color = Color.White, maxLines = 3)
                                            Text(
                                                if (item.local) "Encrypted local" else "Cloud memory",
                                                color = Cyan,
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        TextButton(onClick = {
                                            if (item.local || item.id.isNullOrBlank()) {
                                                removeLocalMemory(context, currentUserId, item.text)
                                                memoryItems = memoryItems.filterNot { it.text == item.text && it.local }
                                            } else {
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO) {
                                                            apiRequest(context, accessToken, "/memories/" + item.id, "DELETE")
                                                        }
                                                        removeLocalMemory(context, currentUserId, item.text)
                                                        memoryItems = memoryItems.filterNot { it.text == item.text }
                                                        memoryError = ""
                                                    } catch (_: Exception) {
                                                        memoryError = "Cloud memory could not be deleted."
                                                    }
                                                }
                                            }
                                        }, enabled = !memorySaving) { Text("Remove") }
                                    }
                                    Divider(color = Panel)
                                }
                            }
                        }
                        OutlinedTextField(
                            value = memoryText,
                            onValueChange = { memoryText = it.take(500) },
                            label = { Text("Add a memory") },
                            placeholder = { Text("Something NEXO should remember...") },
                            minLines = 2,
                            maxLines = 3,
                            enabled = !memorySaving
                        )
                        if (memoryError.isNotBlank()) {
                            Text(memoryError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = memoryText.isNotBlank() && !memorySaving && !memoryLoading,
                        onClick = {
                            val text = memoryText.trim()
                            if (saveLocalMemory(context, currentUserId, text)) {
                                memoryItems = listOf(MemoryItem(null, text, "general", 3, true)) +
                                    memoryItems.filterNot { it.text.equals(text, ignoreCase = true) }
                                memoryText = ""
                                memoryError = "Saved locally. Syncing to cloud..."
                                memorySaving = true
                                scope.launch {
                                    try {
                                        val saved = withContext(Dispatchers.IO) {
                                            apiRequest(
                                                context,
                                                accessToken,
                                                "/memories",
                                                "POST",
                                                JSONObject().put("memory", text).put("category", "general").put("importance", 3)
                                            )
                                        }
                                        val item = saved.optJSONObject("memory")
                                        if (item != null) {
                                            val cloudItem = MemoryItem(
                                                item.optString("id").takeIf { it.isNotBlank() },
                                                item.optString("memory", text),
                                                item.optString("category", "general"),
                                                item.optInt("importance", 3),
                                                false
                                            )
                                            memoryItems = memoryItems.map {
                                                if (it.local && it.text.equals(text, ignoreCase = true)) cloudItem else it
                                            }
                                            memoryError = if (saved.optBoolean("embeddingStored", true)) {
                                                "Memory saved to cloud and local storage."
                                            } else {
                                                "Memory saved; semantic embedding will be retried later."
                                            }
                                        } else memoryError = "Saved locally; cloud response was incomplete."
                                    } catch (_: Exception) {
                                        memoryError = "Saved locally; cloud sync is unavailable."
                                    }
                                    memorySaving = false
                                }
                            } else {
                                memoryError = "That memory is already saved locally or could not be stored."
                            }
                        }
                    ) {
                        if (memorySaving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text("Save memory")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showMemoryDialog = false }, enabled = !memorySaving) { Text("Close") }
                }
            )
        }
        if (showImageStudio) {
            AlertDialog(
                onDismissRequest = { if (!imageGenerating) showImageStudio = false },
                title = { Text("Image Generation Studio") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = imagePrompt,
                            onValueChange = { imagePrompt = it },
                            label = { Text("Image prompt") },
                            placeholder = { Text("Describe the image you want...") },
                            minLines = 3,
                            maxLines = 5,
                            enabled = !imageGenerating
                        )
                        Text("Aspect ratio", style = MaterialTheme.typography.labelMedium)
                        if (imageUsageLoading) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("Checking Neurons...", style = MaterialTheme.typography.bodySmall)
                            }
                        } else if (imageUsageInfo.isNotBlank()) {
                            Text(imageUsageInfo, color = Cyan, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf("1:1", "16:9", "9:16").forEach { ratio ->
                                if (imageAspectRatio == ratio) {
                                    Button(onClick = { imageAspectRatio = ratio }, enabled = !imageGenerating) { Text(ratio) }
                                } else {
                                    OutlinedButton(onClick = { imageAspectRatio = ratio }, enabled = !imageGenerating) { Text(ratio) }
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { referencePicker.launch("image/*") },
                            enabled = !imageGenerating && referenceImages.size < 4,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Add reference image (${referenceImages.size}/4)") }
                        referenceImages.forEachIndexed { index, _ ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Reference image ${index + 1}", color = Cyan, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    referenceImages = referenceImages.filterIndexed { itemIndex, _ -> itemIndex != index }
                                }, enabled = !imageGenerating) { Text("Remove") }
                            }
                        }
                        if (imageError.isNotBlank()) Text(imageError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (imageGenerating) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("රූපය නිර්මාණය කරමින්...", color = Cyan)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = imagePrompt.isNotBlank() && !imageGenerating,
                        onClick = {
                            val promptText = imagePrompt.trim()
                            val ratio = imageAspectRatio
                            val references = referenceImages
                            imageGenerating = true
                            imageError = ""
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    generateImageRequest(context, accessToken, promptText, ratio, references)
                                }
                                if (result.error != null || result.imageBase64 == null) {
                                    imageError = result.error ?: "රූපය ලබාගත නොහැක."
                                } else {
                                    val id = java.util.UUID.randomUUID().toString()
                                    val bitmap = withContext(Dispatchers.IO) {
                                        try {
                                            storeGeneratedImage(context, id, result.imageBase64)
                                            decodeGeneratedBitmap(result.imageBase64)
                                        } catch (_: Exception) { null }
                                    }
                                    if (bitmap != null) {
                                        imageBitmaps = imageBitmaps + (id to bitmap)
                                        messages = messages + "ඔබ: Image prompt: " + promptText + " (" + ratio + ")"
                                        messages = messages + "NEXUS_IMAGE:" + id
                                        saveChat(context, messages, localChatId, conversationId, currentUserId)
                                        showImageStudio = false
                                        imagePrompt = ""
                                        referenceImages = emptyList()
                                    } else {
                                        imageError = "නිර්මාණය කළ රූපය විවෘත කළ නොහැක."
                                    }
                                }
                                imageGenerating = false
                            }
                        }
                    ) { Text("Generate") }
                },
                dismissButton = {
                    TextButton(onClick = { showImageStudio = false }, enabled = !imageGenerating) { Text("Cancel") }
                }
            )
        }
    }
}

private data class ConversationLoadResult(val items: List<RemoteConversation>, val error: String?)
private data class MessagesLoadResult(val messages: List<String>, val error: String?)

private fun apiRequest(
    context: Context,
    token: String,
    path: String,
    method: String = "GET",
    body: JSONObject? = null
): JSONObject {
    val connection = (URL(BuildConfig.BACKEND_BASE_URL.trimEnd('/') + path).openConnection() as HttpURLConnection)
    try {
        connection.requestMethod = method
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Authorization", "Bearer ${NexusAuthManager.refreshAccessToken(context, token)}")
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
        if (code !in 200..299 || !json.optBoolean("success", code in 200..299)) {
            throw IllegalStateException(json.optString("error").ifBlank { "HTTP $code" })
        }
        return json
    } finally { connection.disconnect() }
}

private fun fetchConversations(context: Context, token: String): ConversationLoadResult {
    return try {
        val json = apiRequest(context, token, "/conversations")
        val array = json.optJSONArray("conversations") ?: JSONArray()
        val items = List(array.length()) { index ->
            val item = array.optJSONObject(index) ?: JSONObject()
            RemoteConversation(item.optString("id"), item.optString("title").ifBlank { "NEXUS AI Chat" })
        }.filter { it.id.isNotBlank() }
        ConversationLoadResult(items, null)
    } catch (e: Exception) {
        ConversationLoadResult(emptyList(), e.localizedMessage ?: "History ලබාගත නොහැක.")
    }
}

private fun fetchConversationMessages(context: Context, token: String, id: String): MessagesLoadResult {
    return try {
        val encoded = java.net.URLEncoder.encode(id, "UTF-8")
        val json = apiRequest(context, token, "/conversations/" + encoded + "/messages")
        val array = json.optJSONArray("messages") ?: JSONArray()
        val lines = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val role = item.optString("role")
            val content = item.optString("content")
            if (content.isNotBlank()) lines += if (role == "user") "ඔබ: $content" else content
        }
        MessagesLoadResult(lines.ifEmpty { listOf("NEXUS AI Chat") }, null)
    } catch (e: Exception) {
        MessagesLoadResult(emptyList(), e.localizedMessage ?: "සංවාදය ලබාගත නොහැක.")
    }
}

private fun generateImageRequest(
    context: Context,
    token: String,
    prompt: String,
    aspectRatio: String,
    references: List<EncodedReference>
): ImageGenerationResult {
    var connection: HttpURLConnection? = null
    return try {
        connection = (URL(BuildConfig.BACKEND_BASE_URL.trimEnd('/') + "/generate-image")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 120000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${NexusAuthManager.refreshAccessToken(context, token)}")
        }
        val body = JSONObject()
            .put("prompt", prompt)
            .put("aspectRatio", aspectRatio)
        if (references.isNotEmpty()) {
            val imageArray = JSONArray()
            val mimeArray = JSONArray()
            references.take(4).forEach { image ->
                imageArray.put(image.base64)
                mimeArray.put(image.mimeType)
            }
            body.put("referenceImagesBase64", imageArray)
            body.put("referenceImageMimeTypes", mimeArray)
        }
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val json = try { JSONObject(response) } catch (_: Exception) { JSONObject() }
        if (code !in 200..299 || !json.optBoolean("success", code in 200..299)) {
            ImageGenerationResult(null, json.optString("error").ifBlank { "Image generation failed (HTTP $code)." })
        } else {
            ImageGenerationResult(
                json.optString("imageBase64").takeIf { it.isNotBlank() },
                null
            )
        }
    } catch (e: Exception) {
        ImageGenerationResult(null, e.localizedMessage ?: "Image generation request failed.")
    } finally { connection?.disconnect() }
}

private fun sendChat(context: Context, token: String, message: String, prior: List<String>, conversationId: String?, userId: String?): ChatResult {
    var connection: HttpURLConnection? = null
    return try {
        connection = (URL(BuildConfig.BACKEND_BASE_URL.trimEnd('/') + "/chat").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 20000; readTimeout = 120000; doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${NexusAuthManager.refreshAccessToken(context, token)}")
        }
        val history = JSONArray()
        prior.takeLast(12).forEach { line ->
            val user = line.startsWith("ඔබ: ") || line.startsWith("You: ")
            history.put(JSONObject().put("role", if (user) "user" else "model")
                .put("text", line.removePrefix("ඔබ: ").removePrefix("You: ").trim()))
        }
        val body = JSONObject().put("message", message).put("history", history).put("memory", readMemories(context, userId))
        if (!conversationId.isNullOrBlank()) body.put("conversationId", conversationId)
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val json = try { JSONObject(response) } catch (_: Exception) { JSONObject() }
        val returnedId = json.optString("conversationId").takeIf { it.isNotBlank() } ?: conversationId
        if (code !in 200..299 || !json.optBoolean("success", code in 200..299)) {
            ChatResult("", returnedId, json.optString("reply").ifBlank {
                json.optString("error").ifBlank { "AI සේවාවේ දෝෂයක් (HTTP $code)." }
            })
        } else {
            ChatResult(
                json.optString("reply", json.optString("response")).ifBlank { "AI වෙතින් පිළිතුරක් ලැබුණේ නැහැ." },
                returnedId,
                null,
                json.optString("imageBase64").takeIf { it.isNotBlank() }
            )
        }
    } catch (e: Exception) {
        ChatResult("", conversationId, e.localizedMessage ?: "සම්බන්ධතාවය අසාර්ථකයි.")
    } finally { connection?.disconnect() }
}
