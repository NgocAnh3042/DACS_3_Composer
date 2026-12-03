package com.example.dacs_3_composer.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Redesigned FoodHub AI Chatbot Floating Button:
 * - Clean, friendly chat-bubble silhouette in FoodHub Royal Blue (#2159BC) with crisp white frame.
 * - Bespoke vector robot mascot (white rounded head, deep-navy visor, expressive eyes & warm smile,
 *   sky-blue antenna tip & subtle sparkle) — zero garish neon glow or distracting infinite pulsing.
 * - Clear "AI" micro-badge so customers immediately recognize it as the AI Chat Assistant.
 */
@Composable
fun FoodHubAiFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescriptionText: String = "Chat với trợ lý AI FoodHub"
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.93f else 1f,
        animationSpec = tween(durationMillis = 110),
        label = "aiFabPressScale"
    )

    // Friendly chat-bubble shape (rounded circle with soft pointer at bottom-end)
    val bubbleShape = RoundedCornerShape(
        topStart = 28.dp,
        topEnd = 28.dp,
        bottomStart = 28.dp,
        bottomEnd = 10.dp
    )

    Box(
        modifier = modifier
            .size(62.dp)
            .scale(pressScale)
            .testTag("foodhub_ai_fab")
            .semantics {
                contentDescription = contentDescriptionText
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        // Main crisp FoodHub Blue chat-bubble container with white porcelain ring
        Surface(
            modifier = Modifier
                .size(56.dp)
                .shadow(
                    elevation = 7.dp,
                    shape = bubbleShape,
                    ambientColor = Color(0xFF163C80).copy(alpha = 0.28f),
                    spotColor = Color(0xFF163C80).copy(alpha = 0.32f)
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                ),
            shape = bubbleShape,
            color = Color.Transparent,
            border = BorderStroke(2.dp, Color.White)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF2E6BE6),
                                Color(0xFF2159BC),
                                Color(0xFF194596)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(140f, 140f)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                FoodHubAiRobotLogo(modifier = Modifier.size(38.dp))
            }
        }

        // Crisp "AI" micro-pill badge at top-end for immediate recognition
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 1.dp, end = 1.dp),
            shape = RoundedCornerShape(8.dp),
            color = Color.White,
            border = BorderStroke(1.2.dp, Color(0xFF2159BC)),
            shadowElevation = 2.dp
        ) {
            Text(
                text = "AI",
                color = Color(0xFF2159BC),
                fontSize = 9.sp,
                fontWeight = FontWeight.ExtraBold,
                lineHeight = 10.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp)
            )
        }
    }
}

/**
 * Custom vector mascot logo for the FoodHub AI Chatbot:
 * Friendly rounded white robot head, sleek deep-navy visor, expressive glowing eyes & smile,
 * ear pods, sky-cyan antenna tip, and subtle 4-point AI star glint.
 */
@Composable
fun FoodHubAiRobotLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        val skyCyan = Color(0xFF7DD3FC)
        val eyeBlue = Color(0xFF38BDF8)
        val visorNavy = Color(0xFF0E244D)
        val earBlue = Color(0xFFBFDBFE)

        // 1. Antenna stem + rounded glowing sky-cyan tip
        drawLine(
            color = Color.White,
            start = Offset(w * 0.50f, h * 0.25f),
            end = Offset(w * 0.50f, h * 0.14f),
            strokeWidth = w * 0.065f,
            cap = StrokeCap.Round
        )
        drawCircle(
            color = skyCyan,
            radius = w * 0.075f,
            center = Offset(w * 0.50f, h * 0.12f)
        )
        drawCircle(
            color = Color.White,
            radius = w * 0.03f,
            center = Offset(w * 0.485f, h * 0.105f)
        )

        // 2. Soft side ear pods
        drawRoundRect(
            color = earBlue,
            topLeft = Offset(w * 0.08f, h * 0.43f),
            size = Size(w * 0.10f, h * 0.24f),
            cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
        )
        drawRoundRect(
            color = earBlue,
            topLeft = Offset(w * 0.82f, h * 0.43f),
            size = Size(w * 0.10f, h * 0.24f),
            cornerRadius = CornerRadius(w * 0.05f, w * 0.05f)
        )

        // 3. Smooth white rounded robot head
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(w * 0.16f, h * 0.24f),
            size = Size(w * 0.68f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.24f, w * 0.24f)
        )

        // 4. Deep-navy visor screen inside head
        drawRoundRect(
            color = visorNavy,
            topLeft = Offset(w * 0.24f, h * 0.34f),
            size = Size(w * 0.52f, h * 0.36f),
            cornerRadius = CornerRadius(w * 0.15f, w * 0.15f)
        )

        // 5. Friendly expressive eyes (rounded vertical pills + catchlight)
        val eyeW = w * 0.095f
        val eyeH = h * 0.135f
        val eyeY = h * 0.42f
        drawRoundRect(
            color = eyeBlue,
            topLeft = Offset(w * 0.34f, eyeY),
            size = Size(eyeW, eyeH),
            cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f)
        )
        drawRoundRect(
            color = eyeBlue,
            topLeft = Offset(w * 0.565f, eyeY),
            size = Size(eyeW, eyeH),
            cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f)
        )
        // Crisp white eye catchlights for warmth
        drawCircle(
            color = Color.White,
            radius = w * 0.022f,
            center = Offset(w * 0.37f, h * 0.455f)
        )
        drawCircle(
            color = Color.White,
            radius = w * 0.022f,
            center = Offset(w * 0.595f, h * 0.455f)
        )

        // 6. Warm curved smile inside visor
        val smilePath = Path().apply {
            moveTo(w * 0.42f, h * 0.605f)
            quadraticTo(w * 0.50f, h * 0.665f, w * 0.58f, h * 0.605f)
        }
        drawPath(
            path = smilePath,
            color = skyCyan,
            style = Stroke(width = w * 0.048f, cap = StrokeCap.Round)
        )

        // 7. Subtle collar/neck accent at bottom
        drawRoundRect(
            color = Color.White.copy(alpha = 0.82f),
            topLeft = Offset(w * 0.38f, h * 0.83f),
            size = Size(w * 0.24f, h * 0.075f),
            cornerRadius = CornerRadius(w * 0.04f, w * 0.04f)
        )
    }
}
