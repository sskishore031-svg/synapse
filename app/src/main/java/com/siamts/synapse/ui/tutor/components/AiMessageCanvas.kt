package com.siamts.synapse.ui.tutor.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.siamts.synapse.ui.theme.BlueAccent
import com.siamts.synapse.ui.theme.CyanAccent
import com.siamts.synapse.ui.theme.CyanGlow
import com.siamts.synapse.ui.theme.AmberGold
import com.siamts.synapse.ui.theme.LocalThemeIsDark
import com.siamts.synapse.ui.theme.PurpleAccent
import com.siamts.synapse.ui.theme.SunsetOrange
import com.siamts.synapse.ui.theme.SurfaceBorder
import com.siamts.synapse.ui.theme.TextPrimary
import com.siamts.synapse.ui.tutor.ChatMessage
import com.siamts.synapse.ui.tutor.QuizLauncherChip
import com.siamts.synapse.ui.tutor.NeuralWaveTypingIndicator
import com.siamts.synapse.ui.welcome.components.BrainGraphic

/**
 * Minimalist ChatGPT-Grade AI Response Bubble (Direct Dark Canvas - Zero Cramped Box Borders).
 * Renders AI replies directly on the obsidian canvas with generous line height (22.sp),
 * formatted Markdown, and an icon-only action row (Listen, Copy, Save Note, Elaborate).
 */
fun sanitizeDisplayMath(raw: String): String {
    if (raw.isEmpty()) return raw
    return raw
        .replace("\\(", "")
        .replace("\\)", "")
        .replace("\\[", "")
        .replace("\\]", "")
        .replace("\\times", "×")
        .replace("\\div", "÷")
        .replace("\\approx", "≈")
        .replace("\\leq", "≤")
        .replace("\\le", "≤")
        .replace("\\geq", "≥")
        .replace("\\ge", "≥")
        .replace("\\neq", "≠")
        .replace("\\ne", "≠")
        .replace("\\cdot", "·")
        .replace("\\pm", "±")
        .replace(Regex("\\\\sqrt\\{([^}]+)\\}"), "√($1)")
}

