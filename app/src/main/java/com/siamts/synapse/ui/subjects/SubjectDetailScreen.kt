package com.siamts.synapse.ui.subjects

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.siamts.synapse.ui.components.ObserveResumeSync
import com.siamts.synapse.ui.theme.AmberGold
import com.siamts.synapse.ui.theme.BlueAccent
import com.siamts.synapse.ui.theme.DarkBackgroundBottom
import com.siamts.synapse.ui.theme.DarkBackgroundTop
import com.siamts.synapse.ui.theme.LocalThemeIsDark
import com.siamts.synapse.ui.theme.SunsetOrange
import com.siamts.synapse.ui.theme.SunsetOrangeEnd
import com.siamts.synapse.ui.theme.SurfaceBorder
import com.siamts.synapse.ui.theme.SurfacePanel
import com.siamts.synapse.ui.theme.SurfacePanelElevated
import com.siamts.synapse.ui.theme.TextMuted
import com.siamts.synapse.ui.theme.TextPrimary
import com.siamts.synapse.ui.theme.TextSecondary
import com.siamts.synapse.ui.welcome.components.DashedBorderBox

@Composable
fun SubjectDetailScreen(
    subjectId: String,
    viewModel: SubjectDetailViewModel,
    onBackClick: () -> Unit,
    onChapterClick: (Int) -> Unit,
    onQuizClick: (Int) -> Unit,
    onNotesClick: (Int, String) -> Unit,
    onRoadmapClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(subjectId) {
        if (subjectId.isNotBlank()) {
            viewModel.loadSubject(subjectId)
        }
    }

    ObserveResumeSync { viewModel.syncFromServer() }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    SubjectDetailContent(
        uiState = uiState,
        onRefresh = { viewModel.syncFromServer(isPullToRefresh = true) },
        onBackClick = onBackClick,
        onChapterClick = onChapterClick,
        onQuizClick = onQuizClick,
        onNotesClick = { onNotesClick(uiState.numericId, uiState.title) },
        onRoadmapClick = { onRoadmapClick(uiState.numericId) },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubjectDetailContent(
    uiState: SubjectDetailUiState,
    onBackClick: () -> Unit,
    onChapterClick: (Int) -> Unit,
    onQuizClick: (Int) -> Unit,
    onNotesClick: () -> Unit,
    onRoadmapClick: () -> Unit,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit = {},
) {
    val isDark = LocalThemeIsDark.current
    val cardBg = if (isDark) SurfacePanelElevated else Color.White
    val cardBorder = if (isDark) SurfaceBorder else Color(0xFFE4E7F0)
    val textPrimaryColor = if (isDark) TextPrimary else Color(0xFF11131A)
    val textSecondaryColor = if (isDark) TextSecondary else Color(0xFF5A6075)
    val pageBgGradient = if (isDark) {
        listOf(DarkBackgroundTop, Color(0xFF0C0D12), DarkBackgroundBottom)
    } else {
        listOf(Color(0xFFF5F6FA), Color(0xFFF5F6FA))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(brush = Brush.verticalGradient(colors = pageBgGradient))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header Section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBackClick) {
                        Text(
                            text = "←",
                            color = textPrimaryColor,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.category.uppercase(),
                            color = SunsetOrange,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = uiState.title,
                            color = textPrimaryColor,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .background(if (isDark) SurfacePanel else uiState.color.copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = uiState.iconSymbol, fontSize = 22.sp)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = uiState.overview,
                    color = textSecondaryColor,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp)
                )
            }

            // Sheet Container (Transparent in Dark Mode)
            PullToRefreshBox(
                isRefreshing = uiState.isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            color = if (isDark) Color.Transparent else Color(0xFFF8FAFC),
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                        )
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. Progress & Quick Actions Card
                    DashedBorderBox(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = 10.dp
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Curriculum Progress",
                                    color = if (isDark) TextPrimary else Color(0xFF0F172A),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${uiState.completedChapters} of ${uiState.totalChapters} completed",
                                    color = if (isDark) AmberGold else Color(0xFF64748B),
                                    fontSize = 12.sp
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            LinearProgressIndicator(
                                progress = {
                                    if (uiState.totalChapters > 0) {
                                        uiState.completedChapters.toFloat() / uiState.totalChapters
                                    } else 0f
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp),
                                color = SunsetOrange,
                                trackColor = if (isDark) SurfaceBorder else Color(0xFFE2E8F0)
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            // Quick Action Pills
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onNotesClick,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isDark) SurfacePanel else Color(0xFFEFF6FF)
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "📝 Notes",
                                        color = SunsetOrange,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Button(
                                    onClick = onRoadmapClick,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isDark) SurfacePanel else Color(0xFFF1F5F9)
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "🗺 Roadmap",
                                        color = if (isDark) TextPrimary else Color(0xFF334155),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                if (uiState.chapters.isNotEmpty()) {
                                    Button(
                                        onClick = { onQuizClick(uiState.chapters.first().chapterId) },
                                        colors = ButtonDefaults.buttonColors(containerColor = SunsetOrange),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "🎯 Quiz",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Chapters Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Chapters & Modules",
                            color = if (isDark) TextPrimary else Color(0xFF0F172A),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${uiState.chapters.size} topics available",
                            color = if (isDark) TextSecondary else Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }

                    // 3. Chapter Cards
                    uiState.chapters.forEachIndexed { index, chapter ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onChapterClick(chapter.chapterId) },
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = cardBg),
                            border = BorderStroke(1.dp, cardBorder),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .background(
                                                if (isDark) SurfacePanel else uiState.color.copy(alpha = 0.12f),
                                                CircleShape
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "%02d".format(chapter.order),
                                            color = SunsetOrange,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = chapter.title,
                                            color = textPrimaryColor,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "⏱ ${chapter.estimatedMinutes} min",
                                                color = textSecondaryColor,
                                                fontSize = 11.sp
                                            )
                                            Text(
                                                text = "•",
                                                color = cardBorder,
                                                fontSize = 11.sp
                                            )
                                            Text(
                                                text = "❓ ${chapter.questionCount} MCQs",
                                                color = textSecondaryColor,
                                                fontSize = 11.sp
                                            )
                                        }
                                    }

                                    if (chapter.conceptDone && chapter.quizDone) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .background(
                                                    color = Color(0xFF10B981).copy(alpha = 0.15f),
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "✓ 100% Completed",
                                                color = Color(0xFF059669),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    } else if (chapter.conceptDone) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .background(
                                                    color = SunsetOrange.copy(alpha = 0.15f),
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "📖 Concept Done (+10%)",
                                                color = SunsetOrange,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    } else if (chapter.quizDone) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .background(
                                                    color = AmberGold.copy(alpha = 0.20f),
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "⚡ Quiz Done (+10%)",
                                                color = AmberGold,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Text(
                                    text = chapter.summary,
                                    color = if (isDark) TextSecondary else Color(0xFF475569),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = { onQuizClick(chapter.chapterId) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isDark) SurfacePanel else Color(0xFFF8FAFC)
                                        ),
                                        border = BorderStroke(1.dp, if (isDark) SurfaceBorder else Color(0xFFE2E8F0)),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (chapter.quizDone) "✓ Quiz" else "Quiz",
                                            color = if (chapter.quizDone) Color(0xFF059669) else SunsetOrange,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    Button(
                                        onClick = { onChapterClick(chapter.chapterId) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (chapter.conceptDone) Color(0xFF059669) else SunsetOrange
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (chapter.conceptDone) "✓ Done" else "Learn →",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
            }
        }
    }
}

