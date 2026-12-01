package com.siamts.synapse.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.Gson
import com.siamts.synapse.SynapseApplication
import com.siamts.synapse.data.local.BaseCurriculumData
import com.siamts.synapse.data.model.CatalogChapter
import com.siamts.synapse.data.model.CatalogSubject
import com.siamts.synapse.data.model.ChapterDetailDto
import com.siamts.synapse.data.model.ChapterDetailResponse
import com.siamts.synapse.data.model.ChapterLessonData
import com.siamts.synapse.data.model.ExtendedCurriculumCatalog
import com.siamts.synapse.data.model.HomeSubjectDto
import com.siamts.synapse.data.model.LessonPartDto
import com.siamts.synapse.data.model.NoteItemDto
import com.siamts.synapse.data.model.QuizQuestionDto
import com.siamts.synapse.data.model.QuizResultDataDto
import com.siamts.synapse.data.model.SubjectChapterDto
import com.siamts.synapse.data.model.SubjectChaptersData
import com.siamts.synapse.data.model.SubjectChaptersResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.InputStreamReader
import java.util.Locale

class SubjectCatalogRepository private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _catalogSubjects = MutableStateFlow<List<CatalogSubject>>(emptyList())
    val catalogSubjects: StateFlow<List<CatalogSubject>> = _catalogSubjects.asStateFlow()

    init {
        loadCatalogFromAssets(appContext)
    }

    private fun loadCatalogFromAssets(context: Context) {
        scope.launch {
            loadCatalogSync(context)
        }
    }

    @Synchronized
    private fun loadCatalogSync(context: Context) {
        if (_catalogSubjects.value.isNotEmpty()) return
        try {
            context.assets.open("extended_curriculum_catalog.json").use { inputStream ->
                InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
                    val catalog = gson.fromJson(reader, ExtendedCurriculumCatalog::class.java)
                    val addedSet = getSavedAddedSubjectIds()
                    val updated = catalog.subjects.map { subj ->
                        subj.copy(isAdded = addedSet.contains(subj.id) || addedSet.contains(subj.subjectId.toString()))
                    }
                    _catalogSubjects.value = updated
                }
            }
        } catch (e: Throwable) {
            Log.e("SubjectCatalogRepo", "Failed to load extended_curriculum_catalog.json: ${e.message}")
        }
    }

    private fun ensureCatalogLoaded() {
        if (_catalogSubjects.value.isEmpty()) {
            loadCatalogSync(appContext)
        }
    }

    private fun activeUserId(): Int {
        return try {
            val id = com.siamts.synapse.data.local.SessionManager.getInstanceOrNull()?.getUserIdCached() ?: 0
            if (id > 0) id else 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun userAddedSubjectsKey(userId: Int = activeUserId()): String {
        return if (userId > 0) "${KEY_ADDED_SUBJECTS}_$userId" else "${KEY_ADDED_SUBJECTS}_guest"
    }

    private fun getSavedAddedSubjectIds(): Set<String> {
        return prefs.getStringSet(userAddedSubjectsKey(), emptySet()) ?: emptySet()
    }

    fun reloadForUser(userId: Int) {
        val addedSet = prefs.getStringSet(userAddedSubjectsKey(userId), emptySet()) ?: emptySet()
        _catalogSubjects.value = _catalogSubjects.value.map { subj ->
            subj.copy(isAdded = addedSet.contains(subj.id) || addedSet.contains(subj.subjectId.toString()))
        }
    }

    /**
     * Returns only the extended catalog subjects (10 subjects).
     */
    fun getAllCatalogSubjects(): List<CatalogSubject> {
        ensureCatalogLoaded()
        return _catalogSubjects.value.ifEmpty { BaseCurriculumData.subjects }
    }

    /**
     * Returns all subjects across the entire curriculum (17 Tamil Nadu State Board subjects).
     */
    fun getAllSubjects(): List<CatalogSubject> {
        ensureCatalogLoaded()
        return _catalogSubjects.value.ifEmpty { BaseCurriculumData.subjects }
    }

    fun getAddedSubjects(): List<CatalogSubject> {
        ensureCatalogLoaded()
        val added = _catalogSubjects.value.filter { it.isAdded }
        return if (added.isNotEmpty()) added else _catalogSubjects.value.ifEmpty { BaseCurriculumData.subjects }
    }

    fun addSubject(subjectId: String) {
        val currentAdded = getSavedAddedSubjectIds().toMutableSet()
        currentAdded.add(subjectId)
        prefs.edit().putStringSet(userAddedSubjectsKey(), currentAdded).apply()

        _catalogSubjects.value = _catalogSubjects.value.map {
            if (it.id == subjectId || it.subjectId.toString() == subjectId) {
                it.copy(isAdded = true)
            } else it
        }
    }

    fun removeSubject(subjectId: String) {
        val currentAdded = getSavedAddedSubjectIds().toMutableSet()
        currentAdded.remove(subjectId)
        prefs.edit().putStringSet(userAddedSubjectsKey(), currentAdded).apply()

        _catalogSubjects.value = _catalogSubjects.value.map {
            if (it.id == subjectId || it.subjectId.toString() == subjectId) {
                it.copy(isAdded = false)
            } else it
        }
    }

    fun isSubjectAdded(subjectId: String): Boolean {
        return _catalogSubjects.value.any { (it.id == subjectId || it.subjectId.toString() == subjectId) && it.isAdded }
    }

    fun resolveSubjectNumericId(subjectId: String): Int? {
        val trimmed = subjectId.trim().lowercase(Locale.ROOT)
        return when {
            trimmed.contains("python") || trimmed == "101" || trimmed == "py" -> 101
            trimmed.contains("sql") || trimmed == "102" || trimmed == "db" -> 102
            trimmed.contains("ai") || trimmed == "103" || trimmed.contains("tech") -> 103
            trimmed.contains("aptitude") || trimmed == "104" || trimmed.contains("interview") -> 104
            trimmed.contains("dsa") || trimmed.contains("data structure") || trimmed.contains("algorithm") || trimmed == "105" -> 105
            trimmed.contains("java") || trimmed.contains("oops") || trimmed == "106" -> 106
            trimmed.contains("os") || trimmed.contains("network") || trimmed == "107" -> 107
            trimmed.contains("android") || trimmed.contains("compose") || trimmed == "108" -> 108
            else -> trimmed.toIntOrNull()
        }
    }

    fun getSubjectById(subjectId: String): CatalogSubject? {
        val trimmed = subjectId.trim()
        val numId = resolveSubjectNumericId(trimmed)
        if (numId != null) {
            val byNum = getSubjectByNumericId(numId)
            if (byNum != null) return byNum
        }

        return getAllSubjects().firstOrNull {
            it.id.equals(trimmed, ignoreCase = true) ||
            it.name.equals(trimmed, ignoreCase = true) ||
            it.slug.equals(trimmed, ignoreCase = true) ||
            it.subjectId.toString() == trimmed
        }
    }

    fun getSubjectByNumericId(numericId: Int): CatalogSubject? {
        return getAllSubjects().firstOrNull { it.subjectId == numericId }
    }

    fun getChapterById(chapterId: Int): CatalogChapter? {
        for (subj in getAllSubjects()) {
            val ch = subj.chapters.firstOrNull { it.chapterId == chapterId }
            if (ch != null) return ch
        }
        return null
    }

    fun getChapterQuiz(chapterId: Int): List<QuizQuestionDto>? {
        return getChapterById(chapterId)?.mcqs
    }

    fun getSubjectChapters(subjectId: Int): SubjectChaptersResponse? {
        val subject = getSubjectByNumericId(subjectId) ?: return null
        val homeSub = HomeSubjectDto(
            id = subject.subjectId,
            name = subject.name,
            slug = subject.slug,
            iconSymbol = subject.iconSymbol,
            colorHex = subject.colorHex,
            totalChapters = subject.chapters.size,
            completedChapters = 0,
            progressPercent = 0
        )
        val chapterDtos = subject.chapters.mapIndexed { idx, ch ->
            SubjectChapterDto(
                id = ch.chapterId.toString(),
                chapterId = ch.chapterId,
                title = ch.title,
                order = ch.chapterOrder,
                chapterOrder = ch.chapterOrder,
                estimatedMinutes = ch.estimatedMinutes,
                isCompleted = false,
                isUnlocked = true,
                status = if (idx == 0) "ACTIVE" else "UNLOCKED",
                subtext = ch.summary
            )
        }
        return SubjectChaptersResponse(
            status = "success",
            data = SubjectChaptersData(
                subject = homeSub,
                chapters = chapterDtos
            )
        )
    }

    fun getChapterLesson(chapterId: Int): ChapterDetailResponse? {
        val chapter = getChapterById(chapterId) ?: return null
        val parentSubject = getAllSubjects().firstOrNull { subj ->
            subj.chapters.any { it.chapterId == chapterId }
        } ?: return null

        val homeSub = HomeSubjectDto(
            id = parentSubject.subjectId,
            name = parentSubject.name,
            slug = parentSubject.slug,
            iconSymbol = parentSubject.iconSymbol,
            colorHex = parentSubject.colorHex
        )

        val chList = parentSubject.chapters
        val curIdx = chList.indexOfFirst { it.chapterId == chapterId }
        val prevCh = if (curIdx > 0) chList[curIdx - 1] else null
        val nextCh = if (curIdx >= 0 && curIdx < chList.size - 1) chList[curIdx + 1] else null

        val detail = ChapterDetailDto(
            id = chapter.chapterId,
            title = chapter.title,
            chapterOrder = chapter.chapterOrder,
            estimatedMinutes = chapter.estimatedMinutes,
            isCompleted = false,
            previousChapterId = prevCh?.chapterId,
            previousChapterTitle = prevCh?.title,
            nextChapterId = nextCh?.chapterId,
            nextChapterTitle = nextCh?.title,
            part1 = LessonPartDto(
                partNumber = 1,
                subtitleTag = "Part 1: Core Fundamentals",
                headline = chapter.part1Title.ifBlank { "Core Concept & Foundations" },
                conceptText = chapter.part1Content,
                keyPoints = chapter.syllabus
            ),
            part2 = LessonPartDto(
                partNumber = 2,
                subtitleTag = "Part 2: Practical Applications",
                headline = chapter.part2Title.ifBlank { "Deep Dive & Analysis" },
                conceptText = chapter.part2Content,
                keyPoints = chapter.coreFormulas
            )
        )

        return ChapterDetailResponse(
            status = "success",
            data = ChapterLessonData(
                subject = homeSub,
                chapter = detail
            )
        )
    }

    fun submitLocalQuiz(chapterId: Int, answers: Map<String, String>): QuizResultDataDto {
        val chapter = getChapterById(chapterId)
        val questions = chapter?.mcqs.orEmpty()
        val total = questions.size.coerceAtLeast(1)

        var correctCount = 0
        questions.forEach { q ->
            val ans = answers[q.id.toString()] ?: answers[q.questionNumber.toString()]
            if (ans != null && ans.equals(q.correctOption, ignoreCase = true)) {
                correctCount++
            }
        }

        val percentage = (correctCount * 100) / total
        val parentSubject = getAllSubjects().firstOrNull { subj ->
            subj.chapters.any { it.chapterId == chapterId }
        }

        return QuizResultDataDto(
            studentName = "SYNAPSE Scholar",
            subjectName = parentSubject?.name ?: "Curriculum Quiz",
            quizTitle = "${chapter?.title ?: "Chapter"} Quiz",
            chapterId = chapterId,
            score = correctCount,
            totalMarks = total * 10,
            percentage = percentage,
            correctAnswers = correctCount,
            incorrectAnswers = total - correctCount,
            totalQuestions = total,
            attemptDate = "Today",
            passed = percentage >= 60
        )
    }

    /**
     * Requirement 4: Start with 0 default notes (only user-created/saved notes exist).
     */
    fun getAllStudyNotes(): List<NoteItemDto> {
        return emptyList()
    }

    companion object {
        private const val PREFS_NAME = "synapse_catalog_prefs"
        private const val KEY_ADDED_SUBJECTS = "added_subjects"

        @Volatile
        private var INSTANCE: SubjectCatalogRepository? = null

        fun getInstance(context: Context = SynapseApplication.getAppContext()): SubjectCatalogRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SubjectCatalogRepository(context).also { INSTANCE = it }
            }
        }

        fun getInstanceOrNull(): SubjectCatalogRepository? {
            return INSTANCE ?: runCatching { getInstance() }.getOrNull()
        }
    }
}