@Composable
fun AiMessageCanvas(
    message: ChatMessage,
    isGenerating: Boolean,
    isSpeaking: Boolean,
    onCopyClick: () -> Unit,
    onSpeakClick: () -> Unit,
    onSaveNote: () -> Unit,
    onElaborate: () -> Unit,
    modifier: Modifier = Modifier,
    onFormatTwoMark: () -> Unit = {},
    onFormatFiveMark: () -> Unit = {},
    onChipClick: ((QuizLauncherChip) -> Unit)? = null
) {
    val isDark = LocalThemeIsDark.current
    val textColor = if (isDark) TextPrimary else Color(0xFF0F172A)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
    ) {
        // AI Header row: Glowing Avatar + Title + Subject Badge + Typing Wave
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .background(
                            brush = Brush.linearGradient(listOf(PurpleAccent, CyanGlow)),
                            shape = CircleShape
                        )
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    BrainGraphic(modifier = Modifier.fillMaxSize())
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = "SYNAPSE AI",
                    color = if (isDark) CyanGlow else BlueAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp
                )

                if (!message.matchedSubject.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .background(
                                color = if (isDark) Color(0xFF1E293B) else Color(0xFFEFF6FF),
                                shape = RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        val chipLabel = when {
                            message.matchedTopic.isNullOrBlank() -> message.matchedSubject
                            message.matchedTopic.equals(message.matchedSubject, ignoreCase = true) -> message.matchedSubject
                            else -> "${message.matchedSubject} · ${message.matchedTopic}"
                        }
                        Text(
                            text = chipLabel,
                            color = Color(0xFF64748B),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (isGenerating) {
                NeuralWaveTypingIndicator()
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Direct-on-Canvas Text Content with 22.sp line height
        if (message.text.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 4.dp)
            ) {
                Text(
                    text = "SYNAPSE AI is thinking",
                    color = Color(0xFF64748B),
                    fontSize = 13.sp,
                    fontStyle = FontStyle.Italic
                )
                NeuralWaveTypingIndicator()
            }
        } else {
            AiMarkdownText(
                text = sanitizeDisplayMath(message.text),
                textColor = textColor,
                cacheKey = "${message.id}_p1"
            )

            val dedupedP2 = message.paragraph2?.trim()?.takeIf {
                it.isNotEmpty() && !message.text.contains(it)
            }
            if (dedupedP2 != null) {
                Spacer(modifier = Modifier.height(10.dp))
                AiMarkdownText(
                    text = sanitizeDisplayMath(dedupedP2),
                    textColor = textColor,
                    cacheKey = "${message.id}_p2"
                )
            }
        }

        if (message.quickActionChips.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                message.quickActionChips.forEach { chip ->
                    val isMixed = chip.isMixed
                    val chipBg = when {
                        isMixed -> if (isDark) SunsetOrange.copy(alpha = 0.22f) else SunsetOrange.copy(alpha = 0.12f)
                        isDark -> Color(0xFF1E293B)
                        else -> Color(0xFFF1F5F9)
                    }
                    val chipBorderColor = when {
                        isMixed -> SunsetOrange
                        isDark -> SurfaceBorder
                        else -> Color(0xFFCBD5E1)
                    }
                    val chipTextColor = when {
                        isMixed -> if (isDark) AmberGold else SunsetOrange
                        isDark -> Color(0xFFF1F5F9)
                        else -> Color(0xFF1E293B)
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(chipBg)
                            .border(BorderStroke(1.dp, chipBorderColor), RoundedCornerShape(16.dp))
                            .clickable { onChipClick?.invoke(chip) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (chip.icon.isNotBlank()) {
                                Text(text = chip.icon, fontSize = 13.sp)
                            }
                            Text(
                                text = chip.label,
                                color = chipTextColor,
                                fontSize = 12.sp,
                                fontWeight = if (isMixed) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Minimalist Icon-Only Action Row (20.dp icons, zero text wrapping)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = message.timeAgo,
                color = Color(0xFF64748B),
                fontSize = 11.sp
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Board Exam 2-Mark Format Chip
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isDark) Color(0xFF1E293B) else Color(0xFFEFF6FF))
                        .clickable { onFormatTwoMark() }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "2M",
                        color = if (isDark) CyanGlow else BlueAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Board Exam 5-Mark Format Chip
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isDark) Color(0xFF1E293B) else Color(0xFFEFF6FF))
                        .clickable { onFormatFiveMark() }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "5M",
                        color = if (isDark) CyanGlow else BlueAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(2.dp))

                // 1. Male Voice TTS Listen
                IconButton(
                    onClick = onSpeakClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (isSpeaking) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (isSpeaking) "Stop Speaking" else "Listen Aloud",
                        tint = if (isSpeaking) Color(0xFF10B981) else Color(0xFF94A3B8),
                        modifier = Modifier.size(20.dp)
                    )
                }

                // 2. Copy Text
                IconButton(
                    onClick = onCopyClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy Response",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(20.dp)
                    )
                }

                // 3. Save Note (Turns emerald BookmarkAdded once saved!)
                IconButton(
                    onClick = onSaveNote,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (message.isSaved) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                        contentDescription = "Save Note",
                        tint = if (message.isSaved) Color(0xFF10B981) else Color(0xFF94A3B8),
                        modifier = Modifier.size(20.dp)
                    )
                }

                // 4. Elaborate (if concept answer)
                if (message.isConceptAnswer) {
                    IconButton(
                        onClick = onElaborate,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = "Elaborate in detail",
                            tint = if (isDark) CyanGlow else BlueAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

private sealed interface MarkdownBlock {
    data class CodeBlock(val code: String) : MarkdownBlock
    data class BulletBlock(val content: AnnotatedString) : MarkdownBlock
    data class NumberedBlock(val prefix: String, val content: AnnotatedString) : MarkdownBlock
    data class HeaderBlock(val content: AnnotatedString) : MarkdownBlock
    data class ParagraphBlock(val content: AnnotatedString) : MarkdownBlock
    data object SpacerBlock : MarkdownBlock
}

private val INLINE_MARKDOWN_REGEX = Regex("""(\*\*(.*?)\*\*|`([^`]+)`)""")
private val NUMBERED_ITEM_REGEX = Regex("""^\d+\.\s+.*""")
private val HEADER_PREFIX_REGEX = Regex("""^#+\s*""")

/**
 * Converts text containing Markdown **bold** or `inline code` spans into an [AnnotatedString]
 * with [FontWeight.Bold] or Monospace styling, stripping raw syntax markers.
 */
fun parseMarkdownAnnotatedString(text: String, baseColor: Color): AnnotatedString {
    return buildAnnotatedString {
        var cursor = 0
        val matches = INLINE_MARKDOWN_REGEX.findAll(text)

        for (match in matches) {
            if (match.range.first > cursor) {
                withStyle(SpanStyle(color = baseColor)) {
                    append(text.substring(cursor, match.range.first))
                }
            }

            val boldContent = match.groups[2]?.value
            val codeContent = match.groups[3]?.value

            if (boldContent != null) {
                withStyle(SpanStyle(color = baseColor, fontWeight = FontWeight.Bold)) {
                    append(boldContent)
                }
            } else if (codeContent != null) {
                withStyle(
                    SpanStyle(
                        color = Color(0xFFFF9500),
                        fontFamily = FontFamily.Monospace,
                        background = Color(0x22FFFFFF)
                    )
                ) {
                    append(" $codeContent ")
                }
            }

            cursor = match.range.last + 1
        }

        if (cursor < text.length) {
            withStyle(SpanStyle(color = baseColor)) {
                append(text.substring(cursor))
            }
        }
    }
}

private fun parseMarkdownBlocks(text: String, textColor: Color): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val lines = text.split("\n")
    var inCodeBlock = false
    val codeBuffer = mutableListOf<String>()

    lines.forEach { line ->
        val trimmed = line.trim()

        if (trimmed.startsWith("```")) {
            if (inCodeBlock) {
                inCodeBlock = false
                blocks.add(MarkdownBlock.CodeBlock(codeBuffer.joinToString("\n")))
                codeBuffer.clear()
            } else {
                inCodeBlock = true
            }
            return@forEach
        }

        if (inCodeBlock) {
            codeBuffer.add(line)
            return@forEach
        }

        if (trimmed.isBlank()) {
            blocks.add(MarkdownBlock.SpacerBlock)
            return@forEach
        }

        when {
            trimmed.startsWith("* ") || trimmed.startsWith("• ") || trimmed.startsWith("- ") -> {
                val rawBulletContent = trimmed.removePrefix("* ").removePrefix("• ").removePrefix("- ").trim()
                blocks.add(MarkdownBlock.BulletBlock(parseMarkdownAnnotatedString(rawBulletContent, textColor)))
            }
            NUMBERED_ITEM_REGEX.matches(trimmed) -> {
                val dotIndex = trimmed.indexOf(". ")
                val prefix = trimmed.substring(0, dotIndex + 2)
                val numContent = trimmed.substring(dotIndex + 2).trim()
                blocks.add(MarkdownBlock.NumberedBlock(prefix, parseMarkdownAnnotatedString(numContent, textColor)))
            }
            trimmed.startsWith("#") -> {
                val headerContent = trimmed.replace(HEADER_PREFIX_REGEX, "")
                blocks.add(MarkdownBlock.HeaderBlock(parseMarkdownAnnotatedString(headerContent, textColor)))
            }
            else -> {
                blocks.add(MarkdownBlock.ParagraphBlock(parseMarkdownAnnotatedString(trimmed, textColor)))
            }
        }
    }

    if (inCodeBlock && codeBuffer.isNotEmpty()) {
        blocks.add(MarkdownBlock.CodeBlock(codeBuffer.joinToString("\n")))
    }
    return blocks
}

/**
 * Formats Markdown bold headers, numbered points, and bullet items with comfortable 22.sp line height.
 * Caches parsed blocks via [remember] keyed on [cacheKey] and [text] so scrolled messages never re-parse.
 */
@Composable
fun AiMarkdownText(
    text: String,
    textColor: Color,
    modifier: Modifier = Modifier,
    cacheKey: String = ""
) {
    val parsedBlocks = remember(cacheKey, text, textColor) {
        parseMarkdownBlocks(text, textColor)
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parsedBlocks.forEach { block ->
            when (block) {
                is MarkdownBlock.CodeBlock -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0F1015))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = block.code,
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 20.sp
                        )
                    }
                }
                is MarkdownBlock.SpacerBlock -> {
                    Spacer(modifier = Modifier.height(4.dp))
                }
                is MarkdownBlock.BulletBlock -> {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "•",
                            color = SunsetOrange,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = block.content,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.NumberedBlock -> {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = block.prefix,
                            color = SunsetOrange,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = block.content,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.HeaderBlock -> {
                    Text(
                        text = block.content,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp
                    )
                }
                is MarkdownBlock.ParagraphBlock -> {
                    Text(
                        text = block.content,
                        fontSize = 14.sp,
                        lineHeight = 22.sp
                    )
                }
            }
        }
    }
}

