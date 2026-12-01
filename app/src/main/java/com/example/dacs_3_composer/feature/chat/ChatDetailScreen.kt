package com.example.dacs_3_composer.feature.chat

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.dacs_3_composer.core.model.ChatMessage
import com.example.dacs_3_composer.core.model.MessageType
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.awaitCancellation
import java.text.SimpleDateFormat

private val ChatBlue = Color(0xFF2159BC)
private val ChatBlueDark = Color(0xFF163D85)
private val ChatBg = Color(0xFFF4F7FB)
private val ChatBorder = Color(0xFFDCE5F2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    conversationId: String,
    onBackClick: () -> Unit
) {
    val viewModel: ChatViewModel = viewModel(factory = ChatViewModel.Factory)

    val messages by viewModel.messages.collectAsState()
    val isUploading by viewModel.isUploading.collectAsState()
    val error by viewModel.error.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val usersInfo by viewModel.usersInfo.collectAsState()
    val myUserRole by viewModel.userRole.collectAsState()

    val context = LocalContext.current
    val scrollState = rememberLazyListState()
    var inputText by remember { mutableStateOf("") }
    var pendingImageUri by remember { mutableStateOf<Uri?>(null) }
    var pendingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var fullscreenImageUrl by remember { mutableStateOf<String?>(null) }

    val currentUid = FirebaseAuth.getInstance().currentUser?.uid ?: ""

    val currentChat = remember(conversations, conversationId) {
        conversations.find { it.id == conversationId }
    }
    val otherUid = remember(currentChat, currentUid) {
        currentChat?.participants?.firstOrNull { it != currentUid }
    }
    val otherUser = remember(usersInfo, otherUid) {
        otherUid?.let { usersInfo[it] }
    }

    val displayName = remember(currentChat, otherUser, myUserRole) {
        if (currentChat?.type == "SUPPORT" && myUserRole.lowercase() != "admin") {
            "Hỗ trợ FoodHub"
        } else {
            otherUser?.getDisplayName() ?: "Người dùng"
        }
    }

    val displayRole = remember(currentChat, otherUser, myUserRole) {
        if (currentChat?.type == "SUPPORT" && myUserRole.lowercase() != "admin") {
            "Chăm sóc khách hàng"
        } else {
            val role = otherUser?.role ?: "Đối tác"
            when (role.lowercase()) {
                "user" -> "Khách hàng"
                "restaurant" -> "Nhà hàng"
                "shipper" -> "Tài xế giao hàng"
                "admin" -> "Quản trị viên"
                else -> role
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            pendingBitmap = null
            pendingImageUri = uri
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bmp: Bitmap? ->
        if (bmp != null) {
            pendingImageUri = null
            pendingBitmap = bmp
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, conversationId, viewModel) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.startConversations()
            if (conversationId.isNotEmpty() && !conversationId.contains("support_admin")) {
                viewModel.loadMessages(conversationId)
            }
            try {
                awaitCancellation()
            } finally {
                viewModel.stopMessages()
                viewModel.stopConversations()
            }
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            scrollState.animateScrollToItem(messages.size - 1)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(error) {
        error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    val hasPendingAttachment = pendingImageUri != null || pendingBitmap != null

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(ChatBlue, ChatBlueDark)))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackClick, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.White)
                }
                Box {
                    AsyncImage(
                        model = otherUser?.avatarUrl.takeIf { !it.isNullOrBlank() }
                            ?: "https://cdn-icons-png.flaticon.com/512/149/149071.png",
                        contentDescription = null,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.2f))
                            .border(1.5.dp, Color.White.copy(alpha = 0.75f), CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .align(Alignment.BottomEnd)
                            .background(Color(0xFF4ADE80), CircleShape)
                            .border(1.5.dp, ChatBlueDark, CircleShape)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        displayName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        displayRole,
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1
                    )
                }
            }
        },
        bottomBar = {
            Surface(
                color = Color.White,
                shadowElevation = 8.dp,
                border = BorderStroke(1.dp, ChatBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    AnimatedVisibility(visible = isUploading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = ChatBlue)
                    }

                    // Pre-send Image Attachment Preview Strip
                    AnimatedVisibility(visible = hasPendingAttachment) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ChatBg)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, ChatBlue.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            ) {
                                pendingImageUri?.let { uri ->
                                    AsyncImage(
                                        model = uri,
                                        contentDescription = "Ảnh chuẩn bị gửi",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                pendingBitmap?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Ảnh chụp chuẩn bị gửi",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Ảnh đính kèm sẵn sàng gửi", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF111827))
                                Text("Nhập chú thích (không bắt buộc) rồi bấm gửi", fontSize = 11.sp, color = Color(0xFF526075))
                            }
                            IconButton(
                                onClick = {
                                    pendingImageUri = null
                                    pendingBitmap = null
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Bỏ ảnh", tint = Color(0xFF64748B))
                            }
                        }
                    }

                    BottomChatInput(
                        value = inputText,
                        canSend = (inputText.isNotBlank() || hasPendingAttachment) && !isUploading,
                        onValueChange = {
                            inputText = it
                            viewModel.onTyping(conversationId, it.isNotEmpty())
                        },
                        onSendClick = {
                            val caption = inputText.trim()
                            when {
                                pendingImageUri != null -> {
                                    val uri = pendingImageUri!!
                                    pendingImageUri = null
                                    inputText = ""
                                    viewModel.sendImageMessage(conversationId, context, uri, caption)
                                }
                                pendingBitmap != null -> {
                                    val bmp = pendingBitmap!!
                                    pendingBitmap = null
                                    inputText = ""
                                    viewModel.sendBitmapMessage(conversationId, context, bmp, caption)
                                }
                                caption.isNotEmpty() -> {
                                    inputText = ""
                                    viewModel.sendMessage(conversationId, caption)
                                }
                            }
                        },
                        onGalleryClick = { galleryLauncher.launch("image/*") },
                        onCameraClick = { cameraLauncher.launch(null) }
                    )
                }
            }
        },
        containerColor = ChatBg
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (conversationId.contains("support_admin")) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Đang kết nối bộ phận hỗ trợ...", color = Color(0xFF526075))
                }
            } else {
                LazyColumn(
                    state = scrollState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(
                        items = messages,
                        key = { idx, m -> "msg-${m.messageId.ifBlank { "${m.senderId}-${m.createdAt.seconds}" }}-$idx" }
                    ) { _, message ->
                        MessageBubble(
                            message = message,
                            isCurrentUser = message.senderId == currentUid,
                            onImageClick = { url -> fullscreenImageUrl = url }
                        )
                    }
                }
            }
        }
    }

    // Tap-to-zoom Fullscreen Image Dialog
    fullscreenImageUrl?.let { url ->
        Dialog(
            onDismissRequest = { fullscreenImageUrl = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.92f))
                    .clickable { fullscreenImageUrl = null }
            ) {
                AsyncImage(
                    model = url,
                    contentDescription = "Xem ảnh phóng to",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                )
                IconButton(
                    onClick = { fullscreenImageUrl = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(12.dp)
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f))
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng ảnh", tint = Color.White)
                }
            }
        }
    }
}

@Composable
fun MessageBubble(
    message: ChatMessage,
    isCurrentUser: Boolean,
    onImageClick: (String) -> Unit = {}
) {
    val configuration = LocalConfiguration.current
    val timeFormatter = remember(configuration) {
        SimpleDateFormat("HH:mm", configuration.locales[0])
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isCurrentUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = if (isCurrentUser) ChatBlue else Color.White,
            border = if (isCurrentUser) null else BorderStroke(1.dp, ChatBorder),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isCurrentUser) 16.dp else 4.dp,
                bottomEnd = if (isCurrentUser) 4.dp else 16.dp
            ),
            shadowElevation = 0.dp,
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (message.type == MessageType.IMAGE && !message.imageUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = message.imageUrl,
                        contentDescription = "Ảnh trong tin nhắn",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Gray.copy(alpha = 0.1f))
                            .clickable { onImageClick(message.imageUrl!!) },
                        contentScale = ContentScale.Crop
                    )
                }
                if (message.content.isNotEmpty()) {
                    Text(
                        text = message.content,
                        color = if (isCurrentUser) Color.White else Color(0xFF111827),
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                }
            }
        }
        Text(
            text = timeFormatter.format(message.createdAt.toDate()),
            fontSize = 11.sp,
            color = Color(0xFF526075),
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
fun BottomChatInput(
    value: String,
    canSend: Boolean,
    onValueChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onGalleryClick: () -> Unit,
    onCameraClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onGalleryClick, modifier = Modifier.size(44.dp)) {
            Icon(
                Icons.Default.PhotoLibrary,
                contentDescription = "Chọn ảnh từ thư viện",
                tint = ChatBlue,
                modifier = Modifier.size(23.dp)
            )
        }
        IconButton(onClick = onCameraClick, modifier = Modifier.size(44.dp)) {
            Icon(
                Icons.Default.PhotoCamera,
                contentDescription = "Chụp ảnh gửi ngay",
                tint = ChatBlue,
                modifier = Modifier.size(23.dp)
            )
        }

        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
            placeholder = { Text("Nhập tin nhắn...", color = Color(0xFF64748B), fontSize = 14.sp) },
            shape = RoundedCornerShape(22.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ChatBg,
                unfocusedContainerColor = ChatBg,
                focusedBorderColor = ChatBlue,
                unfocusedBorderColor = ChatBorder,
                focusedTextColor = Color(0xFF111827),
                unfocusedTextColor = Color(0xFF111827),
                cursorColor = ChatBlue
            ),
            maxLines = 4
        )

        IconButton(
            onClick = onSendClick,
            enabled = canSend,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = "Gửi tin nhắn",
                tint = if (canSend) ChatBlue else Color(0xFFCBD5E1),
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
