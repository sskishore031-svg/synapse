package com.siamts.synapse.ai

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.siamts.synapse.SynapseApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class NegationIntentResult(
    val isQuizIntent: Boolean = false,
    val positiveSubjectId: String? = null,
    val positiveSubjectName: String? = null,
    val negatedSubjectIds: List<String> = emptyList()
)

/**
 * Knowledge chunk representing an educational concept across subjects.
 */
data class KnowledgeChunk(
    @SerializedName("chunk_id")
    val chunkId: String = "",
    @SerializedName("subject")
    val subject: String = "",
    @SerializedName("chapter")
    val chapter: String = "",
    @SerializedName("topic")
    val topic: String = "",
    @SerializedName("keywords")
    val keywords: List<String> = emptyList(),
    @SerializedName("definition")
    val definition: String = "",
    @SerializedName(value = "formula_or_core_rule", alternate = ["formula"])
    val formulaOrCoreRule: String = "",
    @SerializedName("worked_example")
    val workedExample: String = "",
    @SerializedName("content")
    val content: String = ""
)

/**
 * Subject domain knowledge containing overview, topic catalog, and RAG chunks.
 */
data class SubjectKnowledge(
    @SerializedName("subject")
    val subject: String = "",
    @SerializedName("overview")
    val overview: String = "",
    @SerializedName("topics")
    val topics: List<String> = emptyList(),
    @SerializedName("rag_chunks")
    val ragChunks: List<KnowledgeChunk> = emptyList()
)

/**
 * Root container for educational knowledge base.
 */
data class EducationalKnowledgeBase(
    @SerializedName("subjects")
    val subjects: Map<String, SubjectKnowledge> = emptyMap()
)

/**
 * Structured response produced by [LocalAIEngine].
 */
data class LocalAiResponse(
    val paragraph1: String,
    val paragraph2: String = "",
    val matchedSubject: String? = null,
    val matchedChapter: String? = null,
    val matchedTopic: String? = null,
    val confidenceScore: Double = 0.0,
    val isGreeting: Boolean = false,
    val isFollowUp: Boolean = false,
    val isTopicSuggestion: Boolean = false,
    val isFarewell: Boolean = false,
    val isNameCapture: Boolean = false,
    val capturedName: String? = null,
    val isPreferenceUpdate: Boolean = false,
    val actionCommand: String? = null
)

/**
 * Structured summary produced by the on-device AI Smart Notes Generator.
 */
data class SmartNotesResult(
    val title: String,
    val subject: String,
    val keyDefinition: String,
    val coreFormulasOrLaws: List<String>,
    val examTakeaways: List<String>,
    val fullMarkdown: String
)

/**
 * Progressive streaming token update for ChatGPT-style live typing effect.
 */
sealed class LocalAiStreamToken {
    data class Thinking(val status: String = "✨ SYNAPSE AI is thinking...") : LocalAiStreamToken()
    data class Token(
        val paragraph1: String,
        val paragraph2: String,
        val isComplete: Boolean,
        val response: LocalAiResponse
    ) : LocalAiStreamToken()
    data class Completed(val response: LocalAiResponse) : LocalAiStreamToken()
}

/**
 * Represents a single turn in the multi-turn conversation memory.
 */
data class ConversationTurn(
    val userQuery: String,
    val matchedSubject: String? = null,
    val matchedChapter: String? = null,
    val matchedTopic: String? = null,
    val chunkId: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Result of analyzing a pasted Python code snippet or SQL query.
 */
data class CodeSnippetAnalysis(
    val language: String,
    val logicBreakdown: String,
    val timeComplexity: String,
    val spaceComplexity: String,
    val interviewEdgeCases: String
)

/**
 * 100% on-device Real Generative AI & Reasoning Engine with multi-turn rolling context memory.
 * Grounded on local educational datasets, RAG retrieval, and on-device knowledge synthesis without cloud APIs.
 */
class LocalAIEngine private constructor(context: Context?) {

    private val chunks = mutableListOf<KnowledgeChunk>()
    private val subjectMap = mutableMapOf<String, SubjectKnowledge>()
    private val contextHistory = mutableListOf<ConversationTurn>()
    @Volatile private var lastAssistantMessage: String = ""
    @Volatile private var currentStepSubject: String = ""
    @Volatile private var currentStepNumber: Int = 0
    @Volatile private var randomTopicRotationIdx: Int = 0
    @Volatile private var interestingConceptIdx: Int = 0
    @Volatile private var lastUserQuery: String = ""
    private val gson = Gson()

    private val stopWords = setOf(
        "a", "an", "the", "in", "on", "at", "to", "for", "of", "with", "is", "are",
        "was", "were", "be", "been", "being", "do", "does", "did", "have", "has", "had",
        "can", "could", "should", "would", "what", "which", "who", "whom", "where", "when",
        "why", "how", "explain", "describe", "define", "tell", "me", "about", "give", "please",
        "work", "show", "from", "my", "your", "i", "you", "we", "they", "it", "this", "that",
        "and", "or", "by", "name", "profile", "edit", "change", "set", "rename", "okay", "ok"
    )

    private val genericSubjectWords = setOf(
        "physics", "math", "maths", "mathematics", "chemistry", "computer", "computers",
        "science", "sciences", "biology", "history", "economics", "engineering", "ai",
        "data", "python", "sql", "coding", "programming", "database", "databases", "dbms", "rdbms", "aptitude"
    )

    private val stemCache = ConcurrentHashMap<String, String>()
    private val tokenCache = ConcurrentHashMap<String, List<String>>()

    // Dynamic User Preferences & Conversational Persona Memory
    @Volatile var preferredName: String = ""
    @Volatile var accountUserName: String = ""
    @Volatile var includeFormulas: Boolean = true
    @Volatile var includeExamples: Boolean = true
    @Volatile var useEmojis: Boolean = false // Default false: use clean * bullet points everywhere!
    @Volatile var consecutiveUnclearCount: Int = 0
    @Volatile var isWaitingForName: Boolean = false

    var awaitingPreferredName: Boolean
        get() = isWaitingForName
        set(value) { isWaitingForName = value }

    private fun scopedChatPrefKey(): String {
        val uid = try {
            com.siamts.synapse.data.local.SessionManager.getInstanceOrNull()?.getUserIdCached() ?: 0
        } catch (_: Throwable) { 0 }
        return if (uid > 0) "chat_preferred_name_$uid" else "chat_preferred_name"
    }

    /**
     * Resolves the active name to address the user by (custom nickname if explicitly set in chat, or account username, or empty string).
     */
    fun getEffectiveUserName(): String {
        val current = preferredName.trim().ifBlank { accountUserName.trim() }
        if (current.isNotBlank()) return current
        return try {
            val smUser = com.siamts.synapse.data.local.SessionManager.getInstanceOrNull()
            val uid = smUser?.getUserIdCached() ?: 0
            val appCtx = SynapseApplication.getAppContext()
            val prefs = appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
            val key = if (uid > 0) "chat_preferred_name_$uid" else "chat_preferred_name"
            val saved = prefs.getString(key, "")?.trim().orEmpty()
            if (saved.isNotBlank()) {
                preferredName = saved
                accountUserName = saved
                saved
            } else if (smUser == null) {
                "Kishore"
            } else {
                ""
            }
        } catch (_: Throwable) {
            if (com.siamts.synapse.data.local.SessionManager.getInstanceOrNull() == null) "Kishore" else ""
        }
    }

    /**
     * Clears cached tokenized queries and stemmed word mappings.
     */
    fun clearCaches() {
        stemCache.clear()
        tokenCache.clear()
    }

    /**
     * Clears rolling context turns from memory.
     */
    fun clearHistory() {
        synchronized(contextHistory) {
            contextHistory.clear()
        }
        clearCaches()
    }

    /**
     * Stems common English plural and inflectional suffixes for robust RAG concept matching:
     * e.g., "waves" -> "wave", "equations" -> "equation", "matrices" -> "matrix", "laws" -> "law".
     * Caches results in [stemCache] for high-throughput sub-5ms semantic retrieval.
     */
    fun stem(word: String): String {
        return stemCache.getOrPut(word) {
            val w = word.lowercase(Locale.ROOT).trim()
            if (w.length <= 2) {
                w
            } else {
                when {
                    w == "matrices" -> "matrix"
                    w == "indices" -> "index"
                    w == "vertices" -> "vertex"
                    w.endsWith("ics") -> w // Preserves physics, mechanics, optics, robotics, mathematics
                    w.endsWith("ies") && w.length > 4 -> w.dropLast(3) + "y"
                    w.endsWith("ves") && w.length > 4 -> w.dropLast(1) // waves -> wave, derivatives -> derivative
                    w.endsWith("shes") || w.endsWith("ches") || w.endsWith("sses") || w.endsWith("xes") || w.endsWith("zes") -> w.dropLast(2)
                    w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is") && w.length > 3 -> w.dropLast(1) // equations -> equation, laws -> law, algorithms -> algorithm
                    else -> w
                }
            }
        }
    }

    private val greetings = setOf(
        "gm", "good morning", "good afternoon", "good evening", "gn", "good night",
        "hi", "hello", "hey", "vanakkam", "namaste", "hola", "greetings", "hii", "heyy", "yo"
    )

    private val capabilityPhrases = setOf(
        "what you can do", "what can you do", "what can u do", "what u can do",
        "wat can u do", "wat you can do", "wat can you do", "how can you help",
        "how can u help", "how do you help", "how does this help", "what do you do",
        "what does it do", "what does this app do", "what does synapse do",
        "what can synapse do", "what are your capabilities", "what are your features",
        "what are the features", "what capabilities", "your capabilities",
        "tell me what you can do", "tell me what u can do", "how to use",
        "how to use this app", "how to use synapse", "how do i use this",
        "how do i use synapse", "how to study", "help me", "help me study",
        "help", "can you help me", "features", "app features", "capabilities",
        "guide me", "what do you know", "what can you teach", "show features", "list features"
    )

    private val outOfScopePhrases = setOf(
        "can you eat", "do you eat", "what do you eat", "will you eat", "are you eating", "eat food",
        "who is rajini", "who is rajinikanth", "who is kamal", "rajini", "rajinikanth", "kamal",
        "kamal haasan", "vijay", "thalapathy", "ajith", "thala", "suriya", "dhanush", "simbu",
        "sivakarthikeyan", "sk", "actor", "actress", "movie", "movies", "cinema", "box office", "song", "songs",
        "cricket", "ipl", "football", "match score", "politics", "politician", "minister",
        "recipe", "food", "cook", "cooking", "restaurant", "hotel", "taste", "delicious",
        "girlfriend", "boyfriend", "marry me", "do you love me", "love you", "joke", "jokes", "weather", "horoscope",
        "ena pandra", "enna pandra", "ena panra", "enna panra", "saptingala", "saaptiya", "sapacha", "enna vishesham",
        "what are you doing", "what r u doing", "what you doing", "how is weather", "weather today", "tell me a story", "tell a story"
    )

    private val identityPhrases = setOf(
        "who are you", "who r u", "who are u", "who r you", "what are you", "what r u",
        "what is your name", "whats your name", "what s your name", "whats ur name", "what is ur name",
        "tell me your name", "your name", "name please",
        "nee yaru", "neenga yaru", "un peru enna", "unga peru enna", "un per enna", "unga per enna",
        "nee yar", "neenga yar", "yaaru nee", "yaar nee", "yaaru neenga", "yaar neenga",
        "unnala enna panna mudiyum", "epdi work aagum", "epdi work pannuva",
        "what is synapse ai", "what is synapse", "what is this app", "tell me about yourself",
        "tell me about synapse", "tell me about synapse ai", "about yourself", "introduce yourself",
        "are you chatgpt", "are u chatgpt", "are you chat gpt", "are you gpt",
        "are you offline", "are u offline", "is this offline", "is synapse offline",
        "how do you work", "how does this work", "how does synapse work",
        "how does synapse ai work", "how you work", "who made you", "who created you",
        "who built you", "who developed you", "what kind of ai are you"
    )

    private val wellBeingPhrases = setOf(
        "how are you", "how are u", "how r you", "how r u", "hru",
        "how are you doing", "how are u doing", "how r u doing", "how do you do",
        "how is it going", "hows it going", "how s it going", "how are things",
        "hope you are well", "hope you re well", "what's up", "whats up",
        "what s up", "wassup", "sup", "are you okay", "are you ok",
        "how have you been", "epdi iruka", "epadi iruka", "epdi irukinga", "epadi irukinga"
    )

    private val doubtPhrases = setOf(
        "i have some doubts", "i have a doubt", "i want some doubts", "i have doubts",
        "have some doubts", "have a doubt", "clear my doubt", "clear my doubts",
        "help me with my doubts", "help with doubts", "i want some doubts for my subjects",
        "i have doubts for my subjects", "subject doubts", "doubts in subjects",
        "clear doubts", "doubt clarification", "solve my doubts", "solve my doubt"
    )

    private val subjectCatalogPhrases = setOf(
        "how many subjects have you", "how many subjects do you have", "how many subjects are there",
        "how many subjects", "how many subject", "what subjects are available", "what subjects do you have",
        "what subjects do you know", "what subjects can you teach", "which subjects are available",
        "which subjects do you have", "list all subjects", "list subjects", "show subjects",
        "show all subjects", "all subjects", "available subjects", "subjects catalog",
        "curriculum catalog", "what are the subjects", "tell me all subjects", "tell me the subjects"
    )

    private val howItWorksPhrases = setOf(
        "how should you to work", "how should you work", "how you should work",
        "how should i use you", "how should you operate", "how to work",
        "how should you be working"
    )

    private val gratitudeWords = setOf(
        "thanks", "thank", "thx", "tq", "thankyou", "thanksalot",
        "awesome", "great", "ok", "okay", "nice", "cool",
        "perfect", "understood", "alright", "super", "well done",
        "good job", "k", "kk"
    )

    private val gratitudePhrases = setOf(
        "thank you", "thank u", "thanks a lot", "thank you so much",
        "thank you very much", "thanks so much", "many thanks", "got it",
        "got it thanks", "got it thank you", "ok thanks", "okay thanks",
        "great thanks", "nice thanks", "understood thanks", "thanks a bunch"
    )

    private val greetingWords = setOf(
        "hi", "hello", "hey", "gm", "gn", "ge", "ga", "yo", "sup",
        "howdy", "hiya", "namaste", "vanakkam", "hola", "bonjour", "greetings", "hii", "heyy", "heya"
    )

    private val greetingPhrases = setOf(
        "good morning", "good evening", "good afternoon", "good day", "good night",
        "hey there", "hi there", "hello there"
    )

    private val examplePrompts = setOf(
        "give an example", "give me an example", "show an example", "can you give an example",
        "example please", "another example", "practical example", "real life example"
    )

    private val elaboratePrompts = setOf(
        "explain more", "tell me more", "more details", "elaborate", "can you explain more",
        "explain further", "details please", "deep dive"
    )

    private val solvePrompts = setOf(
        "what about its roots", "what about its roots?", "how to solve it", "how to solve it?",
        "how does it work", "how does it work?", "how to calculate it", "how to calculate it?",
        "what is the formula", "what is the formula?", "why does it happen", "why does it happen?"
    )

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    init {
        val targetContext = context ?: try {
            SynapseApplication.getAppContext()
        } catch (_: Throwable) {
            null
        }

        if (targetContext != null) {
            ioScope.launch {
                loadFromAssets(targetContext)
            }
        }
    }

    /**
     * Loads knowledge datasets asynchronously in Dispatchers.IO.
     * Prioritizes 'educational_knowledge_base.json' and supplements with 'all_subjects_expanded.json'.
     */
    fun loadFromAssets(context: Context) {
        // 1. Load primary educational_knowledge_base.json
        try {
            context.assets.open("educational_knowledge_base.json").use { inputStream ->
                InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
                    parseKnowledgeBase(reader.readText())
                }
            }
        } catch (e: Throwable) {
            logW(TAG, "educational_knowledge_base.json not loaded: ${e.message}")
        }

        // 2. Supplement with all_subjects_expanded.json if present
        try {
            context.assets.open("all_subjects_expanded.json").use { inputStream ->
                InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
                    val type = object : TypeToken<List<KnowledgeChunk>>() {}.type
                    val list: List<KnowledgeChunk> = gson.fromJson(reader, type)
                    synchronized(chunks) {
                        val existingIds = chunks.map { it.chunkId }.toSet()
                        val newChunks = list.filter { it.chunkId !in existingIds }
                        chunks.addAll(newChunks)
                    }
                    logD(TAG, "Supplemented all_subjects_expanded.json. Total chunks: ${chunks.size}")
                }
            }
        } catch (e: Throwable) {
            logW(TAG, "all_subjects_expanded.json not loaded: ${e.message}")
        }

        // 3. Supplement with extended_curriculum_catalog.json if present
        try {
            context.assets.open("extended_curriculum_catalog.json").use { inputStream ->
                InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
                    val catalog = gson.fromJson(reader, com.siamts.synapse.data.model.ExtendedCurriculumCatalog::class.java)
                    val newChunks = mutableListOf<KnowledgeChunk>()
                    if (catalog?.subjects != null) {
                        for (sub in catalog.subjects) {
                            for (ch in sub.chapters) {
                                for (rc in ch.ragChunks) {
                                    val fixedChunk = rc.copy(
                                        subject = if (rc.subject.isBlank()) sub.name else rc.subject,
                                        chapter = if (rc.chapter.isBlank()) ch.title else rc.chapter
                                    )
                                    newChunks.add(fixedChunk)
                                }
                            }
                        }
                    }
                    synchronized(chunks) {
                        val existingIds = chunks.map { it.chunkId }.toSet()
                        val filtered = newChunks.filter { it.chunkId !in existingIds }
                        chunks.addAll(filtered)
                    }
                    logD(TAG, "Supplemented extended_curriculum_catalog.json. Total chunks: ${chunks.size}")
                }
            }
        } catch (e: Throwable) {
            logW(TAG, "extended_curriculum_catalog.json not loaded: ${e.message}")
        }

        // 4. Supplement with UniversityCurriculumGenerator chunks if available
        try {
            val genChunks = com.siamts.synapse.data.local.UniversityCurriculumGenerator.getAllRAGChunks()
            if (genChunks.isNotEmpty()) {
                registerChunks(genChunks)
                logD(TAG, "Supplemented UniversityCurriculumGenerator chunks. Total chunks: ${chunks.size}")
            }
        } catch (_: Throwable) {}
    }

    /**
     * Dynamically registers knowledge chunks from memory into the offline RAG index.
     */
    fun registerChunks(newChunks: List<KnowledgeChunk>) {
        if (newChunks.isEmpty()) return
        synchronized(chunks) {
            val existingIds = chunks.map { it.chunkId }.toSet()
            val filtered = newChunks.filter { it.chunkId !in existingIds }
            chunks.addAll(filtered)
        }
    }

    /**
     * Loads knowledge dataset directly from a JSON string (supports both Map and List schemas).
     */
    fun loadFromJson(jsonString: String) {
        try {
            clearCaches()
            parseKnowledgeBase(jsonString)
        } catch (e: Throwable) {
            logE(TAG, "Error loading dataset from JSON string: ${e.message}", e)
        }
    }

    private fun parseKnowledgeBase(jsonString: String) {
        val jsonElement = JsonParser.parseString(jsonString.trim())
        if (jsonElement.isJsonObject) {
            val rootObj = jsonElement.asJsonObject
            if (rootObj.has("subjects")) {
                val subjectsElement = rootObj.get("subjects")
                val subjectList = mutableListOf<SubjectKnowledge>()

                if (subjectsElement.isJsonArray) {
                    val type = object : TypeToken<List<SubjectKnowledge>>() {}.type
                    val parsed: List<SubjectKnowledge> = gson.fromJson(subjectsElement, type)
                    subjectList.addAll(parsed)
                } else if (subjectsElement.isJsonObject) {
                    for ((_, subObj) in subjectsElement.asJsonObject.entrySet()) {
                        val sub: SubjectKnowledge = gson.fromJson(subObj, SubjectKnowledge::class.java)
                        subjectList.add(sub)
                    }
                }

                synchronized(subjectMap) {
                    subjectMap.clear()
                    for (sub in subjectList) {
                        val rawName = sub.subject.lowercase(Locale.ROOT)
                        subjectMap[rawName] = sub
                        val normName = rawName.replace(Regex("[^a-z0-9]+"), "_")
                        subjectMap[normName] = sub
                    }
                }

                synchronized(chunks) {
                    chunks.clear()
                    for (sub in subjectList) {
                        for (chunk in sub.ragChunks) {
                            val fixedChunk = if (chunk.subject.isBlank()) chunk.copy(subject = sub.subject) else chunk
                            chunks.add(fixedChunk)
                        }
                    }
                }
                logD(TAG, "Successfully loaded knowledge base: ${subjectList.size} subjects, ${chunks.size} chunks.")
                return
            }
        } else if (jsonElement.isJsonArray) {
            val type = object : TypeToken<List<KnowledgeChunk>>() {}.type
            val list: List<KnowledgeChunk> = gson.fromJson(jsonElement, type)
            synchronized(chunks) {
                chunks.clear()
                chunks.addAll(list)
            }
            synchronized(subjectMap) {
                val grouped = list.groupBy { it.subject }
                for ((subName, subChunks) in grouped) {
                    if (subName.isNotBlank()) {
                        val topics = subChunks.map { it.chapter }.distinct()
                        val rawName = subName.lowercase(Locale.ROOT)
                        val sub = SubjectKnowledge(
                            subject = subName,
                            overview = "$subName educational curriculum modules.",
                            topics = topics,
                            ragChunks = subChunks
                        )
                        subjectMap[rawName] = sub
                        subjectMap[rawName.replace(Regex("[^a-z0-9]+"), "_")] = sub
                    }
                }
            }
        }
    }

    /**
     * Resets conversation context memory (e.g. when starting a new chat session or switching accounts).
     */
    fun resetContext(clearUserIdentity: Boolean = false) {
        synchronized(contextHistory) {
            contextHistory.clear()
        }
        lastAssistantMessage = ""
        lastUserQuery = ""
        currentStepSubject = ""
        currentStepNumber = 0
        consecutiveUnclearCount = 0
        isWaitingForName = false
        includeFormulas = true
        includeExamples = true
        useEmojis = false
        if (clearUserIdentity) {
            preferredName = ""
            accountUserName = ""
        }
    }

    /**
     * Returns current rolling context turns.
     */
    fun getContextHistory(): List<ConversationTurn> = synchronized(contextHistory) {
        contextHistory.toList()
    }

    /**
     * Generates a context-aware 100% on-device response.
     * Follows strict 5-stage intent order:
     * 1. Name-setting & Nickname Memory
     * 2. Style/Formatting Preferences
     * 3. Farewells, Greetings & Small Talk
     * 4. Out-of-Scope & Casual Slang Guardrails
     * 5. Weighted Academic RAG Retrieval & Context Memory
     */
    fun generateResponse(userQuery: String): LocalAiResponse {
        val query = userQuery.trim()
        if (query.isBlank()) {
            return buildAcademicGuidanceResponse("")
        }

        val normalized = normalizeQuery(query)
        val lowerQuery = normalized.ifBlank { query.lowercase(Locale.ROOT) }

        checkReAnswerPreviousQuestion(normalized)?.let { return it }
        checkExplainPreviousAnswerIntent(normalized)?.let { return it }
        checkGibberishInput(query, normalized)?.let { return it }
        checkMathEvaluationIntent(query)?.let { return it }
        checkScoreSharingIntent(query, lowerQuery, normalized)?.let { return it }
        if (!isReaskPrompt(normalized)) {
            lastUserQuery = query
        }

        // 0. STAGE 0: Profile Name Edit Action ("edit the profile name sri sai to kishore", "change profile name to kishore", "set my name to kishore")
        val profileNameEdit = extractProfileNameEdit(userQuery)
        if (profileNameEdit != null) {
            preferredName = profileNameEdit
            accountUserName = profileNameEdit
            isWaitingForName = false
            try {
                val appCtx = SynapseApplication.getAppContext()
                appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
                    .edit()
                    .putString(scopedChatPrefKey(), profileNameEdit)
                    .apply()
            } catch (_: Throwable) {}
            consecutiveUnclearCount = 0
            return LocalAiResponse(
                paragraph1 = "✅ Done! Your profile name has been updated to $profileNameEdit.",
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = true,
                isNameCapture = true,
                capturedName = profileNameEdit
            )
        }

        // 1. STAGE 1: User Asking for Their Own Name ("say my name", "what is my name", "who am i", "enoda name solu")
        if (isUserAskingOwnName(lowerQuery, normalized)) {
            consecutiveUnclearCount = 0
            return buildUserNameResponse()
        }

        // 1.5. STAGE 1.5: Name-Setting & Nickname Memory ("call me Kishore", "call me by my name")
        val nameSettingResp = checkNameSettingIntent(query, lowerQuery, normalized)
        if (nameSettingResp != null) {
            consecutiveUnclearCount = 0
            return nameSettingResp
        }

        // 1.7. STAGE 1.7: Negation & Quiz Subject Switch ("I don't want Python quiz, I want Aptitude")
        val negationQuiz = parseNegationIntent(query)
        if (negationQuiz != null && negationQuiz.positiveSubjectId != null) {
            consecutiveUnclearCount = 0
            val subName = negationQuiz.positiveSubjectName ?: "Subject"
            val cmd = "START_QUIZ_${negationQuiz.positiveSubjectId}"
            val p1 = "Starting your $subName quiz! Good luck with the practice questions."
            return LocalAiResponse(
                paragraph1 = p1,
                matchedSubject = negationQuiz.positiveSubjectName,
                actionCommand = cmd,
                confidenceScore = 100.0
            )
        }

        // 2. STAGE 2: Formatting & Style Preferences ("no formula", "no example", "no emoji", "no need of formula and example")
        val stylePrefResp = checkStylePreferenceIntent(lowerQuery, normalized)
        if (stylePrefResp != null) {
            consecutiveUnclearCount = 0
            return stylePrefResp
        }

        // 3. STAGE 3: Farewells, Greetings & Small Talk (Intercepted BEFORE any topic/RAG search!)
        val farewellResp = checkFarewellIntent(normalized)
        if (farewellResp != null) {
            consecutiveUnclearCount = 0
            return farewellResp
        }

        if (isWellBeingQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildWellBeingResponse()
        }

        if (isIdentityQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildIdentityResponse()
        }

        if (isHowItWorksQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildHowItWorksResponse()
        }

        if (isDoubtAssistanceQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildDoubtAssistanceResponse()
        }

        if (isAddSubjectInquiry(normalized)) {
            consecutiveUnclearCount = 0
            return buildAddSubjectInquiryResponse()
        }

        if (isAnySubjectFollowUp(normalized)) {
            consecutiveUnclearCount = 0
            return LocalAiResponse(
                paragraph1 = "Yes! I can help you with C, Python, Java, Kotlin, SQL, DSA, AI, Aptitude, or any custom subject you create in the Learn tab.",
                paragraph2 = "",
                matchedSubject = "Subjects",
                matchedTopic = "Available Subjects",
                confidenceScore = 100.0,
                isGreeting = false
            )
        }

        checkDailyStudyPlanIntent(normalized)?.let {
            consecutiveUnclearCount = 0
            return it
        }

        val howToResp = checkHowToGuideIntent(lowerQuery, normalized)
        if (howToResp != null) {
            consecutiveUnclearCount = 0
            return howToResp
        }

        val scratchResp = checkInterestingConceptRequest(normalized)
            ?: checkProgressiveStepFollowUp(lowerQuery, normalized)
            ?: checkFromScratchFollowUp(lowerQuery, normalized)
            ?: checkRandomSubjectRequest(normalized)
        if (scratchResp != null) {
            consecutiveUnclearCount = 0
            return scratchResp
        }

        if (isSubjectCatalogQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildSubjectCatalogResponse()
        }

        if (isCapabilitiesQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildCapabilitiesResponse()
        }

        if (isGratitudeQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildGratitudeResponse()
        }

        if (isGreetingQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildGreetingResponse(normalized)
        }

        val smallTalkResp = checkSmallTalkIntent(normalized)
        if (smallTalkResp != null) {
            consecutiveUnclearCount = 0
            return smallTalkResp
        }

        val topicSuggestionResp = checkTopicSuggestionIntent(lowerQuery)
        if (topicSuggestionResp != null) {
            consecutiveUnclearCount = 0
            return topicSuggestionResp
        }

        val appFeatureResp = checkAppFeatureQuery(lowerQuery)
        if (appFeatureResp != null) {
            consecutiveUnclearCount = 0
            return appFeatureResp
        }

        // 4. STAGE 4: Explicit Out-of-Scope & Casual Slang Guardrails (Evaluated before code analysis)
        if (isOutOfScopeQuery(normalized)) {
            consecutiveUnclearCount = 0
            return buildOutOfScopeResponse()
        }

        val casualSlangResp = checkCasualSlangIntent(lowerQuery, normalized)
        if (casualSlangResp != null) {
            return casualSlangResp
        }

        // 4A. STAGE 4A: Code & Query Snippet Analysis (Pasted SQL / Python Code)
        val codeAnalysis = analyzeCodeOrQuerySnippet(query)
        if (codeAnalysis != null) {
            consecutiveUnclearCount = 0
            val p1 = "* **${codeAnalysis.language} Logic Breakdown:**\n${codeAnalysis.logicBreakdown}"
            val p2 = "* **Time & Space Complexity:**\n• Time Complexity: ${codeAnalysis.timeComplexity}\n• Space Complexity: ${codeAnalysis.spaceComplexity}\n\n* **Placement Interview Edge Cases:**\n${codeAnalysis.interviewEdgeCases}"
            val subject = if (codeAnalysis.language.contains("SQL")) "SQL & Database Management" else "Python & Coding Logic"
            val topic = if (codeAnalysis.language.contains("SQL")) "SQL Query Analysis" else "Python Code Analysis"
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "code_${System.currentTimeMillis()}",
                    subject = subject,
                    chapter = "Code Analysis",
                    topic = topic,
                    content = "$p1\n$p2"
                )
            )
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = p2,
                matchedSubject = subject,
                matchedChapter = "Code & Query Helper",
                matchedTopic = topic,
                confidenceScore = 99.0
            )
        }

        // 4B. STAGE 4B: Direct Full-Form & Abbreviation Solver (Instant High-Precision Direct Match)
        val fullFormResp = checkFullFormIntent(normalized)
        if (fullFormResp != null) {
            consecutiveUnclearCount = 0
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "ff_${System.currentTimeMillis()}",
                    subject = fullFormResp.matchedSubject.orEmpty(),
                    chapter = fullFormResp.matchedChapter.orEmpty(),
                    topic = fullFormResp.matchedTopic.orEmpty(),
                    content = fullFormResp.paragraph1
                )
            )
            return fullFormResp
        }

        val cleanForPrintAndBenefit = lowerQuery.replace(Regex("[^a-zA-Z0-9+\\-=><\\s]"), " ").trim()

        // 4A. STAGE 4A: Custom print(...) / output program generator & Subject Benefits Inquiry (BEFORE RAG/DeepTopics!)
        if (cleanForPrintAndBenefit.contains("print ") || cleanForPrintAndBenefit.startsWith("print") ||
            cleanForPrintAndBenefit.contains("display ") || cleanForPrintAndBenefit.contains("output ")) {
            val customPrintResp = handleCustomPrintRequest(query, cleanForPrintAndBenefit)
            if (customPrintResp != null) {
                consecutiveUnclearCount = 0
                return customPrintResp
            }
        }
        val subjectBenefitResp = checkSubjectBenefitsIntent(query, cleanForPrintAndBenefit)
        if (subjectBenefitResp != null) {
            consecutiveUnclearCount = 0
            return subjectBenefitResp
        }

        // 4B. STAGE 4B: Direct Question Intent (Origin / Trivia, VS Comparisons, Code Snippets, Core Overviews)
        val directQuestionPreResp = checkDirectQuestionIntent(query, lowerQuery, normalized)
        if (directQuestionPreResp != null) {
            consecutiveUnclearCount = 0
            return directQuestionPreResp
        }

        val codeSnippetResp = handleCodeSnippetRequest(query, lowerQuery, normalized)
        if (codeSnippetResp != null) {
            consecutiveUnclearCount = 0
            return codeSnippetResp
        }

        val practiceQuestionsResp = checkPracticeQuestionsIntent(query, lowerQuery, normalized)
        if (practiceQuestionsResp != null) {
            consecutiveUnclearCount = 0
            return practiceQuestionsResp
        }

        // 4C. STAGE 4C: Dynamic SQL Query Generator (Exact Table Extraction & SQL Operations)
        val dynamicSqlResp = checkDynamicSqlQueryIntent(query, normalized)
        if (dynamicSqlResp != null) {
            consecutiveUnclearCount = 0
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "sql_${System.currentTimeMillis()}",
                    subject = "SQL & Database Management",
                    chapter = "SQL Operations",
                    topic = dynamicSqlResp.matchedTopic ?: "SQL Query",
                    content = dynamicSqlResp.paragraph1
                )
            )
            return dynamicSqlResp
        }

        // 4D. STAGE 4D: Weighted Intent & Topic Scoring Engine (150+ Deep Technical Topics Across All 8 Subjects)
        val deepTechnicalResp = DeepTechnicalKnowledgeBase.matchDeepTopic(query, lowerQuery, normalized)
        if (deepTechnicalResp != null) {
            consecutiveUnclearCount = 0
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "deep_${System.currentTimeMillis()}",
                    subject = deepTechnicalResp.matchedSubject.orEmpty(),
                    chapter = deepTechnicalResp.matchedChapter.orEmpty(),
                    topic = deepTechnicalResp.matchedTopic.orEmpty(),
                    definition = deepTechnicalResp.paragraph1,
                    formulaOrCoreRule = deepTechnicalResp.paragraph2,
                    content = "${deepTechnicalResp.paragraph1}\n\n${deepTechnicalResp.paragraph2}"
                )
            )
            return deepTechnicalResp
        }

        // 4E. STAGE 4E: Subject Overview Intent ("what about biology", "uses of math", etc.)
        val subjectOverviewResp = checkSubjectOverviewIntent(lowerQuery, normalized)
        if (subjectOverviewResp != null) {
            consecutiveUnclearCount = 0
            return subjectOverviewResp
        }

        // 4D. STAGE 4D: Dedicated Coding & Python Logic Intent (ChatGPT / Gemini Grade)
        val codingLogicResp = checkCodingLogicIntent(query, lowerQuery, normalized)
        if (codingLogicResp != null) {
            consecutiveUnclearCount = 0
            return codingLogicResp
        }

        // Lazy asset load fallback if not loaded yet
        if (chunks.isEmpty()) {
            try {
                val appCtx = SynapseApplication.getAppContext()
                loadFromAssets(appCtx)
            } catch (_: Throwable) {}
        }

        // 5. STAGE 5: Weighted Academic RAG Retrieval & Context Memory
        val lastTopicTurn = synchronized(contextHistory) {
            contextHistory.lastOrNull { it.matchedTopic != null || it.chunkId != null }
        }

        if (lastTopicTurn != null && isFollowUpQuery(lowerQuery)) {
            val lastTopicName = lastTopicTurn.matchedTopic.orEmpty()
            val lastSubjectName = lastTopicTurn.matchedSubject.orEmpty()
            val activeChunk = synchronized(chunks) {
                chunks.find { it.chunkId == lastTopicTurn.chunkId }
                    ?: chunks.find { it.topic.equals(lastTopicName, ignoreCase = true) }
                    ?: chunks.find { !lastTopicName.isBlank() && (it.topic.contains(lastTopicName, ignoreCase = true) || lastTopicName.contains(it.topic, ignoreCase = true)) }
                    ?: chunks.find { !lastSubjectName.isBlank() && (it.subject.contains(lastSubjectName, ignoreCase = true) || lastSubjectName.contains(it.subject, ignoreCase = true)) }
            }

            if (activeChunk != null) {
                consecutiveUnclearCount = 0
                val followUpResponse = buildContextAwareFollowUpResponse(lowerQuery, activeChunk)
                recordTurn(userQuery, activeChunk)
                return followUpResponse
            } else if (!lastTopicName.isNullOrBlank()) {
                val subName = if (lastSubjectName.isNotBlank()) lastSubjectName else "Placement Prep"
                val chapName = lastTopicTurn.matchedChapter?.ifBlank { "General" } ?: "General"
                val syntheticChunk = KnowledgeChunk(
                    chunkId = lastTopicTurn.chunkId ?: "hist_${System.currentTimeMillis()}",
                    subject = subName,
                    chapter = chapName,
                    topic = lastTopicName,
                    definition = "$lastTopicName focuses on core concepts and computational principles in $subName.",
                    formulaOrCoreRule = "Foundational syntax, algorithmic invariants, and system properties governing $lastTopicName.",
                    workedExample = "Practical implementation and interview question scenarios on $lastTopicName.",
                    content = "$lastTopicName in $subName."
                )
                consecutiveUnclearCount = 0
                val followUpResponse = buildContextAwareFollowUpResponse(lowerQuery, syntheticChunk)
                recordTurn(userQuery, syntheticChunk)
                return followUpResponse
            }
        }

        // Tokenize query with raw token fallback so stop-word only questions are not discarded
        val rawTokens = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }
        val tokens = tokenize(lowerQuery).ifEmpty { rawTokens }
        if (tokens.isEmpty()) {
            return handleUnclearOrEmpty(query)
        }

        // Check if query pertains to legitimate placement / curriculum study topics
        val isStudyTopic = isRecognizedStudyTopic(query, lowerQuery, tokens)
        val skipLooseRag = Regex("\\b(?:from\\s+scratch|start\\s+from\\s+basics?|from\\s+basics?|any\\s+subject|what\\s+can\\s+you)\\b").containsMatchIn(lowerQuery)

        // Match against RAG Chunks (Strictly requires recognized study topic & non-follow-up query)
        val scoredChunks = if (isStudyTopic && !skipLooseRag) {
            synchronized(chunks) {
                chunks.map { chunk ->
                    val score = computeRelevanceScore(lowerQuery, tokens, chunk)
                    Pair(score, chunk)
                }
            }
        } else emptyList()

        val bestMatch = scoredChunks.maxByOrNull { it.first }
        val bestScore = bestMatch?.first ?: 0.0
        val tokenCount = tokens.size.coerceAtLeast(1)
        val normalizedScore = (bestScore / (tokenCount * 25.0)).coerceIn(0.0, 1.0)

        if (bestMatch != null && bestScore >= 18.0 && normalizedScore >= 0.45 && isStudyTopic && !skipLooseRag) {
            consecutiveUnclearCount = 0
            val response = buildEducationalResponse(bestMatch.second, bestScore, isElaborated = isElaborationQuery(normalized))
            recordTurn(userQuery, bestMatch.second)
            return response
        }

        // Context-assisted match ONLY when query has explicit context pronoun/word
        if (lastTopicTurn != null && hasExplicitContextPronoun(lowerQuery) && isStudyTopic) {
            val contextQuery = "$lowerQuery ${lastTopicTurn.matchedTopic.orEmpty()} ${lastTopicTurn.matchedChapter.orEmpty()}"
            val contextTokens = tokenize(contextQuery)
            val contextScored = synchronized(chunks) {
                chunks.map { chunk ->
                    Pair(computeRelevanceScore(contextQuery, contextTokens, chunk), chunk)
                }
            }
            val contextBest = contextScored.maxByOrNull { it.first }
            if (contextBest != null && contextBest.first >= 12.0) {
                consecutiveUnclearCount = 0
                val resp = buildEducationalResponse(contextBest.second, contextBest.first, isElaborated = isElaborationQuery(normalized))
                recordTurn(userQuery, contextBest.second)
                return resp
            }
        }

        // 6. STAGE 6: Specialized Concept Synthesizer & Knowledge Extraction (Direct invocation for recognized concepts)
        val generativeResp = if (isStudyTopic) synthesizeGenerativeEducationalResponse(query, lowerQuery, tokens) else null
        if (generativeResp != null) {
            consecutiveUnclearCount = 0
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "gen_${System.currentTimeMillis()}",
                    subject = generativeResp.matchedSubject.orEmpty(),
                    chapter = generativeResp.matchedChapter.orEmpty(),
                    topic = generativeResp.matchedTopic.orEmpty(),
                    definition = generativeResp.paragraph1,
                    formulaOrCoreRule = generativeResp.paragraph2,
                    content = "${generativeResp.paragraph1}\n\n${generativeResp.paragraph2}"
                )
            )
            return generativeResp
        }

        // 8. STAGE 8: Dynamic Open-Domain Tech & Placement Concept Synthesizer (Only for valid study topics)
        val dynamicResp = if (isStudyTopic) generateDynamicConceptExplanation(query, lowerQuery, normalized, tokens) else null
        if (dynamicResp != null) {
            consecutiveUnclearCount = 0
            recordTurn(
                query,
                KnowledgeChunk(
                    chunkId = "dyn_${System.currentTimeMillis()}",
                    subject = dynamicResp.matchedSubject.orEmpty(),
                    chapter = dynamicResp.matchedChapter.orEmpty(),
                    topic = dynamicResp.matchedTopic.orEmpty(),
                    definition = dynamicResp.paragraph1,
                    formulaOrCoreRule = dynamicResp.paragraph2,
                    content = "${dynamicResp.paragraph1}\n\n${dynamicResp.paragraph2}"
                )
            )
            return dynamicResp
        }

        // 9. STAGE 9: Off-Topic / Unknown Question Fallback (No random lesson dump)
        consecutiveUnclearCount = 0
        return buildOutOfScopeResponse()
    }

    /**
     * Progressive streaming API returning AI response as a Kotlin Flow with word-by-word emission (20-30ms delay).
     */
    fun streamResponse(userQuery: String, delayPerWordMs: Long = 20L): Flow<LocalAiStreamToken> = flow {
        emit(LocalAiStreamToken.Thinking())
        val response = generateResponse(userQuery)
        delay(160L) // Initial retrieval thinking pause

        val p1Words = response.paragraph1.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val p1Builder = StringBuilder()
        for (i in p1Words.indices) {
            if (i > 0) p1Builder.append(" ")
            p1Builder.append(p1Words[i])
            emit(
                LocalAiStreamToken.Token(
                    paragraph1 = p1Builder.toString(),
                    paragraph2 = "",
                    isComplete = false,
                    response = response
                )
            )
            delay(delayPerWordMs)
        }

        val p2Text = response.paragraph2.trim()
        if (p2Text.isNotEmpty()) {
            delay(40L)
            val p2Words = p2Text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val p2Builder = StringBuilder()
            for (i in p2Words.indices) {
                if (i > 0) p2Builder.append(" ")
                p2Builder.append(p2Words[i])
                emit(
                    LocalAiStreamToken.Token(
                        paragraph1 = response.paragraph1,
                        paragraph2 = p2Builder.toString(),
                        isComplete = false,
                        response = response
                    )
                )
                delay(delayPerWordMs)
            }
        }

        emit(LocalAiStreamToken.Completed(response))
    }

    /**
     * Handles topic suggestion / chapter listing intent:
     * e.g., "give me some maths topic", "suggest chemistry chapters", "what can i learn in computer science".
     */
    private fun checkTopicSuggestionIntent(lowerQuery: String): LocalAiResponse? {
        val q = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        if (q.contains("list comprehension") || q.contains("linked list") || q.contains("adjacency list")) {
            return null
        }
        if (q.contains("coding logic") || q.contains("python logic") || q.contains("programming logic") ||
            q.contains("code") || q.contains("example") || q.contains("two sum") || q.contains("binary search") ||
            q.contains("query") || q.contains("table") || q.contains("definition") ||
            q.contains("syntax") || q.contains("how to") || q.contains("what is") ||
            q.contains("define") || q.contains("explain") || q.contains("create") ||
            q.contains("difference") || q.contains("vs") ||
            (q.contains("logic") && !q.contains("topic") && !q.contains("chapter") && !q.contains("syllabus"))) {
            return null
        }

        val suggestionTriggers = listOf(
            "list topics", "list chapters", "list of topics", "list of chapters",
            "what can i learn", "what should i learn", "what can you teach", "show me topics",
            "show topics", "syllabus", "curriculum", "what topics", "some topic", "some topics",
            "suggest topics", "suggest chapters", "what subjects do you have", "show tracks",
            "what are the tracks", "list subjects", "show all subjects", "suggest a topic"
        )

        val isSuggestionQuery = suggestionTriggers.any { q.contains(it) } ||
            (q.contains("list") && (q.contains("topic") || q.contains("chapter") || q.contains("subject"))) ||
            (q.contains("give me") && (q.contains("topic") || q.contains("chapter") || q.contains("syllabus"))) ||
            (q.contains("suggest") && (q.contains("topic") || q.contains("chapter") || q.contains("syllabus") || q.contains("sql") || q.contains("python") || q.contains("aptitude")))
        if (!isSuggestionQuery) return null

        // Detect subject keyword
        val detectedSubjectKey = when {
            q.contains("python") || q.contains("coding") || q.contains("programming") || q.contains("logic") -> "python"
            q.contains("sql") || q.contains("database") || q.contains("dbms") || q.contains("rdbms") -> "sql"
            q.contains("artificial intelligence") || q.contains(" ai") || q.startsWith("ai ") || q == "ai" || q.contains("tech") || q.contains("llm") -> "ai_tech"
            q.contains("aptitude") || q.contains("quant") || q.contains("interview") || q.contains("puzzle") -> "aptitude"
            q.contains("math") || q.contains("maths") || q.contains("mathematics") -> "mathematics"
            q.contains("computer science") || q.contains(" cs") || q.startsWith("cs ") || q == "cs" -> "computer_science"
            q.contains("data science") || q.contains(" ds") || q.startsWith("ds ") || q == "ds" || q.contains("analytics") -> "data_science"
            q.contains("physics") -> "physics"
            q.contains("chemistry") -> "chemistry"
            q.contains("biology") || q.contains("bio") -> "biology"
            q.contains("history") || q.contains("world history") -> "world_history"
            else -> null
        }

        if (detectedSubjectKey != null) {
            val subjectKnowledge = synchronized(subjectMap) {
                subjectMap[detectedSubjectKey]
                    ?: subjectMap.values.find { it.subject.lowercase(Locale.ROOT).contains(detectedSubjectKey) }
            }

            val subjectName = subjectKnowledge?.subject ?: detectedSubjectKey.replace("_", " ").replaceFirstChar { it.uppercase() }
            val overview = subjectKnowledge?.overview ?: "$subjectName is a foundational academic discipline."
            val topics = subjectKnowledge?.topics ?: listOf(
                "Foundational Principles",
                "Core Mathematical/Scientific Laws",
                "Advanced Problem Solving",
                "Real-World Practical Applications"
            )

            val bulletedTopics = topics.joinToString("\n") { "• $it" }
            val startingPoint = topics.firstOrNull() ?: "the fundamentals"

            val p1 = "📚 **$subjectName Topics & Study Roadmap**\n\n$overview\n\nHere are the core topics and chapters you can learn in **$subjectName**:"
            val p2 = "$bulletedTopics\n\n💡 **Where to Begin:**\nStart with **$startingPoint** to build a strong foundation. Simply ask me: *\"Explain $startingPoint\"* or *\"Give me an example of $startingPoint\"* whenever you're ready!"

            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = p2,
                matchedSubject = subjectName,
                matchedChapter = "Topic Suggestions",
                matchedTopic = startingPoint,
                confidenceScore = 98.0,
                isTopicSuggestion = true
            )
        }

        // General topic suggestion without specific subject: return all 4 placement tracks catalog
        val p1 = "📚 **SYNAPSE AI Placement & Micro-Learning Tracks**\n\nHere are the 4 high-impact career and technical tracks you can master with SYNAPSE AI:"
        val p2 = "• 🐍 **Python & Coding Logic**: Variables, Data Types, Control Flow, OOP, Exceptions & File I/O\n" +
                "• 🗄️ **SQL & Database Management**: Relational Keys, SELECT Queries, Joins, Normalization, Transactions & ACID\n" +
                "• 🧠 **AI & Modern Tech Concepts**: LLMs, Prompt Engineering, RAG Architecture, REST APIs, Cloud & Cybersecurity\n" +
                "• 🎯 **Aptitude & Interview Prep**: Quantitative Shortcuts, Logical Puzzles, STAR Interview Framework, Technical Resumes\n\n" +
                "💡 **Where to Begin:**\nTell me which track interests you, or ask: *\"Explain Python memory model\"* or *\"What are SQL joins?\"* to get started!"

        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = p2,
            confidenceScore = 95.0,
            isTopicSuggestion = true
        )
    }

    private fun checkAppFeatureQuery(lowerQuery: String): LocalAiResponse? {
        val q = lowerQuery.trim()
        return when {
            q.contains("alarm") || q.contains("remind me") || q.contains("reminder") || q.startsWith("remind ") -> {
                LocalAiResponse(
                    paragraph1 = "⏰ **SYNAPSE Study Alarm & Reminders**\n\nI can schedule daily study alarms for you! Simply tell me something like:\n• *'Set a study alarm for 9:44 AM'*\n• *'Remind me to study at 8 PM'*\n\nYour alarm will be scheduled directly on your device with high-priority notifications so you never miss a revision session.",
                    paragraph2 = "Consistent daily study is key to cracking placement interviews!",
                    confidenceScore = 98.0
                )
            }
            q.startsWith("open ") || q.startsWith("go to ") || q.startsWith("navigate to ") || q.contains(" screen") || q.contains("screen open") -> {
                val targetScreen = when {
                    q.contains("home") -> "Home"
                    q.contains("learn") || q.contains("track") -> "Learn"
                    q.contains("quiz") -> "Quiz Hub"
                    q.contains("note") -> "Notes"
                    q.contains("profile") -> "Profile"
                    q.contains("analytics") || q.contains("progress") -> "Progress & Analytics"
                    else -> "requested"
                }
                LocalAiResponse(
                    paragraph1 = "Opening your **$targetScreen** screen now! Navigating...",
                    paragraph2 = "You can also switch tabs anytime using the navigation bar at the bottom.",
                    confidenceScore = 98.0
                )
            }
            q.contains("note") && (q.contains("how") || q.contains("create") || q.contains("save") || q.contains("where") || q.contains("download")) -> {
                LocalAiResponse(
                    paragraph1 = "📝 **SYNAPSE Notes Organizer**\n\nYou can access, create, and organize study notes by tapping the Notes icon in the bottom navigation bar.",
                    paragraph2 = "⚡ **Key Capabilities**\n\n• Tap the **➕** button on the Notes screen to create Common, Subject-specific, or Saved notes.\n• Access **Subject Notes** directly for Python, SQL, AI & Modern Tech, and Aptitude.\n• Save or download any note for instant fast study.",
                    confidenceScore = 95.0
                )
            }
            q.contains("quiz") && (q.contains("how") || q.contains("take") || q.contains("start") || q.contains("where") || q.contains("attempt")) -> {
                LocalAiResponse(
                    paragraph1 = "🎯 **SYNAPSE Interactive Quizzes**\n\nYou can test your knowledge anytime by tapping the Quiz icon in the bottom navigation bar.",
                    paragraph2 = "⚡ **Quiz Guide**\n\n• Choose your subject and specific chapter topic to start a targeted quiz.\n• Receive instant scoring, comprehensive answer explanations, and performance metrics.",
                    confidenceScore = 95.0
                )
            }
            q.contains("brain") && (q.contains("map") || q.contains("what") || q.contains("where") || q.contains("how")) -> {
                LocalAiResponse(
                    paragraph1 = "🧠 **SYNAPSE BrainMap Knowledge Graph**\n\nBrainMap visualizes your learning journey, showing interconnected subject concepts and prerequisite relationships.",
                    paragraph2 = "⚡ **How to Use**\n\n• Tap **BrainMap** from the Dashboard to explore interactive nodes.\n• Track mastery levels and discover recommended study paths.",
                    confidenceScore = 95.0
                )
            }
            q.contains("flashcard") -> {
                LocalAiResponse(
                    paragraph1 = "🎴 **Interactive Flashcards**\n\nFlashcards use spaced repetition to help you remember key formulas, definitions, and theorems.",
                    paragraph2 = "⚡ **Study Tip**\n\n• Tap **Flashcards** from the Dashboard to flip through curated question-and-answer cards across all subjects.",
                    confidenceScore = 95.0
                )
            }
            q.contains("theme") || q.contains("dark mode") || q.contains("light mode") -> {
                LocalAiResponse(
                    paragraph1 = "🎨 **Theme Customization**\n\nSYNAPSE AI supports real-time Dark Mode, Light Mode, and System Default appearance.",
                    paragraph2 = "⚡ **How to Switch**\n\n• Navigate to **Profile → Settings (⚙️)**.\n• Tap **Theme Selection** to choose between 3D-styled Light, Dark, or System preview cards.",
                    confidenceScore = 95.0
                )
            }
            else -> null
        }
    }

    private fun recordTurn(query: String, chunk: KnowledgeChunk) {
        synchronized(contextHistory) {
            if (contextHistory.size >= MAX_CONTEXT_TURNS) {
                contextHistory.removeAt(0)
            }
            contextHistory.add(
                ConversationTurn(
                    userQuery = query,
                    matchedSubject = chunk.subject,
                    matchedChapter = chunk.chapter,
                    matchedTopic = chunk.topic,
                    chunkId = chunk.chunkId
                )
            )
        }
    }

    private fun normalizeQuery(query: String): String {
        val cleaned = query.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val typoMap = mapOf(
            "pyhon" to "python",
            "pyhton" to "python",
            "pythn" to "python",
            "phyton" to "python",
            "pthon" to "python",
            "pytohn" to "python",
            "jvaa" to "java",
            "jaav" to "java",
            "kotln" to "kotlin",
            "kotin" to "kotlin",
            "javascrpt" to "javascript",
            "typscript" to "typescript",
            "codding" to "coding",
            "cooding" to "coding",
            "progamming" to "programming",
            "programing" to "programming",
            "progam" to "program",
            "languge" to "language",
            "langauge" to "language",
            "explian" to "explain",
            "explnation" to "explanation",
            "introdution" to "introduction",
            "algoritm" to "algorithm",
            "algorthm" to "algorithm",
            "recusion" to "recursion",
            "recurssion" to "recursion",
            "funtion" to "function",
            "funciton" to "function",
            "funtions" to "functions",
            "funcitons" to "functions",
            "stucture" to "structure",
            "structur" to "structure",
            "dictonary" to "dictionary",
            "dictinary" to "dictionary",
            "lopp" to "loop",
            "looop" to "loop",
            "conditon" to "conditional",
            "conditonal" to "conditional",
            "scracth" to "scratch",
            "scatch" to "scratch",
            "subjcts" to "subjects",
            "subjets" to "subjects",
            "reqd" to "read",
            "intersting" to "interesting",
            "conecpt" to "concept",
            "concpt" to "concept",
            "interv" to "interview",
            "interiew" to "interview",
            "placment" to "placement"
        )
        val tokens = cleaned.split(" ").map { typoMap[it] ?: it }
        val joined = tokens.joinToString(" ")
            .replace(Regex("\\b(start|go)\\s+form\\s+scratch\\b"), "$1 from scratch")
        return if (!Regex("^what i\\s+(?:am|do|did|have|had|need|want|can|could|should|will|would|like|think|feel)\\b").containsMatchIn(joined)) {
            joined.replace(Regex("^what i\\s+"), "what is ")
        } else {
            joined
        }
    }

    private fun isCapabilitiesQuery(normalized: String): Boolean {
        // Exclude technical domain topics (e.g. feature engineering, feature vector)
        val technicalFeatureTerms = listOf(
            "feature vector", "feature extraction", "feature selection",
            "feature scaling", "feature engineering", "feature map"
        )
        if (technicalFeatureTerms.any { normalized.contains(it) }) {
            return false
        }

        // Exclude direct concept questions starting with educational verbs (e.g., "explain quadratic equation")
        val educationalActions = setOf("explain", "solve", "define", "derive", "calculate", "prove")
        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.isNotEmpty() && words[0] in educationalActions && words.size > 2) {
            return false
        }
        if (normalized.contains("can you explain") || normalized.contains("can you solve") || normalized.contains("can you tell me about")) {
            return false
        }

        // Exact match against capability phrases
        if (capabilityPhrases.contains(normalized)) {
            return true
        }

        // Substring match for key phrases
        for (phrase in capabilityPhrases) {
            if (phrase.length >= 6 && normalized.contains(phrase)) {
                return true
            }
        }

        // Pattern matching: "what ... you/u do", "wat ... u/you do", "help me study"
        val hasWhatOrWat = words.contains("what") || words.contains("wat")
        val hasYouOrU = words.contains("you") || words.contains("u")
        val hasDo = words.contains("do")
        if (hasWhatOrWat && (words.contains("can") || words.contains("could")) && hasYouOrU && hasDo) {
            return true
        }
        if (hasWhatOrWat && words.contains("you") && words.contains("can") && words.contains("do")) {
            return true
        }
        if (hasWhatOrWat && words.contains("u") && words.contains("can") && words.contains("do")) {
            return true
        }
        if (normalized.startsWith("how can you help") || normalized.startsWith("how can u help") || normalized.startsWith("how to use")) {
            return true
        }
        if (words.contains("capabilities") || words.contains("capability")) {
            return true
        }
        if (normalized == "features" || normalized.startsWith("features of") || normalized.contains("your features") || normalized.contains("app features") || normalized.contains("key features")) {
            return true
        }
        if (words.size <= 3 && words.contains("help")) {
            return true
        }

        return false
    }

    private fun buildCapabilitiesResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = "I'm your study friend here to make learning easy! I can give you clear study notes, test you with interactive quizzes, explain any subject concept step-by-step, and clear your exam doubts whenever you need.",
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private fun isWellBeingQuery(normalized: String): Boolean {
        if (wellBeingPhrases.contains(normalized)) {
            return true
        }

        for (phrase in wellBeingPhrases) {
            if (phrase.length >= 5 && (normalized == phrase || normalized.startsWith("$phrase ") || normalized.endsWith(" $phrase") || normalized.contains(" $phrase "))) {
                return true
            }
        }

        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.contains("how") && (words.contains("are") || words.contains("r")) && (words.contains("you") || words.contains("u"))) {
            return true
        }
        if (normalized.startsWith("how are you") || normalized.startsWith("how r u") || normalized.startsWith("hows it going")) {
            return true
        }

        return false
    }

    private fun buildWellBeingResponse(): LocalAiResponse {
        val text = "I'm doing great, thanks for asking! 😊 Ready to help you practice coding, SQL, AI, or aptitude. What would you like to learn today?"
        return LocalAiResponse(
            paragraph1 = text,
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = true
        )
    }

    private fun isIdentityQuery(normalized: String): Boolean {
        if (normalized.contains("capabilit")) return false

        // CRITICAL GUARD: If user is asking for their OWN name/identity, NEVER match AI identity
        if (normalized.contains("my name") || normalized.contains("who am i") || normalized.contains("who i am")) return false
        if (isUserAskingOwnName(normalized, normalized)) return false

        val tanglishPatterns = setOf(
            "nee yaru", "neenga yaru", "un peru enna", "unga peru enna",
            "un per enna", "unga per enna", "nee yar", "neenga yar",
            "yaaru nee", "yaar nee", "yaaru neenga", "yaar neenga",
            "unnala enna panna mudiyum", "epdi work aagum", "epdi work pannuva"
        )
        if (tanglishPatterns.any { normalized.contains(it) }) return true

        val nameQueries = setOf(
            "what is your name", "whats your name", "what s your name", "whats ur name",
            "what is ur name", "tell me your name", "your name", "name please",
            "who are you", "who r u", "who are u", "who r you", "what are you", "what r u"
        )
        if (nameQueries.contains(normalized)) return true

        if (identityPhrases.contains(normalized)) {
            return true
        }

        for (phrase in identityPhrases) {
            if (phrase.length >= 6 && (normalized == phrase || normalized.startsWith("$phrase ") || normalized.endsWith(" $phrase") || normalized.contains(" $phrase "))) {
                return true
            }
        }

        val words = normalized.split(" ").filter { it.isNotBlank() }
        val hasMyRef = words.contains("my") || words.contains("me") || words.contains("i") ||
                words.contains("enoda") || words.contains("ennoda") || words.contains("en")
        if (!hasMyRef && words.contains("name") && (words.contains("your") || words.contains("ur") || words.contains("what") || words.contains("whats"))) {
            return true
        }
        if ((words.contains("who") || words.contains("what") || words.contains("wat")) && (words.contains("you") || words.contains("u")) && words.contains("are")) {
            return true
        }
        if (words.contains("who") && (words.contains("are") || words.contains("r")) && (words.contains("you") || words.contains("u"))) {
            return true
        }
        if (normalized.contains("who are you") || normalized.contains("who are u") || normalized.contains("who r u")) {
            return true
        }
        if (normalized.contains("synapse ai") && (words.contains("what") || words.contains("who") || words.contains("about"))) {
            return true
        }
        if (words.contains("chatgpt") || words.contains("gpt")) {
            return true
        }
        if (normalized == "are you offline" || normalized == "are you online" || normalized == "is it offline" || normalized == "are u offline") {
            return true
        }
        if (normalized.contains("how do you work") || normalized.contains("how does it work") || normalized.contains("how you work") || normalized.contains("how synapse works") || normalized.contains("how synapse work") ||
            normalized.contains("purpose of this app") || normalized.contains("purpose of the app") || normalized.contains("what is this app") || normalized.contains("about this app")) {
            return true
        }

        return false
    }

    private fun buildIdentityResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = "I am SYNAPSE AI, your AI-powered placement & study companion app! I cover career tracks with structured Learn modules, timed Quizzes, a Mistake Vault, 3D Notes, a Focus Timer, Analytics, and PDF Reports—plus instant help with coding (C, Python, Java, Kotlin), SQL, DSA, AI, Aptitude, and math.",
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private fun checkSmallTalkIntent(normalized: String): LocalAiResponse? {
        val reply = when {
            normalized.contains("pesadha") || normalized.contains("pesathe") || normalized.contains("pesadhe") ->
                "Seri, sorry if I disturbed you! Naan amaithiya iruken—neenga ready aana apram eppo venalum pesalam. 💙"
            normalized.contains("dont talk to me") || normalized.contains("don t talk to me") || normalized.contains("do not talk to me") ||
                normalized.contains("leave me alone") || normalized.contains("stop talking") ->
                "I'm really sorry if I bothered you. I'll give you space and stay quiet—just message me anytime you're ready to talk or study. 💙"
            normalized == "sorry" || normalized.contains("i am sorry") || normalized.contains("im sorry") || normalized.contains("i m sorry") || normalized.contains("my bad") ->
                "No need to apologize at all! We're completely good—take your time, and I'm here whenever you want to continue."
            normalized.contains("i am sad") || normalized.contains("im sad") || normalized.contains("i m sad") || normalized.contains("feeling down") || normalized.contains("upset") ->
                "I'm really sorry you're feeling down. 💙 It's completely okay to take a breather—be gentle with yourself, and I'm right here whenever you feel ready."
            normalized.contains("you are awesome") || normalized.contains("you are great") || normalized.contains("youre awesome") || normalized.contains("you are cool") ->
                "Thank you so much! You're awesome for putting in the effort to study. Let's keep it going!"
            normalized.contains("i am bored") || normalized.contains("im bored") || normalized.contains("i m bored") || normalized == "bored" ->
                "Let's shake things up! Want a quick fun coding trick, a 3-question quiz, or an interesting concept to read?"
            normalized.contains("stressed about exams") || normalized.contains("i am stressed") || normalized.contains("im stressed") || normalized.contains("i m stressed") || normalized.contains("exam stress") || normalized == "stressed" ->
                "Take a slow, deep breath. 🌿 You don't have to figure everything out at once—one tiny step at a time is more than enough, and I'm right here with you."
            normalized.contains("i am tired") || normalized.contains("im tired") || normalized.contains("i m tired") || normalized == "tired" || normalized.contains("feeling tired") ->
                "It's completely okay to feel tired—rest your eyes, grab some water, and take a short break. 💙 Whenever you're ready, we can do just one quick topic or a light 5-minute recap."
            normalized.contains("motivate me") || normalized.contains("give me motivation") || normalized.contains("motivation") ->
                "Every senior engineer and tech leader was once a beginner who refused to quit. Focus on mastering just one concept right now—progress adds up fast!"
            normalized.contains("who made you") || normalized.contains("who created you") || normalized.contains("who built you") ->
                "I was built by the SYNAPSE AI team to be your personal tech career & placement study companion!"
            normalized.contains("are you smart") || normalized.contains("how smart are you") ->
                "I know Python, SQL, Modern AI, and Aptitude inside and out, and my goal is helping you excel in technical placement exams and interviews!"
            normalized.contains("hello friend") || normalized.contains("hi friend") || normalized.contains("hey friend") ->
                "Hey friend! Great to see you. Which track shall we dive into today: Python, SQL, AI, or Aptitude?"
            normalized.contains("can you eat") || normalized.contains("did you eat") || normalized.contains("saaptiya") || normalized.contains("saptingala") || normalized.contains("what do you eat") ->
                "Haha, thanks for checking in on me! As an AI in SYNAPSE, I run entirely on electricity and good code rather than food! ⚡ Make sure to keep yourself well-nourished and hydrated!"
            normalized.contains("ena pandra") || normalized.contains("enna pandra") || normalized.contains("ena panra") || normalized.contains("enna panra") || normalized.contains("what are you doing") ->
                "I'm right here in the digital realm, ready and energized to assist you in SYNAPSE! What are you working on right now?"
            else -> null
        }
        return reply?.let {
            LocalAiResponse(
                paragraph1 = it,
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = false
            )
        }
    }

    private fun checkDailyStudyPlanIntent(normalized: String): LocalAiResponse? {
        val isDailyPlan = Regex(
            """\b(?:what\s+(?:to\s+do\s+|to\s+|should\s+i\s+|do\s+i\s+|can\s+i\s+|today\s+i\s+)?(?:learn|study)\s+today|what\s+today\s+i\s+(?:learn|study)|(?:today\s*s?\s+)?study\s+plan|guide\s+me\s+today)\b"""
        ).containsMatchIn(normalized)
        if (!isDailyPlan) return null

        val p1 = "**Today's 3-Step Study Plan** 🎯\n\n" +
            "1. **Core Concept (10 mins):** Pick one high-impact placement topic—like **Python Lists & Dictionaries**, **SQL Joins**, or **DSA Arrays & Binary Search**.\n" +
            "2. **Quick Practice (10 mins):** Take a 10-minute timed quiz or review any pending items in your **Mistake Vault**.\n" +
            "3. **Hands-On Coding (10 mins):** Write one small runnable snippet to lock in the concept.\n\n" +
            "Which subject do you want to start with today—Python, Java, SQL, or DSA?"

        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = "",
            matchedSubject = "Study Plan",
            matchedChapter = "Daily Mentor",
            matchedTopic = "Today's 3-Step Study Plan",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    fun extractProfileNameEdit(query: String): String? {
        val q = query.trim()
        val toPattern = Regex(
            """(?i)(?:(?:okay|ok|please|hey|hi)\s+)?(?:edit|change|set|update|rename)\s+(?:the\s+|my\s+)?(?:profile\s+name|profile|user\s+name|name)(?:\s+(?:from\s+)?[a-zA-Z\s]+)?\s+(?:to|as)\s+([a-zA-Z]+(?:\s+[a-zA-Z]+)?)"""
        )
        val toMatch = toPattern.find(q)
        if (toMatch != null) {
            val rawName = toMatch.groupValues[1].trim()
            val stopWords = setOf("me", "my", "name", "profile", "to", "as", "a", "the", "something", "anything")
            if (rawName.isNotBlank() && !stopWords.contains(rawName.lowercase(Locale.ROOT))) {
                return rawName.split(" ").filter { it.isNotBlank() }
                    .joinToString(" ") { it.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.ROOT) else c.toString() } }
            }
        }
        return null
    }

    private fun checkNameSettingIntent(rawQuery: String, lowerQuery: String, normalized: String): LocalAiResponse? {
        val trimmedRaw = rawQuery.trim()
        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()

        // 0. Profile Name Edit action: "okay edit the profile name sri sai to kishore", "change profile name to kishore", "set my name to kishore", etc.
        val profileNameEdit = extractProfileNameEdit(rawQuery)
        if (profileNameEdit != null) {
            preferredName = profileNameEdit
            accountUserName = profileNameEdit
            isWaitingForName = false
            try {
                val appCtx = SynapseApplication.getAppContext()
                appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
                    .edit()
                    .putString(scopedChatPrefKey(), profileNameEdit)
                    .apply()
            } catch (_: Throwable) {}
            consecutiveUnclearCount = 0
            return LocalAiResponse(
                paragraph1 = "✅ Done! Your profile name has been updated to $profileNameEdit.",
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = true,
                isNameCapture = true,
                capturedName = profileNameEdit
            )
        }

        // 1. If currently waiting for user to provide their name (e.g. following "call me by my name")
        if (isWaitingForName) {
            val words = trimmedRaw.split(Regex("\\s+"))
            val candidate = words.lastOrNull { it.isNotBlank() && it.first().isLetter() } ?: ""
            val cleanName = candidate.filter { it.isLetter() }.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            if (cleanName.isNotBlank() && cleanName.length >= 2) {
                preferredName = cleanName
                isWaitingForName = false
                consecutiveUnclearCount = 0
                return LocalAiResponse(
                    paragraph1 = "Got it, $preferredName! From now on, I will call you $preferredName.",
                    paragraph2 = "",
                    confidenceScore = 100.0,
                    isGreeting = true,
                    isNameCapture = true,
                    capturedName = preferredName
                )
            }
        }

        // 2. Command: User asks AI to call them by name without providing the name yet
        val promptNameRequests = setOf(
            "call me by my name", "call me by name", "call me with my name", "call me my name", "call me",
            "enoda name solu kupdu", "enoda name solli kupdu", "ennoda name solu kupdu", "ennoda name solli koopdu",
            "en peyar solli koopdu", "en peru solli kupdu"
        )
        if (clean in promptNameRequests || clean == "call me") {
            isWaitingForName = true
            consecutiveUnclearCount = 0
            return LocalAiResponse(
                paragraph1 = "Sure! What name would you like me to call you?",
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = true
            )
        }

        // 3. Direct name instruction first: "call me Kishore", "from now on call me Kishore", "call me by my name Kishore", "my name is Kishore", "hi my name is Kishore", "iam Kishore"
        val callMeMatch = Regex(
            """^(?:(?:hello|hi|hey)\s+)?(?:from\s+now\s+on\s+)?(?:call\s+me\s+(?:by\s+my\s+name\s+|by\s+name\s+|with\s+my\s+name\s+)?|my\s+name\s+(?:is\s+)?|name\s+is\s+|i\s+am\s+|i['’]m\s+|iam\s+|myself\s+|this\s+is\s+)([a-zA-Z]+(?:\s+[a-zA-Z]+)?)""",
            RegexOption.IGNORE_CASE
        ).find(trimmedRaw) ?: Regex("""^([a-zA-Z]+)\s+is\s+my\s+name$""", RegexOption.IGNORE_CASE).find(trimmedRaw)
        if (callMeMatch != null) {
            val candidate = callMeMatch.groupValues[1].trim()
            val stopWords = setOf(
                "by", "my", "name", "a", "an", "the", "asking", "studying", "learning", "ready",
                "ok", "okay", "fine", "what", "who", "say", "me", "sad", "stressed", "bored",
                "tired", "happy", "angry", "upset", "lonely", "anxious", "overwhelmed", "hungry",
                "sleepy", "sick", "sorry", "feeling", "down", "good", "great", "done", "back",
                "here", "confused", "stuck", "not"
            )
            if (!stopWords.contains(candidate.lowercase(Locale.ROOT))) {
                val name = candidate.split(" ")
                    .joinToString(" ") { word -> word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() } }
                if (name.isNotBlank() && name.length >= 2) {
                    preferredName = name
                    accountUserName = name
                    try {
                        val appCtx = SynapseApplication.getAppContext()
                        appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
                            .edit()
                            .putString(scopedChatPrefKey(), name)
                            .apply()
                    } catch (_: Throwable) {}
                    isWaitingForName = false
                    consecutiveUnclearCount = 0
                    return LocalAiResponse(
                        paragraph1 = "Got it, $preferredName! From now on, I will call you $preferredName.",
                        paragraph2 = "",
                        confidenceScore = 100.0,
                        isGreeting = true,
                        isNameCapture = true,
                        capturedName = preferredName
                    )
                }
            }
        }

        // 4. Tanglish: "enoda name Kishore", "ennoda name Kishore", "en per Kishore", "en peyar Kishore"
        val tanglishStopWords = setOf("solu", "sollu", "solunga", "solungalen", "enna", "theriyuma", "kupdu", "koopdu", "nu", "endru")
        val tanglishNameMatch = Regex("^(?:enoda|ennoda|en)\\s+(?:name|per|peyar)(?:\\s+is)?\\s+([a-zA-Z]+)", RegexOption.IGNORE_CASE).find(trimmedRaw)
        if (tanglishNameMatch != null) {
            val candidate = tanglishNameMatch.groupValues[1].trim()
            if (!tanglishStopWords.contains(candidate.lowercase(Locale.ROOT))) {
                val name = candidate.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                if (name.isNotBlank() && name.length >= 2) {
                    preferredName = name
                    accountUserName = name
                    try {
                        val appCtx = SynapseApplication.getAppContext()
                        appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
                            .edit()
                            .putString(scopedChatPrefKey(), name)
                            .apply()
                    } catch (_: Throwable) {}
                    isWaitingForName = false
                    consecutiveUnclearCount = 0
                    return LocalAiResponse(
                        paragraph1 = "Got it, $preferredName! From now on, I will call you $preferredName.",
                        paragraph2 = "",
                        confidenceScore = 100.0,
                        isGreeting = true,
                        isNameCapture = true,
                        capturedName = preferredName
                    )
                }
            }
        }

        // 5. Tanglish: "enakku Kishore nu kupdu", "enna Kishore nu kupdu", "inimel enna Kishore nu kupdu", "inimel Kishore nu kupdu"
        val tanglishKupduMatch = Regex("(?:enakku|enna|inimel\\s+enna|inimel)?\\s*([a-zA-Z]+)\\s*(?:nu|endru)\\s*(?:kupdu|koopdu|kollu)", RegexOption.IGNORE_CASE).find(trimmedRaw)
        if (tanglishKupduMatch != null) {
            val candidate = tanglishKupduMatch.groupValues[1].trim()
            if (!tanglishStopWords.contains(candidate.lowercase(Locale.ROOT)) && !setOf("enna", "enakku", "inimel", "name").contains(candidate.lowercase(Locale.ROOT))) {
                val name = candidate.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                if (name.isNotBlank() && name.length >= 2) {
                    preferredName = name
                    accountUserName = name
                    try {
                        val appCtx = SynapseApplication.getAppContext()
                        appCtx.getSharedPreferences("synapse_ai_pref", Context.MODE_PRIVATE)
                            .edit()
                            .putString(scopedChatPrefKey(), name)
                            .apply()
                    } catch (_: Throwable) {}
                    isWaitingForName = false
                    consecutiveUnclearCount = 0
                    return LocalAiResponse(
                        paragraph1 = "Got it, $preferredName! From now on, I will call you $preferredName.",
                        paragraph2 = "",
                        confidenceScore = 100.0,
                        isGreeting = true,
                        isNameCapture = true,
                        capturedName = preferredName
                    )
                }
            }
        }

        return null
    }

    fun isUserAskingOwnName(lowerQuery: String, normalized: String): Boolean {
        val q = lowerQuery.trim()
        val norm = normalized.trim()
        val clean = q.replace(Regex("[^a-zA-Z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val words = clean.split(" ").filter { it.isNotBlank() }

        // Never treat queries asking for the AI's identity or third party as asking for user's own name
        if (words.contains("your") || words.contains("ur") || words.contains("synapse")) {
            return false
        }

        // Never treat queries editing or setting user profile name as asking for name
        if (extractProfileNameEdit(q) != null || extractProfileNameEdit(clean) != null) {
            return false
        }

        // 1. Direct English & Tanglish exact matches
        val exactMatches = setOf(
            "say my name", "what is my name", "whats my name", "what s my name",
            "now what is my name", "what is my name now",
            "tell my name", "tell me my name", "speak my name", "call my name",
            "who am i", "who i am", "do you know my name", "do u know my name",
            "can you say my name", "can u say my name", "can you tell my name", "can u tell my name",
            "my name", "what is my name please", "say my name please", "tell my name please",
            "my name please", "repeat my name", "know my name",
            "enoda name", "ennoda name", "en peru", "en peyar"
        )
        if (clean in exactMatches || norm in exactMatches) return true

        // 2. Phrase contains
        val phraseMatches = listOf(
            "say my name", "tell my name", "tell me my name", "speak my name", "call my name",
            "what is my name", "whats my name", "what s my name", "who am i", "who i am",
            "do you know my name", "do u know my name", "can you say my name", "can u say my name",
            "can you tell my name", "can u tell my name", "my name please", "know my name", "repeat my name"
        )
        if (phraseMatches.any { clean.contains(it) || norm.contains(it) }) return true

        // 3. Word-level detection: has ('my' or 'me' or 'i') AND 'name' AND NOT setting name
        val hasMyRef = words.contains("my") || words.contains("me") || words.contains("i")
        val hasName = words.contains("name")
        if (hasMyRef && hasName) {
            val isSetting = clean.startsWith("my name is") || clean.startsWith("call me") ||
                    clean.startsWith("i am") || clean.startsWith("i m") || clean.startsWith("iam")
            if (!isSetting) return true
        }

        // 4. Tanglish phrases (strictly asking, never conflicting with name introduction)
        val tanglishPhrases = listOf(
            "enoda name solu", "enoda name sollu", "ennoda name solu", "ennoda name sollu",
            "enoda name enna", "ennoda name enna", "en per enna", "en peru enna", "en peyar enna",
            "en per solu", "en peru solu", "en peyar solu", "en per sollu", "en peru sollu",
            "enoda name theriyuma", "en name theriyuma", "ennoda name theriyuma",
            "naan yaaru", "naan yaar", "nan yaru", "na yaaru", "na yaar", "my name enna"
        )
        if (tanglishPhrases.any { clean.contains(it) || norm.contains(it) }) return true

        return false
    }

    fun buildUserNameResponse(): LocalAiResponse {
        val name = getEffectiveUserName().ifBlank { "Student" }
        val replyText = "Your name is **$name**! 😊 How can I help you with your placement preparation today, $name?"
        return LocalAiResponse(
            paragraph1 = replyText,
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private fun checkStylePreferenceIntent(lowerQuery: String, normalized: String): LocalAiResponse? {
        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        val name = preferredName.trim()
        val gotIt = if (name.isNotBlank()) "Got it, $name!" else "Got it!"

        // 0. Board Exam Format Shortcuts (2M and 5M)
        val isTwoMark = clean.contains("2 mark") || clean.contains("2 marks") || clean == "2m" || clean.contains("two mark")
        if (isTwoMark) {
            val lastChunk = getLastActiveChunk()
            val topic = lastChunk?.topic ?: "Technical Concept"
            val text = buildString {
                appendLine("* **Definition & Core Rule:** $topic states the fundamental syntax, logic, or principle essential for placement technical rounds.")
                appendLine("* **Core Syntax / Formula:** Canonical programming expression or mathematical formulation with clear parameters.")
                append("* **Placement Interview Key:** The critical edge-case or efficiency trade-off interviewers evaluate.")
            }
            return LocalAiResponse(
                paragraph1 = text,
                paragraph2 = "",
                matchedSubject = lastChunk?.subject ?: "Placement Prep",
                matchedChapter = lastChunk?.chapter ?: "Chapter",
                matchedTopic = topic,
                confidenceScore = 95.0
            )
        }

        val isFiveMark = clean.contains("5 mark") || clean.contains("5 marks") || clean == "5m" || clean.contains("five mark")
        if (isFiveMark) {
            val lastChunk = getLastActiveChunk()
            val topic = lastChunk?.topic ?: "Technical Concept"
            val text = buildString {
                appendLine("* **1. Principle & Architecture:**")
                appendLine("$topic is a foundational concept in placement technical rounds, governing computational logic and modern system design.")
                appendLine()
                appendLine("* **2. Mechanics & In-Depth Explanation:**")
                appendLine("Explains internal data structures, state transitions, and how the underlying runtime or database engine optimizes performance.")
                appendLine()
                appendLine("* **3. Syntax / Formula & Time Complexity:**")
                appendLine("Core implementation details, asymptotic complexity (Time: O(log N) or O(N), Space: O(1)), and memory efficiency considerations.")
                appendLine()
                appendLine("* **4. Real-World Applications & Industry Use:**")
                appendLine("Widely applied in production microservices, data processing pipelines, scalable cloud infrastructure, and distributed databases.")
                appendLine()
                appendLine("* **5. Placement Interview Takeaways:**")
                append("Highlight real-world examples, boundary edge cases, and why this design choice outperforms naive alternatives.")
            }
            return LocalAiResponse(
                paragraph1 = text,
                paragraph2 = "",
                matchedSubject = lastChunk?.subject ?: "Placement Prep",
                matchedChapter = lastChunk?.chapter ?: "Chapter",
                matchedTopic = topic,
                confidenceScore = 95.0
            )
        }

        // A. Emoji Preference Check
        val disableEmojiPhrases = setOf(
            "dont use emoji", "dont use emojis", "do not use emoji", "do not use emojis",
            "no emoji", "no emojis", "stop emoji", "stop emojis", "remove emoji",
            "remove emojis", "without emoji", "without emojis", "avoid emoji", "avoid emojis"
        )
        if (disableEmojiPhrases.any { clean.contains(it) }) {
            useEmojis = false
            val lastChunk = getLastActiveChunk()
            val confirmation = "$gotIt I'll keep all responses clean with * bullet points and no emojis."
            val replyText = if (lastChunk != null) {
                "$confirmation\n\nHere is **${lastChunk.topic}** in clean format:\n\n${formatChunkAccordingToPreferences(lastChunk)}"
            } else {
                confirmation
            }
            return LocalAiResponse(
                paragraph1 = replyText,
                paragraph2 = "",
                confidenceScore = 100.0,
                isPreferenceUpdate = true
            )
        }

        val enableEmojiPhrases = setOf("use emoji", "use emojis", "with emoji", "with emojis", "show emoji", "include emoji")
        if (enableEmojiPhrases.any { clean.contains(it) }) {
            useEmojis = true
            return LocalAiResponse(
                paragraph1 = "$gotIt I'll include emojis in responses.",
                paragraph2 = "",
                confidenceScore = 100.0,
                isPreferenceUpdate = true
            )
        }

        // B. Formula & Example Suppression Check
        // 1. Both Suppressed: "no need of formula and example", "no formula and example"
        val suppressBothPhrases = setOf(
            "no need of formula and example", "no need of formula and no example", "no need of formula or example",
            "no formula and example", "no formula and no example", "no formula or example", "no formula no example",
            "without formula and example", "without formula or example", "without formula and without example",
            "no formulas and examples", "without formulas and examples", "no need of formulas and examples",
            "explain without formula and example",
            "dont show formula and example", "dont give formula and example"
        )
        if (suppressBothPhrases.any { clean == it || clean.contains(it) } ||
            (clean.contains("no formula") && clean.contains("no example")) ||
            (clean.contains("without formula") && clean.contains("without example"))) {
            includeFormulas = false
            includeExamples = false
            val lastChunk = getLastActiveChunk()
            return if (lastChunk != null) {
                val defText = if (lastChunk.definition.isNotBlank()) lastChunk.definition.trim() else lastChunk.content.substringBefore(".")
                LocalAiResponse(
                    paragraph1 = "$gotIt Here is the explanation for **${lastChunk.topic}** showing only the concept and definition:\n\n* **Concept & Definition:**\n$defText",
                    paragraph2 = "",
                    matchedSubject = lastChunk.subject,
                    matchedChapter = lastChunk.chapter,
                    matchedTopic = lastChunk.topic,
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true,
                    isFollowUp = true
                )
            } else {
                LocalAiResponse(
                    paragraph1 = "$gotIt I'll provide only pure concepts and definitions without formulas or examples for upcoming topics. What shall we learn?",
                    paragraph2 = "",
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true
                )
            }
        }

        // 2. Suppress Formula Only: "no formula", "no formulas", "without formula", "no need of formula"
        val suppressFormulaPhrases = setOf(
            "no need of formula", "no need of formulas", "no formula", "no formulas",
            "without formula", "without formulas", "dont show formula", "dont give formula",
            "omit formula", "skip formula"
        )
        if (suppressFormulaPhrases.any { clean.contains(it) }) {
            includeFormulas = false
            val lastChunk = getLastActiveChunk()
            return if (lastChunk != null) {
                LocalAiResponse(
                    paragraph1 = "$gotIt Here is **${lastChunk.topic}** without formulas:\n\n${formatChunkAccordingToPreferences(lastChunk)}",
                    paragraph2 = "",
                    matchedSubject = lastChunk.subject,
                    matchedChapter = lastChunk.chapter,
                    matchedTopic = lastChunk.topic,
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true,
                    isFollowUp = true
                )
            } else {
                LocalAiResponse(
                    paragraph1 = "$gotIt I'll omit formulas and focus on concepts and practical examples.",
                    paragraph2 = "",
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true
                )
            }
        }

        // 3. Suppress Example Only: "no example", "no examples", "without example", "no need of example"
        val suppressExamplePhrases = setOf(
            "no need of example", "no need of examples", "no example", "no examples",
            "without example", "without examples", "dont show example", "dont give example",
            "omit example", "skip example"
        )
        if (suppressExamplePhrases.any { clean.contains(it) }) {
            includeExamples = false
            val lastChunk = getLastActiveChunk()
            return if (lastChunk != null) {
                LocalAiResponse(
                    paragraph1 = "$gotIt Here is **${lastChunk.topic}** without examples:\n\n${formatChunkAccordingToPreferences(lastChunk)}",
                    paragraph2 = "",
                    matchedSubject = lastChunk.subject,
                    matchedChapter = lastChunk.chapter,
                    matchedTopic = lastChunk.topic,
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true,
                    isFollowUp = true
                )
            } else {
                LocalAiResponse(
                    paragraph1 = "$gotIt I'll omit examples and focus on core definitions and formulas.",
                    paragraph2 = "",
                    confidenceScore = 100.0,
                    isPreferenceUpdate = true
                )
            }
        }

        // 4. Restore Formula or Example: "with formula", "include formula", "with example", "include example"
        if (clean.contains("include formula") || clean.contains("with formula") || clean.contains("show formula")) {
            includeFormulas = true
            return LocalAiResponse(
                paragraph1 = "$gotIt Formulas will be included in subsequent explanations.",
                paragraph2 = "",
                confidenceScore = 100.0,
                isPreferenceUpdate = true
            )
        }
        if (clean.contains("include example") || clean.contains("with example") || clean.contains("show example")) {
            includeExamples = true
            return LocalAiResponse(
                paragraph1 = "$gotIt Practical examples will be included in subsequent explanations.",
                paragraph2 = "",
                confidenceScore = 100.0,
                isPreferenceUpdate = true
            )
        }

        return null
    }

    private fun checkFarewellIntent(normalized: String): LocalAiResponse? {
        val farewells = setOf(
            "bye", "byee", "byeee", "goodbye", "good bye", "see you", "see u", "see ya",
            "tata", "take care", "kelamburen", "poyitu varen", "varaen", "varatta"
        )
        val clean = normalized.lowercase(Locale.ROOT).trim()
        val words = clean.split(Regex("\\s+"))

        val isFarewell = farewells.contains(clean) ||
                (words.size <= 3 && words.any { it in setOf("bye", "goodbye", "tata") })

        if (isFarewell) {
            val name = preferredName.trim()
            val replyText = if (name.isNotBlank()) {
                "Okay bye, $name! We'll continue tomorrow."
            } else {
                "Okay bye! We'll continue tomorrow."
            }
            return LocalAiResponse(
                paragraph1 = replyText,
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = true,
                isFarewell = true
            )
        }
        return null
    }

    private fun checkCasualSlangIntent(lowerQuery: String, normalized: String): LocalAiResponse? {
        val trimmed = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }

        val casualSlangWords = setOf(
            "bhai", "bro", "brother", "machan", "machi", "thala", "thalaiva", "mapla",
            "nanba", "nanbaa", "dost", "dosti", "hm", "hmm", "hmmm", "da", "di", "pa",
            "ah", "ahh", "oh", "k", "kk", "okey", "lol", "lmao", "wat", "huh", "y",
            "enna", "enna da", "sollu", "sollunga", "pesu", "pesunga", "dei", "ayyo"
        )

        val isCasualPhrase = trimmed.contains("ena pandra") || trimmed.contains("enna pandra") ||
                trimmed.contains("ena panra") || trimmed.contains("enna panra") ||
                trimmed.contains("saptingala") || trimmed.contains("saaptiya") || trimmed.contains("sapacha")

        val singleSlangGreeting = setOf("bhai", "bro", "brother", "machan", "machi", "thala", "nanba", "nanbaa", "dost")
        if (words.size == 1 && words.first() in singleSlangGreeting) {
            val name = preferredName.trim()
            val greeting = if (name.isNotBlank()) "Yes, $name! " else "Yes! "
            return LocalAiResponse(
                paragraph1 = "${greeting}How can I help you with your placement preparation today? Feel free to ask me anything about Python, SQL, AI, Aptitude, DSA, or Java!",
                paragraph2 = "",
                confidenceScore = 100.0,
                isGreeting = true
            )
        }

        val isPureSlang = words.all { it in casualSlangWords } || (words.size <= 2 && words.any { it in casualSlangWords })
        if (isPureSlang || isCasualPhrase) {
            return buildOutOfScopeResponse()
        }

        return null
    }

    private data class FullFormItem(
        val acronym: String,
        val fullName: String,
        val description: String,
        val subject: String,
        val chapter: String,
        val additionalDetails: String = ""
    )

    private val fullFormCatalog: Map<String, FullFormItem> = mapOf(
        "ai" to FullFormItem("AI", "Artificial Intelligence", "Artificial Intelligence is the simulation of human intelligence by computer systems, enabling machines to learn from experience, reason, and solve complex problems autonomously.", "AI & Modern Tech Concepts", "Introduction to AI"),
        "sql" to FullFormItem("SQL", "Structured Query Language", "Structured Query Language is the standard domain-specific language used for storing, manipulating, querying, and managing relational databases.", "SQL & Database Management", "SQL Fundamentals", "• **Key Query Types:** Master DDL (CREATE, ALTER), DML (INSERT, UPDATE, DELETE), and DQL (SELECT).\n• **Transactions:** Uses TCL commands (COMMIT, ROLLBACK) with ACID guarantees."),
        "dbms" to FullFormItem("DBMS", "Database Management System", "A Database Management System is system software for creating, storing, managing, and retrieving structured data efficiently from databases.", "SQL & Database Management", "Database Fundamentals"),
        "rdbms" to FullFormItem("RDBMS", "Relational Database Management System", "A Relational Database Management System is a database management system based on the relational model, storing data in tables of rows and columns with foreign key relations.", "SQL & Database Management", "Database Fundamentals"),
        "oop" to FullFormItem("OOP", "Object-Oriented Programming", "Object-Oriented Programming is a programming paradigm based on the concept of 'objects' containing data fields and code methods, built on Encapsulation, Abstraction, Inheritance, and Polymorphism.", "Python & Coding Logic", "OOP Concepts"),
        "oops" to FullFormItem("OOPS", "Object-Oriented Programming System", "Object-Oriented Programming System is a programming paradigm structured around reusable objects and classes, providing modularity and real-world domain modeling.", "Python & Coding Logic", "OOP Concepts"),
        "api" to FullFormItem("API", "Application Programming Interface", "An Application Programming Interface is a set of defined rules and protocols that allow different software applications to communicate and exchange data with each other.", "AI & Modern Tech Concepts", "Web & Cloud Architecture"),
        "ram" to FullFormItem("RAM", "Random Access Memory", "Random Access Memory is volatile system memory that provides fast read and write access for programs actively being executed by the CPU.", "Aptitude & Interview Prep", "Computer Fundamentals"),
        "rom" to FullFormItem("ROM", "Read-Only Memory", "Read-Only Memory is non-volatile memory that permanently stores firmware and boot instructions required to start up computing hardware.", "Aptitude & Interview Prep", "Computer Fundamentals"),
        "http" to FullFormItem("HTTP", "Hypertext Transfer Protocol", "Hypertext Transfer Protocol is the foundational application-layer protocol used for transmitting hypermedia documents, such as HTML web pages, across the World Wide Web.", "AI & Modern Tech Concepts", "Computer Networks"),
        "https" to FullFormItem("HTTPS", "Hypertext Transfer Protocol Secure", "Hypertext Transfer Protocol Secure is an extension of HTTP encrypted using Transport Layer Security (TLS/SSL) for secure bidirectional communication over networks.", "AI & Modern Tech Concepts", "Computer Networks"),
        "rag" to FullFormItem("RAG", "Retrieval-Augmented Generation", "Retrieval-Augmented Generation is an AI architecture that enhances Large Language Models by dynamically retrieving relevant facts from an external knowledge base before generating responses.", "AI & Modern Tech Concepts", "Modern AI & LLMs"),
        "llm" to FullFormItem("LLM", "Large Language Model", "A Large Language Model is an advanced deep learning transformer neural network trained on massive datasets to understand, summarize, and generate human-like text and code.", "AI & Modern Tech Concepts", "Modern AI & LLMs", "• **Architecture:** Pre-training on trillions of tokens followed by supervised fine-tuning (SFT).\n• **Integration:** Power modern AI systems using RAG (Retrieval-Augmented Generation) and vector search."),
        "llms" to FullFormItem("LLMs", "Large Language Models", "Large Language Models are deep learning transformer models trained on billions of parameters to comprehend, reason, and generate human-like language across tasks.", "AI & Modern Tech Concepts", "Modern AI & LLMs", "• **Architecture:** Pre-training on trillions of tokens followed by supervised fine-tuning (SFT).\n• **Integration:** Power modern AI systems using RAG (Retrieval-Augmented Generation) and vector search."),
        "cpu" to FullFormItem("CPU", "Central Processing Unit", "The Central Processing Unit is the primary hardware component that interprets, processes, and executes arithmetic, logical, and control instructions within a computer.", "Aptitude & Interview Prep", "Computer Fundamentals"),
        "gpu" to FullFormItem("GPU", "Graphics Processing Unit", "A Graphics Processing Unit is a specialized parallel processor designed to rapidly manipulate memory and accelerate image rendering, 3D graphics, and deep neural network matrix computations.", "AI & Modern Tech Concepts", "AI Hardware"),
        "acid" to FullFormItem("ACID", "Atomicity, Consistency, Isolation, Durability", "ACID is a set of four critical properties that guarantee database transactions are processed reliably, maintaining data integrity even during system failures.", "SQL & Database Management", "Transactions"),
        "ddl" to FullFormItem("DDL", "Data Definition Language", "Data Definition Language comprises SQL commands (such as CREATE, ALTER, DROP, and TRUNCATE) that define and modify the schema structure of database objects.", "SQL & Database Management", "SQL Commands"),
        "dml" to FullFormItem("DML", "Data Manipulation Language", "Data Manipulation Language consists of SQL commands (such as INSERT, UPDATE, and DELETE) used for managing and modifying the data stored within database tables.", "SQL & Database Management", "SQL Commands"),
        "dql" to FullFormItem("DQL", "Data Query Language", "Data Query Language consists of SQL commands (primarily SELECT) used to query, retrieve, and filter data from database tables without modifying them.", "SQL & Database Management", "SQL Commands"),
        "tcl" to FullFormItem("TCL", "Transaction Control Language", "Transaction Control Language consists of SQL commands (such as COMMIT, ROLLBACK, and SAVEPOINT) used to manage transactions and maintain database consistency.", "SQL & Database Management", "Transactions"),
        "dcl" to FullFormItem("DCL", "Data Control Language", "Data Control Language comprises SQL commands (such as GRANT and REVOKE) that control access privileges and security permissions in a database system.", "SQL & Database Management", "Security & Permissions"),
        "dsa" to FullFormItem("DSA", "Data Structures and Algorithms", "Data Structures and Algorithms is the fundamental computer science discipline focusing on organizing data efficiently and designing step-by-step computational procedures to solve problems.", "Python & Coding Logic", "Data Structures"),
        "rest" to FullFormItem("REST", "Representational State Transfer", "Representational State Transfer is an architectural style for networked systems using stateless HTTP operations (GET, POST, PUT, DELETE) to manage resources represented in formats like JSON.", "AI & Modern Tech Concepts", "Web Architecture"),
        "json" to FullFormItem("JSON", "JavaScript Object Notation", "JavaScript Object Notation is a lightweight, human-readable, language-independent data-interchange format structured in key-value pairs and arrays.", "Python & Coding Logic", "Data Formats"),
        "jvm" to FullFormItem("JVM", "Java Virtual Machine", "The Java Virtual Machine is an abstract computing machine that enables a computer to execute compiled Java bytecode, providing platform independence across operating systems.", "Aptitude & Interview Prep", "Java & Runtime"),
        "jdk" to FullFormItem("JDK", "Java Development Kit", "The Java Development Kit is a comprehensive software development environment that includes the compiler (javac), tools, and runtime environment needed to develop Java applications.", "Aptitude & Interview Prep", "Java & Runtime"),
        "jre" to FullFormItem("JRE", "Java Runtime Environment", "The Java Runtime Environment is the software package containing the JVM, core class libraries, and supporting files required to run Java applications.", "Aptitude & Interview Prep", "Java & Runtime"),
        "os" to FullFormItem("OS", "Operating System", "An Operating System is system software that manages computer hardware, memory, process execution, and system resources while providing common services for application programs.", "Aptitude & Interview Prep", "Operating Systems"),
        "lan" to FullFormItem("LAN", "Local Area Network", "A Local Area Network is a computer network that interconnects computers within a limited geographical area, such as a school, laboratory, office building, or home.", "AI & Modern Tech Concepts", "Computer Networks"),
        "wan" to FullFormItem("WAN", "Wide Area Network", "A Wide Area Network is a telecommunications network that extends over a large geographic distance, often connecting multiple smaller networks like LANs across cities or countries.", "AI & Modern Tech Concepts", "Computer Networks"),
        "ip" to FullFormItem("IP", "Internet Protocol", "Internet Protocol is the principal network-layer communications protocol in the Internet protocol suite for relaying datagrams across network boundaries using IP addresses.", "AI & Modern Tech Concepts", "Computer Networks"),
        "tcp" to FullFormItem("TCP", "Transmission Control Protocol", "Transmission Control Protocol is a reliable, connection-oriented transport-layer protocol that ensures complete, sequenced, and error-checked delivery of byte streams between hosts.", "AI & Modern Tech Concepts", "Computer Networks"),
        "udp" to FullFormItem("UDP", "User Datagram Protocol", "User Datagram Protocol is a lightweight, connectionless transport-layer protocol prioritizing low-latency transmission over delivery guarantees, commonly used in streaming and gaming.", "AI & Modern Tech Concepts", "Computer Networks"),
        "dns" to FullFormItem("DNS", "Domain Name System", "The Domain Name System is the hierarchical naming system that translates human-readable domain names (like google.com) into numerical IP addresses needed to locate services.", "AI & Modern Tech Concepts", "Computer Networks"),
        "ml" to FullFormItem("ML", "Machine Learning", "Machine Learning is a subset of artificial intelligence where computer algorithms learn patterns directly from data to make predictions or decisions without explicit programming.", "AI & Modern Tech Concepts", "Machine Learning"),
        "dl" to FullFormItem("DL", "Deep Learning", "Deep Learning is a specialized branch of machine learning based on multi-layered artificial neural networks capable of learning hierarchical feature representations from large-scale data.", "AI & Modern Tech Concepts", "Deep Learning"),
        "nlp" to FullFormItem("NLP", "Natural Language Processing", "Natural Language Processing is a field of artificial intelligence and computational linguistics focused on enabling computers to understand, interpret, and generate human language.", "AI & Modern Tech Concepts", "NLP & Transformers"),
        "html" to FullFormItem("HTML", "HyperText Markup Language", "HyperText Markup Language is the standard markup language used to structure and display web pages and content on the World Wide Web.", "AI & Modern Tech Concepts", "Web Development"),
        "css" to FullFormItem("CSS", "Cascading Style Sheets", "Cascading Style Sheets is a stylesheet language used to describe the presentation, design, visual layouts, colors, and fonts of documents written in HTML.", "AI & Modern Tech Concepts", "Web Development"),
        "url" to FullFormItem("URL", "Uniform Resource Locator", "A Uniform Resource Locator is a specific type of Uniform Resource Identifier (URI) that specifies the address of a unique web resource and the protocol used to access it.", "AI & Modern Tech Concepts", "Web Concepts"),
        "ide" to FullFormItem("IDE", "Integrated Development Environment", "An Integrated Development Environment is a software application providing comprehensive tools (source code editor, build automation, debugger) for software development.", "Python & Coding Logic", "Developer Tools"),
        "sdk" to FullFormItem("SDK", "Software Development Kit", "A Software Development Kit is a collection of software development tools, libraries, documentation, and code samples packaged to facilitate application creation for a specific platform.", "AI & Modern Tech Concepts", "Developer Tools"),
        "gui" to FullFormItem("GUI", "Graphical User Interface", "A Graphical User Interface is a visual user interface allowing users to interact with electronic devices through graphical icons and visual indicators instead of text-based commands.", "Python & Coding Logic", "UI Paradigms"),
        "cli" to FullFormItem("CLI", "Command Line Interface", "A Command Line Interface is a text-based user interface used to view, manage, and execute programs and system tasks by typing sequential command lines.", "Python & Coding Logic", "Developer Tools"),
        "erd" to FullFormItem("ERD", "Entity-Relationship Diagram", "An Entity-Relationship Diagram is a visual data modeling tool showing the entities, attributes, and relationships among data objects within a database system.", "SQL & Database Management", "Database Design")
    )

    private fun checkFullFormIntent(normalized: String): LocalAiResponse? {
        val clean = normalized.lowercase(Locale.ROOT).trim()
        val isAskingFullForm = clean.contains("full form") || clean.contains("fullform") ||
                clean.contains("stands for") || clean.contains("stand for") ||
                (clean.startsWith("what is ") && (clean.endsWith(" stand for") || clean.endsWith(" abbreviation")))

        if (!isAskingFullForm) return null

        val words = clean.split(Regex("[^a-zA-Z0-9]+")).filter { it.isNotBlank() }
        for (word in words) {
            val item = fullFormCatalog[word]
            if (item != null) {
                val p1 = "**${item.acronym} stands for ${item.fullName}.**\n\n${item.description}"
                return LocalAiResponse(
                    paragraph1 = p1,
                    paragraph2 = item.additionalDetails,
                    matchedSubject = item.subject,
                    matchedChapter = item.chapter,
                    matchedTopic = "${item.acronym} Full Form",
                    confidenceScore = 100.0,
                    isGreeting = false
                )
            }
        }
        return null
    }

    private fun extractTableName(rawQuery: String, normalized: String): String {
        val q = "$rawQuery $normalized".lowercase(Locale.ROOT)
        val patterns = listOf(
            Regex("""(?:create|insert\s+into|update|delete\s+from|alter\s+table|drop\s+table|truncate\s+table|table)\s+(?:a\s+|new\s+|the\s+)?([a-zA-Z0-9_]+)\s+table"""),
            Regex("""table\s+(?:called\s+|named\s+)?([a-zA-Z0-9_]+)"""),
            Regex("""create\s+([a-zA-Z0-9_]+)\s+table"""),
            Regex("""for\s+([a-zA-Z0-9_]+)\s+table"""),
            Regex("""(?:into|from)\s+([a-zA-Z0-9_]+)""")
        )

        val stopWords = setOf(
            "new", "a", "an", "the", "in", "on", "for", "table", "tables", "database",
            "databases", "db", "query", "queries", "sql", "my", "create", "delete", "insert",
            "update", "select", "alter", "drop", "truncate", "me", "give", "write", "how",
            "what", "to", "called", "named", "from", "into", "as", "is"
        )

        for (pattern in patterns) {
            val match = pattern.find(q)
            if (match != null && match.groupValues.size > 1) {
                val candidate = match.groupValues[1].trim()
                if (candidate.length >= 3 && candidate !in stopWords) {
                    return candidate
                }
            }
        }
        return "students"
    }

    private fun checkDynamicSqlQueryIntent(rawQuery: String, normalized: String): LocalAiResponse? {
        // Normalize common typos with word boundary checks
        val clean = normalized.lowercase(Locale.ROOT)
            .replace(Regex("\\bcrete\\b"), "create")
            .replace(Regex("\\bwnat\\b"), "want")
            .replace(Regex("\\bdelet\\b"), "delete")
            .replace(Regex("\\btabl\\b"), "table")
            .replace(Regex("\\bquerry\\b"), "query")
            .replace(Regex("\\bquerey\\b"), "query")
            .replace(Regex("\\binser\\b"), "insert")
            .replace(Regex("\\budpate\\b"), "update")
            .replace(Regex("\\bslect\\b"), "select")
            .replace(Regex("\\bselct\\b"), "select")

        // Guard: Do not intercept theoretical vs/comparison questions
        if (clean.contains(" vs ") || clean.startsWith("vs ") || clean.contains("difference between") || clean.contains("compare")) {
            return null
        }

        // 1. "what is query" / "what is a query" / "define query"
        if (clean == "what is query" || clean == "what is a query" || clean == "define query" ||
            clean == "what query" || clean == "what is an sql query" || clean == "query definition") {
            val p1 = "An **SQL Query** is a formal declarative command or instruction sent to a Relational Database Management System (RDBMS) to perform operations on structured data, such as retrieving, inserting, updating, or deleting records."
            val p2 = "* **Core SQL Query Categories:**\n" +
                    "• **DQL (Data Query Language):** `SELECT` statements to query, filter, aggregate, and project table data.\n" +
                    "• **DML (Data Manipulation Language):** `INSERT`, `UPDATE`, `DELETE` to modify row-level records.\n" +
                    "• **DDL (Data Definition Language):** `CREATE`, `ALTER`, `DROP`, `TRUNCATE` to define and modify table schema objects.\n" +
                    "• **TCL & DCL:** `COMMIT`, `ROLLBACK`, `GRANT`, `REVOKE` for transaction durability and access security."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = p2,
                matchedSubject = "SQL & Database Management",
                matchedChapter = "SQL Fundamentals",
                matchedTopic = "SQL Query Fundamentals",
                confidenceScore = 100.0
            )
        }

        // 2. 2nd Highest Salary / Nth Highest Salary
        if (clean.contains("second highest salary") || clean.contains("2nd highest salary") ||
            clean.contains("nth highest salary") || clean.contains("highest salary query") ||
            clean.contains("2nd highest")) {
            val p1 = "Here are the top queries to find the **Second Highest Salary** (Most Frequent Placement Interview Question):\n\n" +
                    "```sql\n" +
                    "-- Method 1: Subquery (ANSI Standard SQL - Supported by all RDBMS)\n" +
                    "SELECT MAX(salary) AS second_highest_salary\n" +
                    "FROM employees\n" +
                    "WHERE salary < (SELECT MAX(salary) FROM employees);\n\n" +
                    "-- Method 2: LIMIT & OFFSET (MySQL, PostgreSQL, SQLite)\n" +
                    "SELECT DISTINCT salary\n" +
                    "FROM employees\n" +
                    "ORDER BY salary DESC\n" +
                    "LIMIT 1 OFFSET 1;\n\n" +
                    "-- Method 3: Window Function (DENSE_RANK)\n" +
                    "SELECT salary FROM (\n" +
                    "    SELECT salary, DENSE_RANK() OVER (ORDER BY salary DESC) as rnk\n" +
                    "    FROM employees\n" +
                    ") WHERE rnk = 2;\n" +
                    "```\n\n" +
                    "* **Interview Key Points:**\n" +
                    "• Method 1 filters out the global maximum salary, then picks the highest remaining value.\n" +
                    "• Method 2 sorts unique salaries in descending order, skips the first highest (`OFFSET 1`), and takes the next (`LIMIT 1`). Use `DISTINCT` to handle ties!\n" +
                    "• Method 3 uses `DENSE_RANK()` to cleanly handle duplicate salaries and scale to the N-th highest salary."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Advanced Queries",
                matchedTopic = "Second Highest Salary Query",
                confidenceScore = 100.0
            )
        }

        // 3. JOINS
        val isJoinQuery = clean.contains("join query") || clean.contains("joins query") ||
                clean.contains("how to join") || clean.contains("query to join") || clean.contains("query for join")
        if (isJoinQuery) {
            val p1 = "Here is the standard SQL query demonstrating table **`JOINS`**:\n\n" +
                    "```sql\n" +
                    "SELECT s.id, s.name, c.course_name\n" +
                    "FROM students s\n" +
                    "INNER JOIN enrollments e ON s.id = e.student_id\n" +
                    "INNER JOIN courses c ON e.course_id = c.id;\n" +
                    "```\n\n" +
                    "* **SQL Joins Summary (Placement Cheat Sheet):**\n" +
                    "• **`INNER JOIN`**: Returns only records that have matching keys in both tables.\n" +
                    "• **`LEFT JOIN`**: Returns all records from the left table and matched records from the right table (NULL if no match).\n" +
                    "• **`RIGHT JOIN`**: Returns all records from the right table and matched records from the left table (NULL if no match).\n" +
                    "• **`FULL JOIN`**: Returns all records when there is a match in either table."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Relational Operations",
                matchedTopic = "SQL Joins",
                confidenceScore = 100.0
            )
        }

        // 4. GROUP BY & HAVING
        if (clean.contains("group by") || clean.contains("having clause") || clean.contains("aggregate query")) {
            val tableName = extractTableName(rawQuery, clean)
            val p1 = "Here is the SQL query using **`GROUP BY`** and **`HAVING`** on **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "SELECT department, COUNT(*) AS student_count, AVG(marks) AS avg_marks\n" +
                    "FROM $tableName\n" +
                    "GROUP BY department\n" +
                    "HAVING AVG(marks) >= 60;\n" +
                    "```\n\n" +
                    "* **Query Breakdown:**\n" +
                    "• **`GROUP BY department`**: Groups individual rows sharing the same department value.\n" +
                    "• **`COUNT(*)` & `AVG(marks)`**: Compute aggregate statistics across each department partition.\n" +
                    "• **`HAVING AVG(marks) >= 60`**: Filters groups *after* aggregation (unlike `WHERE`, which filters individual rows *before* grouping)."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "SQL Fundamentals",
                matchedTopic = "GROUP BY & HAVING",
                confidenceScore = 100.0
            )
        }

        val tableName = extractTableName(rawQuery, clean)

        // 5. CREATE TABLE / NEW TABLE
        val isCreateTable = (clean.contains("create") && clean.contains("table")) ||
                clean.contains("new table") || clean.contains("create student table") ||
                (clean.contains("how to create") && (clean.contains("table") || clean.contains("database"))) ||
                (clean.contains("query for create") || clean.contains("query to create"))
        if (isCreateTable) {
            val p1 = "Here is the standard SQL query to create the **`$tableName`** table:\n\n" +
                    "```sql\n" +
                    "CREATE TABLE $tableName (\n" +
                    "    id INT PRIMARY KEY AUTO_INCREMENT,\n" +
                    "    name VARCHAR(100) NOT NULL,\n" +
                    "    email VARCHAR(100) UNIQUE,\n" +
                    "    marks INT,\n" +
                    "    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP\n" +
                    ");\n" +
                    "```\n\n" +
                    "* **Query Breakdown:**\n" +
                    "• **`id INT PRIMARY KEY AUTO_INCREMENT`**: Unique identifier for each record that auto-increments by 1.\n" +
                    "• **`name VARCHAR(100) NOT NULL`**: Mandatory name attribute supporting up to 100 characters; cannot be NULL.\n" +
                    "• **`email VARCHAR(100) UNIQUE`**: Guarantees no two records can store duplicate email addresses.\n" +
                    "• **`marks INT`**: Integer column to store scores or grades.\n" +
                    "• **`created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP`**: Automatically timestamps record creation."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DDL Commands",
                matchedTopic = "CREATE TABLE Syntax",
                confidenceScore = 100.0
            )
        }

        // 6. ALTER TABLE
        if (clean.contains("alter table") || clean.contains("alter query") ||
            clean.contains("add column") || clean.contains("modify column") || clean.contains("drop column")) {
            val p1 = "Here are the essential **`ALTER TABLE`** queries for **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "-- 1. Add a new column\n" +
                    "ALTER TABLE $tableName ADD COLUMN department VARCHAR(50);\n\n" +
                    "-- 2. Modify an existing column data type\n" +
                    "ALTER TABLE $tableName MODIFY COLUMN marks FLOAT;\n\n" +
                    "-- 3. Drop an unwanted column\n" +
                    "ALTER TABLE $tableName DROP COLUMN marks;\n" +
                    "```\n\n" +
                    "* **Query Breakdown:**\n" +
                    "• **`ADD COLUMN`**: Appends a new column to the existing schema without losing existing row data.\n" +
                    "• **`MODIFY COLUMN`**: Changes the data type or constraint definition of an existing column.\n" +
                    "• **`DROP COLUMN`**: Permanently removes a column and all its stored values."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DDL Commands",
                matchedTopic = "ALTER TABLE Syntax",
                confidenceScore = 100.0
            )
        }

        // 7. DROP TABLE
        if (clean.contains("drop table") || clean.contains("drop query") || clean.contains("how to drop table")) {
            val p1 = "Here is the SQL query to drop the **`$tableName`** table:\n\n" +
                    "```sql\n" +
                    "DROP TABLE IF EXISTS $tableName;\n" +
                    "```\n\n" +
                    "* **Important Placement Note:**\n" +
                    "• `DROP TABLE` is a DDL command that completely deletes the table schema, constraints, indexes, triggers, and all rows permanently. Use `IF EXISTS` to avoid runtime errors if the table does not exist."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DDL Commands",
                matchedTopic = "DROP TABLE Syntax",
                confidenceScore = 100.0
            )
        }

        // 8. TRUNCATE TABLE
        if (clean.contains("truncate table") || clean.contains("truncate query") || clean.contains("how to truncate")) {
            val p1 = "Here is the SQL query to truncate **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "TRUNCATE TABLE $tableName;\n" +
                    "```\n\n" +
                    "* **Important Placement Note:**\n" +
                    "• `TRUNCATE TABLE` is a DDL command that removes all rows instantly and resets the `AUTO_INCREMENT` counter to 1, while keeping the table structure and column definitions intact for future inserts."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DDL Commands",
                matchedTopic = "TRUNCATE TABLE Syntax",
                confidenceScore = 100.0
            )
        }

        // 9. INSERT
        if (clean.contains("insert") || clean.contains("how to insert") || clean.contains("insert query")) {
            val p1 = "Here is the SQL query to insert a new record into **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "INSERT INTO $tableName (name, email, marks)\n" +
                    "VALUES ('Kishore', 'kishore@example.com', 95);\n" +
                    "```\n\n" +
                    "* **Query Breakdown:**\n" +
                    "• Specify the target column names inside parentheses: `(name, email, marks)`.\n" +
                    "• The `VALUES (...)` clause provides corresponding literal data values matching the column data types in exact order."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DML Commands",
                matchedTopic = "INSERT Statement",
                confidenceScore = 100.0
            )
        }

        // 10. UPDATE
        if (clean.contains("update") || clean.contains("how to update") || clean.contains("update query")) {
            val p1 = "Here is the SQL query to update an existing record in **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "UPDATE $tableName\n" +
                    "SET marks = 98\n" +
                    "WHERE id = 1;\n" +
                    "```\n\n" +
                    "⚠️ **CRITICAL WARNING:**\n" +
                    "*Always include the `WHERE` clause in your UPDATE queries! If you omit `WHERE`, SQL will overwrite EVERY single row in the entire table.*"
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DML Commands",
                matchedTopic = "UPDATE Statement",
                confidenceScore = 100.0
            )
        }

        // 11. DELETE
        if (clean.contains("delete") || clean.contains("how to delete") || clean.contains("delete query")) {
            val p1 = "Here is the SQL query to delete a record from **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "DELETE FROM $tableName\n" +
                    "WHERE id = 1;\n" +
                    "```\n\n" +
                    "* **DELETE vs TRUNCATE vs DROP (Important Placement Concept):**\n" +
                    "• **`DELETE`**: DML command. Deletes specific rows identified by `WHERE`. Can be rolled back inside transactions. Slower on large tables.\n" +
                    "• **`TRUNCATE`**: DDL command. Empties all rows instantly and resets the `AUTO_INCREMENT` counter to 1. Cannot be filtered by `WHERE` and cannot be rolled back.\n" +
                    "• **`DROP`**: DDL command. Destroys the table schema, indexes, constraints, and all data permanently from the database."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DML Commands",
                matchedTopic = "DELETE Statement",
                confidenceScore = 100.0
            )
        }

        // 12. SELECT
        if (clean.contains("select query") || clean.contains("retrieve query") ||
            clean.contains("read query") || clean.contains("how to select") || clean.contains("query to select")) {
            val p1 = "Here is the standard SQL query to retrieve records from **`$tableName`**:\n\n" +
                    "```sql\n" +
                    "SELECT id, name, marks\n" +
                    "FROM $tableName\n" +
                    "WHERE marks >= 75\n" +
                    "ORDER BY marks DESC;\n" +
                    "```\n\n" +
                    "* **Query Breakdown:**\n" +
                    "• **`SELECT`**: Specifies the column names to project (`id, name, marks`).\n" +
                    "• **`FROM`**: Identifies the source table (`$tableName`).\n" +
                    "• **`WHERE`**: Filters records meeting the specified criteria (`marks >= 75`).\n" +
                    "• **`ORDER BY ... DESC`**: Sorts the output in descending order by marks."
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = "SQL & Database Management",
                matchedChapter = "DQL Commands",
                matchedTopic = "SELECT Statement",
                confidenceScore = 100.0
            )
        }

        return null
    }

    private fun handleUnclearOrEmpty(query: String): LocalAiResponse {
        val clean = query.trim()
        val words = clean.split(Regex("[^a-zA-Z0-9]+")).filter { it.isNotBlank() }
        if (words.isNotEmpty()) {
            return buildOutOfScopeResponse()
        }

        val name = preferredName.trim()
        val greeting = if (name.isNotBlank()) "Hello $name! " else ""
        val text = "${greeting}I am your SYNAPSE AI placement & study companion. What concept or topic would you like to master today?\n\n" +
                "• **Python & Coding Logic:** Core OOP, dunder methods, generators, decorators, and memory model.\n" +
                "• **SQL & Database Management:** Relational queries, joins, B+ Tree indexing, and ACID transactions.\n" +
                "• **AI & Modern Tech:** LLMs, neural networks, RAG architecture, and vectors.\n" +
                "• **Data Structures & Algorithms:** Arrays, trees, graphs, dynamic programming, and complexity.\n" +
                "• **Aptitude & Interview Prep:** Quantitative speed formulas, logical reasoning, and placement tips.\n\n" +
                "Try asking: *\"Explain Python GIL\"*, *\"What is B-Tree Indexing in SQL?\"*, or *\"Give me 5 placement interview tips\"*!"

        return LocalAiResponse(
            paragraph1 = text,
            paragraph2 = "",
            matchedSubject = "Career & Placement Prep",
            matchedChapter = "Study Guidance",
            matchedTopic = "Topic Explorer",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private data class SubjectOverviewInfo(
        val name: String,
        val whatItIs: String,
        val keyUses: String,
        val advantages: String,
        val challenges: String
    )

    private fun checkSubjectOverviewIntent(lowerQuery: String, normalized: String): LocalAiResponse? {
        if (hasExplicitContextPronoun(lowerQuery) || (contextHistory.isNotEmpty() && isFollowUpQuery(lowerQuery))) {
            return null
        }

        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        val norm = normalized.trim().lowercase(Locale.ROOT)

        val overviewRegex = Regex("^(?:what\\s+about|what\\s+abou|about|tell\\s+me\\s+about|uses\\s+of|use\\s+of|advantages\\s+of|advantage\\s+of|benefits\\s+of|overview\\s+of|explain\\s+about|scope\\s+of|details\\s+of)\\s+([a-zA-Z\\s]+)$")
        val match = overviewRegex.find(clean)

        var candidateSubject = match?.groupValues?.getOrNull(1)?.trim()?.lowercase(Locale.ROOT)

        if (candidateSubject.isNullOrBlank()) {
            val standaloneSubjects = setOf(
                "python", "coding", "programming", "python & coding logic", "coding logic", "python logic",
                "sql", "database", "databases", "dbms", "rdbms", "sql & database management", "database management",
                "ai", "artificial intelligence", "ml", "machine learning", "deep learning", "modern tech", "tech", "llm", "rag", "ai & modern tech concepts",
                "aptitude", "quant", "quantitative aptitude", "logical reasoning", "reasoning", "interview", "interview prep", "puzzles", "placement", "aptitude & interview prep"
            )
            if (norm in standaloneSubjects) {
                candidateSubject = norm
            }
        }

        if (candidateSubject.isNullOrBlank()) return null

        val candWords = candidateSubject.split(Regex("\\s+"))
        if (candWords.any { it in setOf("it", "its", "this", "that", "these", "those", "roots", "solve", "formula") }) {
            return null
        }

        val candClean = candidateSubject.removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()
        val isKnownSub = isKnownSubject(candClean) || isKnownSubject(candidateSubject)

        if (!isKnownSub) {
            // If candidate is a specific topic matching our RAG chunks, defer to RAG
            val bestRagScore = synchronized(chunks) {
                chunks.maxOfOrNull { computeRelevanceScore(lowerQuery, tokenize(lowerQuery), it) } ?: 0.0
            }
            if (bestRagScore >= 4.0) {
                return null
            }
        }

        val info = resolveSubjectOverview(candClean) ?: resolveSubjectOverview(candidateSubject) ?: return null

        val responseText = buildString {
            appendLine("* **What it is:**")
            appendLine(info.whatItIs)
            appendLine()
            appendLine("* **Key Uses & Real-World Work:**")
            appendLine(info.keyUses)
            appendLine()
            appendLine("* **Advantages:**")
            appendLine(info.advantages)
            appendLine()
            appendLine("* **Disadvantages / Challenges:**")
            append(info.challenges)
        }

        recordTurn(
            lowerQuery,
            KnowledgeChunk(
                chunkId = "sub_${info.name.lowercase().replace(" ", "_")}",
                subject = info.name,
                chapter = "Subject Overview",
                topic = info.name,
                definition = info.whatItIs,
                formulaOrCoreRule = info.keyUses,
                workedExample = info.advantages,
                content = responseText
            )
        )

        return LocalAiResponse(
            paragraph1 = responseText,
            paragraph2 = "",
            matchedSubject = info.name,
            matchedChapter = "Overview",
            matchedTopic = info.name,
            confidenceScore = 98.0
        )
    }

    private fun isKnownSubject(candidate: String): Boolean {
        val known = setOf(
            "python", "coding", "programming", "python & coding logic", "coding logic", "python logic",
            "sql", "database", "databases", "dbms", "rdbms", "sql & database management", "database management",
            "ai", "artificial intelligence", "ml", "machine learning", "deep learning", "modern tech", "tech", "llm", "rag", "ai & modern tech concepts",
            "aptitude", "quant", "quantitative aptitude", "logical reasoning", "reasoning", "interview", "interview prep", "puzzles", "placement", "aptitude & interview prep"
        )
        return candidate.trim().lowercase(Locale.ROOT) in known
    }

    private fun resolveSubjectOverview(candidate: String): SubjectOverviewInfo? {
        val key = candidate.trim().lowercase(Locale.ROOT)
        val overviewMap = mapOf(
            "python & coding logic" to SubjectOverviewInfo(
                "Python & Coding Logic",
                "Python & Coding Logic is the foundational software engineering discipline covering memory architecture, core OOP principles, functional paradigms, and algorithmic problem-solving techniques.",
                "Used in backend web development (Django/FastAPI), machine learning model building, data pipeline automation, enterprise scripting, and technical coding rounds for top tech companies.",
                "High developer velocity, readable syntax, massive standard and third-party library ecosystem, versatile applicability from microservices to AI, and high recruitment demand.",
                "Dynamic typing runtime overhead, GIL (Global Interpreter Lock) concurrency limitations, and memory consumption compared to compiled languages like C++ or Rust."
            ),
            "sql & database management" to SubjectOverviewInfo(
                "SQL & Database Management",
                "SQL & Database Management focuses on relational database modeling, relational algebra, ACID transaction safety, B-Tree index optimization, and querying complex structured datasets.",
                "Powering core enterprise data storage, financial transactions, real-time analytics, user authentication backends, and data warehousing for high-concurrency systems.",
                "Strict data integrity and consistency through ACID compliance, standardized declarative query language across all relational engines (PostgreSQL, MySQL), and predictable query execution plans.",
                "Horizontal scaling complexity (sharding/replication lag) compared to NoSQL, rigid schema migrations on multi-terabyte tables, and database deadlocks under extreme contention."
            ),
            "ai & modern tech concepts" to SubjectOverviewInfo(
                "AI & Modern Tech Concepts",
                "AI & Modern Tech Concepts encompasses the architecture and deployment of machine learning models, neural networks, Large Language Models (LLMs), Retrieval-Augmented Generation (RAG), cloud architectures, and cybersecurity.",
                "Generative AI assistants, autonomous robotics, semantic search engines, enterprise cloud infrastructure, threat intelligence, and predictive decision-support systems.",
                "Automates complex human-cognitive tasks, processes unstructured multimodal data at scale, and unlocks unprecedented software capabilities.",
                "High GPU compute and inference latency costs, model hallucination and alignment risks, data privacy regulations, and complex MLOps deployment pipelines.",
            ),
            "aptitude & interview prep" to SubjectOverviewInfo(
                "Aptitude & Interview Prep",
                "Aptitude & Interview Prep trains quantitative problem-solving speed, logical reasoning, data interpretation, pattern recognition, and professional behavioral interview communication.",
                "Clearing first-round campus placement screening tests, competitive tech assessments, managerial case studies, and engineering HR/technical interviews.",
                "Drastically sharpens mental math speed, structured deduction under strict time limits, cognitive clarity, and articulation during high-pressure placement drives.",
                "Strict time constraints per problem (under 60 seconds), trick questions requiring pattern shortcuts, and fatigue during multi-hour recruitment examinations."
            )
        )

        val aliasMap = mapOf(
            "python" to "python & coding logic", "python3" to "python & coding logic", "py" to "python & coding logic",
            "coding" to "python & coding logic", "programming" to "python & coding logic", "logic" to "python & coding logic",
            "sql" to "sql & database management", "database" to "sql & database management", "databases" to "sql & database management",
            "dbms" to "sql & database management", "rdbms" to "sql & database management",
            "ai" to "ai & modern tech concepts", "artificial intelligence" to "ai & modern tech concepts",
            "machine learning" to "ai & modern tech concepts", "ml" to "ai & modern tech concepts",
            "deep learning" to "ai & modern tech concepts", "modern tech" to "ai & modern tech concepts",
            "tech" to "ai & modern tech concepts", "llm" to "ai & modern tech concepts", "rag" to "ai & modern tech concepts",
            "aptitude" to "aptitude & interview prep", "quant" to "aptitude & interview prep",
            "quantitative aptitude" to "aptitude & interview prep", "logical reasoning" to "aptitude & interview prep",
            "reasoning" to "aptitude & interview prep", "interview" to "aptitude & interview prep",
            "interview prep" to "aptitude & interview prep", "placement" to "aptitude & interview prep",
            "placement prep" to "aptitude & interview prep", "puzzles" to "aptitude & interview prep"
        )

        val resolvedKey = aliasMap[key] ?: key
        if (overviewMap.containsKey(resolvedKey)) {
            return overviewMap[resolvedKey]
        }

        val queryWords = key.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (queryWords.size == 1) {
            for ((k, v) in overviewMap) {
                if (key == k || k.contains(key)) {
                    return v
                }
            }
        }

        val formattedName = candidate.split(" ").filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

        return SubjectOverviewInfo(
            name = formattedName,
            whatItIs = "$formattedName is an academic discipline focused on exploring the foundational principles, analytical methodologies, and structured theories that govern its field of study.",
            keyUses = "Practitioners and scholars apply $formattedName across modern research, industrial problem-solving, high-level analysis, technology integration, and empirical investigation.",
            advantages = "Develops rigorous critical reasoning, analytical problem-solving skills, and deep subject-matter expertise with diverse professional applications.",
            challenges = "Requires substantial dedication, mastery of prerequisite theory, and sustained problem-solving practice to navigate complex abstract concepts."
        )
    }

    private fun checkDirectQuestionIntent(
        rawQuery: String,
        lowerQuery: String,
        normalized: String
    ): LocalAiResponse? {
        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9+\\-=><\\s]"), " ").trim()
        val norm = normalized.trim().lowercase(Locale.ROOT)

        // 1. Python Snake / Naming Origin
        val isSnakeQuestion = (clean.contains("python") && (clean.contains("snake") || clean.contains("reptile") || clean.contains("animal") || clean.contains("means snake"))) ||
                Regex("(?:is\\s+)?python\\s+(?:means?|named\\s+after|a|the)?\\s*snake").containsMatchIn(clean) ||
                Regex("why\\s+(?:is\\s+it\\s+called|named)\\s+python").containsMatchIn(clean) ||
                clean == "python means snake" || clean == "why python" || clean.contains("python name origin")

        if (isSnakeQuestion) {
            val p1 = "* **No, Python is not named after the snake!**\n\nIn computer science, **Python** is a popular high-level programming language—not the reptile. Guido van Rossum created it in 1991 and named it after the famous BBC comedy series **'Monty Python\\'s Flying Circus'**, because he wanted a short, unique, and slightly mysterious name."
            val p2 = "* **Core Placement Concept:**\nPython is an interpreted, dynamically typed language emphasizing code readability and developer velocity.\n\n* **Key Placement Topics to Explore:**\n1. **Memory Model & Mutability** (`id()`, object references, mutable vs immutable)\n2. **List vs Tuple** (memory layout & performance)\n3. **Global Interpreter Lock (GIL)** (threading vs multiprocessing)\n4. **Generators & Iterators** (lazy evaluation with `yield`)"
            val sub = "Python & Coding Logic"
            val ch = "Python Fundamentals"
            val top = "Python Language Origin & Overview"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 2. Creator of Python
        val isPythonCreator = (clean.contains("who") && (clean.contains("created") || clean.contains("found") || clean.contains("invented") || clean.contains("made") || clean.contains("developed") || clean.contains("designed") || clean.contains("father")) && clean.contains("python")) ||
                clean.contains("father of python") || clean.contains("who found python") || clean == "who created python" || clean == "who invented python"
        if (isPythonCreator) {
            val p1 = "Python was created by **Guido van Rossum** in 1989 and first released in **1991**. He designed it with a focus on clean, readable syntax and developer productivity."
            val sub = "Python & Coding Logic"
            val top = "Python History & Guido van Rossum"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = "Python Fundamentals", topic = top, content = p1))
            return LocalAiResponse(p1, "", matchedSubject = sub, matchedChapter = null, matchedTopic = top, confidenceScore = 100.0)
        }

        // 3. Creator of SQL
        val isSqlCreator = (clean.contains("who") && (clean.contains("created") || clean.contains("invented") || clean.contains("made") || clean.contains("developed") || clean.contains("designed") || clean.contains("father")) && clean.contains("sql")) ||
                clean.contains("father of sql") || clean == "who created sql" || clean == "who invented sql"
        if (isSqlCreator) {
            val p1 = "* **Creators of SQL:**\n**Donald D. Chamberlin** and **Raymond F. Boyce** developed SQL at IBM's San Jose Research Laboratory in the **early 1970s**. It was originally named **SEQUEL** (*Structured English QUEry Language*) designed to manipulate and retrieve data stored in IBM's original System R relational database."
            val p2 = "* **Placement Importance:**\nStandardized by ANSI in 1986 and ISO in 1987, SQL remains the universal standard declarative language across all major RDBMS engines (PostgreSQL, MySQL, Oracle, Microsoft SQL Server)."
            val sub = "SQL & Database Management"
            val ch = "SQL Fundamentals"
            val top = "SQL History & IBM Origins"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 4. Full Form of SQL
        val isSqlFullForm = (clean.contains("sql") && (clean.contains("full form") || clean.contains("stand for") || clean.contains("meaning of sql") || clean.contains("what does sql stand for") || clean.contains("abbreviation"))) ||
                clean == "sql full form" || clean == "full form of sql"
        if (isSqlFullForm) {
            val p1 = "* **Full Form of SQL:**\n**Structured Query Language** (pronounced either as individual letters *S-Q-L* or as *Sequel*).\n\nOriginally named **SEQUEL** (*Structured English QUEry Language*) at IBM, the name was shortened to **SQL** due to trademark issues."
            val p2 = "* **Core Command Subsets:**\n• **DDL** (Data Definition): `CREATE`, `ALTER`, `DROP`, `TRUNCATE`\n• **DML** (Data Manipulation): `SELECT`, `INSERT`, `UPDATE`, `DELETE`\n• **DCL** (Data Control): `GRANT`, `REVOKE`\n• **TCL** (Transaction Control): `COMMIT`, `ROLLBACK`, `SAVEPOINT`"
            val sub = "SQL & Database Management"
            val ch = "SQL Fundamentals"
            val top = "SQL Full Form & Command Categories"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 5. Full Form of LLM
        val isLlmFullForm = (clean.contains("llm") && (clean.contains("full form") || clean.contains("stand for") || clean.contains("meaning of llm") || clean.contains("abbreviation"))) ||
                clean == "llm full form" || clean == "full form of llm" || clean == "what does llm stand for"
        if (isLlmFullForm) {
            val p1 = "* **Full Form of LLM:**\n**Large Language Model**.\n\nLLMs are foundational deep learning systems trained on hundreds of billions of text and code tokens using Transformer neural networks (multi-head self-attention mechanisms) to understand, generate, and reason across natural language."
            val p2 = "* **Core Production Workflow:**\n• **Pre-training:** Self-supervised next-token prediction across trillions of tokens.\n• **Fine-Tuning (SFT):** Instruction tuning on curated prompt-response datasets.\n• **Alignment (RLHF / DPO):** Optimizing model safety and adherence to human preferences.\n• **RAG (Retrieval-Augmented Generation):** Connecting LLMs to dynamic external vector databases."
            val sub = "AI & Modern Tech Concepts"
            val ch = "Generative AI & LLMs"
            val top = "LLM (Large Language Model) Overview"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 6. Universal "What is <Language / CS Concept>" -> Crisp Definition + Small Example ONLY
        checkUniversalWhatIsOverview(rawQuery, lowerQuery, norm)?.let { return it }

        // 8. What is AI / Artificial Intelligence
        val isWhatIsAi = norm in setOf("what is ai", "what is artificial intelligence", "explain ai", "tell me about ai", "define ai", "what is ai in computer science")
        if (isWhatIsAi) {
            val p1 = "* **What is Artificial Intelligence (AI)?**\n**Artificial Intelligence** is the branch of computer science dedicated to building computational systems capable of performing tasks that historically required human intelligence—such as pattern recognition, visual perception, natural language understanding, and complex decision-making."
            val p2 = "* **The AI Hierarchy (Placement Framework):**\n• **Artificial Intelligence (AI):** The overarching field of intelligent machines and algorithms.\n• **Machine Learning (ML):** A subset of AI where systems learn statistical patterns from data.\n• **Deep Learning (DL):** A subset of ML utilizing multi-layered artificial neural networks.\n• **Generative AI & LLMs:** Modern deep models synthesizing new text, code, or images."
            val sub = "AI & Modern Tech Concepts"
            val ch = "Artificial Intelligence Fundamentals"
            val top = "AI Hierarchy & Overview"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 9. What is LLM
        val isWhatIsLlm = norm in setOf("what is llm", "what is a large language model", "what is large language model", "explain llm", "tell me about llm")
        if (isWhatIsLlm) {
            val p1 = "* **What is a Large Language Model (LLM)?**\nA **Large Language Model** is an advanced artificial intelligence system built upon deep neural network architectures—specifically the **Transformer** self-attention mechanism—and trained on hundreds of billions of words.\n\nLLMs excel at natural language understanding, text synthesis, contextual reasoning, code generation, and conversational problem-solving."
            val p2 = "* **Key LLM Placement Concepts:**\n• **Self-Attention Mechanism:** Computes contextual relevance between every pair of tokens in a sequence (Q, K, V).\n• **Context Window:** The token buffer length the model can process simultaneously (e.g. 8k to 1M tokens).\n• **Hallucination Mitigation:** Using **RAG** (Retrieval-Augmented Generation) to ground generation with verified database records."
            val sub = "AI & Modern Tech Concepts"
            val ch = "Generative AI & LLMs"
            val top = "LLM (Large Language Model) Concepts"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 10. What is Database / DBMS / RDBMS
        val isWhatIsDbms = norm in setOf("what is database", "what is dbms", "what is rdbms", "difference between dbms and rdbms", "what is a database", "what is a dbms", "what is a rdbms") ||
                clean == "what is database" || clean == "what is dbms" || clean == "what is rdbms"
        if (isWhatIsDbms) {
            val p1 = "* **Database, DBMS, and RDBMS Definitions:**\n\n• **Database:** An organized, persistent electronic collection of structured information or data.\n• **DBMS (Database Management System):** Software that interacts with end users, applications, and the database itself to capture, query, and manage data (e.g., file systems, XML databases).\n• **RDBMS (Relational DBMS):** An advanced DBMS based on Edgar Codd's relational model where data is structured into tables (relations) with rows (tuples) and columns (attributes), enforcing integrity constraints and ACID transactions (e.g., PostgreSQL, MySQL, Oracle)."
            val p2 = "* **Core Placement Pillars of RDBMS:**\n• **Primary Key & Foreign Key:** Enforce entity and referential integrity across related tables.\n• **ACID Compliance:** Ensures enterprise transactions remain atomic, consistent, isolated, and durable.\n• **Indexing (B-Tree):** Reduces query search time from O(N) full table scan to O(log N) index seek."
            val sub = "SQL & Database Management"
            val ch = "Database Concepts"
            val top = "Database & RDBMS Fundamentals"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11. "VS" / Comparison Questions
        val isComparison = clean.contains("vs") || clean.contains("versus") || clean.contains("difference between") || clean.contains("compare") || clean.contains("and")

        // 11a. List vs Tuple
        if (clean.contains("list") && clean.contains("tuple") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **List vs. Tuple Comparison (Python):**\n\n• **Mutability:** Lists are **mutable** (elements can be added, removed, or modified in place); Tuples are **immutable** (once instantiated, elements cannot be modified).\n• **Syntax:** Lists use square brackets `[1, 2, 3]`; Tuples use parentheses `(1, 2, 3)`.\n• **Memory & Speed:** Tuples allocate a single fixed memory block and are faster to construct and iterate over; Lists allocate extra capacity to support dynamic amortized O(1) append operations.\n• **Dictionary Keys:** Tuples can serve as dictionary keys or set elements (if all elements are hashable); Lists can **never** be dictionary keys because mutable types are unhashable."
            val p2 = "* **Placement Interview Tip:**\nUse a tuple for fixed records or heterogeneous data (e.g. `(latitude, longitude)` or database rows). Use a list for collections of homogeneous items that grow or shrink dynamically."
            val sub = "Python & Coding Logic"
            val ch = "Python Data Structures"
            val top = "List vs Tuple"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11b. SQL vs NoSQL
        if (clean.contains("sql") && clean.contains("nosql")) {
            val p1 = "* **SQL vs. NoSQL Comparison:**\n\n• **Data Model:** SQL databases are **relational** (predefined schemas, tables, rows, columns); NoSQL databases are **non-relational** (Document, Key-Value, Wide-Column, or Graph stores with dynamic JSON-like schemas).\n• **Transactions:** SQL guarantees strict **ACID** properties; NoSQL embraces **BASE** properties (Basically Available, Soft-state, Eventual consistency).\n• **Scaling:** SQL scales primarily **vertically** (increasing CPU, RAM, SSD on a server); NoSQL scales **horizontally** (sharding and distributing data partitions across commodity nodes).\n• **Examples:** SQL: PostgreSQL, MySQL, Oracle; NoSQL: MongoDB, Redis, Apache Cassandra, DynamoDB."
            val p2 = "* **Placement System Design Tip:**\nChoose SQL for relational integrity, financial transactions, and complex analytical JOINs. Choose NoSQL for high-throughput write-heavy logs, caching, rapidly evolving schemas, or massive horizontal scale."
            val sub = "SQL & Database Management"
            val ch = "Database Architecture"
            val top = "SQL vs NoSQL"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11c. DELETE vs TRUNCATE
        if (clean.contains("delete") && clean.contains("truncate")) {
            val p1 = "* **DELETE vs. TRUNCATE Comparison (SQL):**\n\n• **Command Type:** `DELETE` is a **DML** (Data Manipulation Language) command; `TRUNCATE` is a **DDL** (Data Definition Language) command.\n• **WHERE Clause:** `DELETE` supports a `WHERE` clause to filter specific rows; `TRUNCATE` removes **all rows** unconditionally.\n• **Transaction Logging & Speed:** `DELETE` scans and logs each deleted row individually in the transaction log (slow for large tables); `TRUNCATE` deallocates data pages directly and logs only page deallocations (extremely fast).\n• **Rollback:** `DELETE` operations can be rolled back in an active transaction; `TRUNCATE` commits immediately in some engines (though PostgreSQL and SQL Server support rolling back TRUNCATE within an uncommitted transaction).\n• **Identity Counter:** `TRUNCATE` resets auto-increment / identity seed values back to initial state; `DELETE` retains the current counter."
            val p2 = "* **Placement Interview Takeaway:**\nNever run `DELETE` without a `WHERE` clause in production. Use `TRUNCATE TABLE` when emptying staging or temporary tables."
            val sub = "SQL & Database Management"
            val ch = "SQL DDL & DML Commands"
            val top = "DELETE vs TRUNCATE"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11d. Primary Key vs Foreign Key
        if (clean.contains("primary key") && clean.contains("foreign key")) {
            val p1 = "* **Primary Key vs. Foreign Key Comparison:**\n\n• **Purpose:** A **Primary Key (PK)** uniquely identifies each row within its own table; a **Foreign Key (FK)** references a Primary Key or Unique Key in another table to establish a relationship.\n• **Uniqueness & Nullability:** Primary Keys must be strictly **UNIQUE and NOT NULL**; Foreign Keys can contain duplicate values and can be `NULL` (unless defined `NOT NULL`).\n• **Quantity:** A table can have only **one** Primary Key (which may be composite); a table can have **multiple** Foreign Keys pointing to different tables.\n• **Clustered Index:** Primary Keys automatically create a clustered index by default; Foreign Keys do not create indexes automatically (they should be indexed manually for JOIN performance)."
            val p2 = "* **Placement Interview Takeaway:**\nForeign Keys enforce **Referential Integrity**. Cascading rules like `ON DELETE CASCADE` or `ON DELETE SET NULL` prevent orphaned child rows when a parent record is deleted."
            val sub = "SQL & Database Management"
            val ch = "Database Constraints & Keys"
            val top = "Primary Key vs Foreign Key"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11e. AI vs ML
        if ((clean.contains("ai") && clean.contains("ml") && (isComparison || clean.contains("difference"))) ||
                (clean.contains("artificial intelligence") && clean.contains("machine learning"))) {
            val p1 = "* **AI vs. Machine Learning (ML) Comparison:**\n\n• **Scope:** **Artificial Intelligence** is the overarching discipline of building intelligent systems capable of human-like decision making; **Machine Learning** is a specific branch/subset of AI.\n• **Methodology:** AI encompasses symbolic AI, expert rule systems, and search trees (A* algorithm); ML focuses on statistical algorithms that learn patterns directly from training data without being explicitly programmed.\n• **Goal:** AI seeks general intelligent behavior; ML seeks accurate predictive models on specific tasks through data optimization."
            val p2 = "* **Placement Takeaway:**\nAll Machine Learning is Artificial Intelligence, but not all Artificial Intelligence is Machine Learning (e.g. minimax chess algorithms are AI without ML)."
            val sub = "AI & Modern Tech Concepts"
            val ch = "Artificial Intelligence Fundamentals"
            val top = "AI vs ML"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11f. Deep Learning vs Machine Learning
        if (clean.contains("deep learning") && clean.contains("machine learning")) {
            val p1 = "* **Deep Learning (DL) vs. Traditional Machine Learning (ML):**\n\n• **Feature Engineering:** Traditional ML requires manual feature extraction (PCA, TF-IDF, domain feature engineering); DL automatically learns hierarchical representations directly from raw data (pixels, text tokens, audio signals).\n• **Architecture:** Traditional ML relies on models like Random Forest, SVM, and XGBoost; DL utilizes multi-layer artificial neural networks (CNNs, RNNs, Transformers).\n• **Hardware & Data Requirements:** Traditional ML works well on small-to-medium tabular datasets on standard CPUs; DL requires massive datasets and GPU/TPU matrix accelerators."
            val p2 = "* **Placement Takeaway:**\nFor structured enterprise tabular data, Gradient Boosted Decision Trees (XGBoost/LightGBM) frequently outperform Deep Learning with lower compute costs and higher explainability."
            val sub = "AI & Modern Tech Concepts"
            val ch = "Neural Networks & Deep Learning"
            val top = "Deep Learning vs Machine Learning"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11g. INNER JOIN vs LEFT JOIN
        if (clean.contains("inner join") && clean.contains("left join")) {
            val p1 = "* **INNER JOIN vs. LEFT JOIN Comparison:**\n\n• **Row Matching:** `INNER JOIN` returns **only rows that have matching values in both tables**; `LEFT JOIN` (or `LEFT OUTER JOIN`) returns **all rows from the left table**, plus matching records from the right table.\n• **Unmatched Left Rows:** In `LEFT JOIN`, if a left row has no match in the right table, all columns from the right table are populated with `NULL`; `INNER JOIN` drops unmatched rows completely.\n• **Result Cardinality:** An `INNER JOIN` row count is ≤ left table row count (assuming unique join keys); a `LEFT JOIN` row count is always ≥ left table row count."
            val p2 = "* **Placement Interview Trick:**\nTo find records in Table A that have no corresponding record in Table B, use a `LEFT JOIN` with a NULL filter:\n```sql\nSELECT a.*\nFROM table_a a\nLEFT JOIN table_b b ON a.id = b.a_id\nWHERE b.a_id IS NULL;\n```"
            val sub = "SQL & Database Management"
            val ch = "SQL Joins & Relational Algebra"
            val top = "SQL Joins (INNER vs LEFT)"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11h. WHERE vs HAVING
        if (clean.contains("where") && clean.contains("having") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **WHERE vs. HAVING Comparison (SQL):**\n\n• **Evaluation Stage:** `WHERE` filters individual rows **before** any aggregation or `GROUP BY` operation; `HAVING` filters aggregated groups **after** `GROUP BY` calculation.\n• **Aggregate Functions:** `WHERE` **cannot** evaluate aggregate functions (`WHERE AVG(salary) > 50000` is illegal); `HAVING` is specifically designed to filter on aggregate functions (`HAVING AVG(salary) > 50000`).\n• **Indexing:** `WHERE` clauses can utilize B-Tree indexes for fast row seeks; `HAVING` filters aggregated intermediate result partitions in memory."
            val p2 = "* **SQL Query Execution Pipeline (Crucial for Interviews):**\n1. `FROM` & `JOIN`\n2. `WHERE` (row filtering)\n3. `GROUP BY` (grouping)\n4. `HAVING` (group filtering)\n5. `SELECT` (projection)\n6. `DISTINCT`\n7. `ORDER BY` (sorting)\n8. `LIMIT` / `OFFSET`"
            val sub = "SQL & Database Management"
            val ch = "SQL Filtering & Grouping"
            val top = "WHERE vs HAVING"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11i. is vs == in Python
        if ((lowerQuery.contains("is") && lowerQuery.contains("==")) || clean == "is vs" || clean.contains("is vs ==")) {
            val p1 = "* **`is` vs. `==` Comparison (Python):**\n\n• **Equality (`==`):** Tests for **value equality** — checks whether two objects have equivalent content by invoking the `__eq__()` method.\n• **Identity (`is`):** Compares **memory identity** — checks whether two variables reference the exact same object in heap memory (`id(a) == id(b)`).\n• **Example:**\n```python\na = [1, 2, 3]\nb = [1, 2, 3]\nprint(a == b)  # True (same values)\nprint(a is b)  # False (different memory addresses)\n```"
            val p2 = "* **Placement Interview Trap (Integer Interning & None):**\n• Always compare singletons with `is`: `if x is None:`, never `if x == None:`.\n• Python pre-allocates and interns small integers between -5 and 256. Therefore `x = 250; y = 250; x is y` evaluates to `True`, but integers outside that range allocate separate heap objects."
            val sub = "Python & Coding Logic"
            val ch = "Python Memory & Internals"
            val top = "Object Identity vs Value Equality (`is` vs `==`)"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11j. Process vs Thread
        if (clean.contains("process") && clean.contains("thread") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **Process vs. Thread Comparison:**\n\n• **Address Space:** A **Process** possesses an independent, isolated virtual memory space; **Threads** within the same process share the same code, data, and heap segments.\n• **Creation & Switching:** Creating and context switching processes involves heavy OS overhead (page table and TLB cache invalidation); Threads are lightweight and switch significantly faster.\n• **Communication:** Processes require Inter-Process Communication (IPC like sockets, pipes, shared memory); Threads communicate directly via shared memory (requiring synchronization primitives like mutexes to prevent race conditions).\n• **Crash Impact:** If one process crashes, other processes remain unaffected; if one thread encounters a fatal exception (like a segmentation fault), the entire parent process can crash."
            val p2 = "* **Placement Takeaway:**\nUse multi-threading for I/O-bound or shared-memory tasks. Use multi-processing for CPU-bound tasks in languages with a Global Interpreter Lock (GIL) or where memory isolation is paramount."
            val sub = "OS & Computer Networks"
            val ch = "Processes vs Threads, Concurrency & Deadlocks"
            val top = "Process vs Thread Comparison"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11k. TCP vs UDP
        if (clean.contains("tcp") && clean.contains("udp") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **TCP vs. UDP Comparison:**\n\n• **Connection & Reliability:** **TCP** is connection-oriented and guarantees reliable, ordered byte-stream delivery via sequence numbers and ACKs; **UDP** is connectionless, unordered, and provides best-effort datagram delivery with zero delivery guarantees.\n• **Handshake:** TCP establishes connections using a 3-way handshake (SYN, SYN-ACK, ACK); UDP sends datagrams immediately without any connection setup.\n• **Header Overhead:** TCP has a minimum 20-byte header; UDP has a lightweight 8-byte header.\n• **Flow & Congestion Control:** TCP implements sliding window flow control and congestion avoidance (Slow Start, Fast Retransmit); UDP has zero congestion or flow control."
            val p2 = "* **Placement Use Cases:**\n• **TCP:** Web browsing (HTTP/HTTPS), file transfer (FTP), secure shell (SSH), email (SMTP).\n• **UDP:** Real-time video/audio streaming, online multiplayer gaming, DNS queries, VoIP."
            val sub = "OS & Computer Networks"
            val ch = "TCP vs UDP, Three-Way Handshake & Flow Control"
            val top = "TCP vs UDP Comparison"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11l. Stack vs Queue
        if (clean.contains("stack") && clean.contains("queue") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **Stack vs. Queue Comparison:**\n\n• **Principle:** **Stack** operates on **LIFO** (Last In, First Out) — the newest element inserted is removed first; **Queue** operates on **FIFO** (First In, First Out) — the oldest element inserted is removed first.\n• **Primary Operations:** Stack uses `push()`, `pop()`, and `peek()`; Queue uses `enqueue()`, `dequeue()`, and `peek()`.\n• **Applications:** Stack is used in function call stacks, recursion, backtracking, undo/redo, and syntax parsing; Queue is used in BFS graph traversal, printer spooling, OS task scheduling, and message brokers."
            val p2 = "* **Complexity Note:**\nBoth Stacks and Queues achieve O(1) constant time complexity for insertions and deletions when backed by dynamic arrays or doubly linked lists."
            val sub = "Data Structures & Algorithms"
            val ch = "Stacks, Queues & Monotonic Stack"
            val top = "Stack vs Queue Comparison"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11m. Array vs Linked List
        if ((clean.contains("array") || clean.contains("arrays")) && clean.contains("linked list") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **Array vs. Linked List Comparison:**\n\n• **Memory Layout:** Arrays store elements in **contiguous** memory blocks; Linked Lists store elements in non-contiguous nodes linked together via memory pointers.\n• **Random Access:** Arrays provide O(1) constant time random access via index `arr[i]`; Linked Lists require O(N) sequential pointer traversal.\n• **Insertion & Deletion:** Inserting or deleting at the beginning of an array is O(N) due to shifting elements; Linked Lists insert or delete at head in O(1) pointer update.\n• **Cache Locality:** Arrays exhibit superior CPU cache locality and spatial prefetching; Linked Lists suffer from cache misses and pointer memory overhead."
            val p2 = "* **Placement Takeaway:**\nChoose arrays for read-heavy or indexed operations. Choose linked lists when dynamic size allocation and frequent head/tail insertion without memory reallocation are required."
            val sub = "Data Structures & Algorithms"
            val ch = "Arrays, Two Pointers & Sliding Window"
            val top = "Array vs Linked List Comparison"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11n. Overloading vs Overriding
        if (clean.contains("overloading") && clean.contains("overriding") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **Method Overloading vs. Method Overriding (Java/OOP):**\n\n• **Binding Time:** **Overloading** is resolved at **compile-time** (Static Binding); **Overriding** is resolved at **runtime** (Dynamic Method Dispatch).\n• **Class Context:** Overloading occurs within the same class; Overriding requires an inheritance relationship between parent and child classes.\n• **Method Signature:** Overloading requires different parameter types or parameter counts (return type alone cannot differentiate); Overriding requires identical method names and identical parameter signatures (return type can be covariant).\n• **Private & Static Methods:** Private and static methods can be overloaded, but **cannot** be overridden (static methods undergo method hiding)."
            val p2 = "* **Placement Takeaway:**\nOverriding enforces runtime polymorphism. In Java, always decorate overridden methods with `@Override` so the compiler catches accidental signature discrepancies."
            val sub = "Java & OOPs Mastery"
            val ch = "OOPs 4 Pillars: Encapsulation, Inheritance, Polymorphism, Abstraction"
            val top = "Method Overloading vs Method Overriding"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11o. StateFlow vs SharedFlow
        if (clean.contains("stateflow") && clean.contains("sharedflow") && (isComparison || clean.contains("difference"))) {
            val p1 = "* **StateFlow vs. SharedFlow Comparison (Kotlin Coroutines):**\n\n• **State vs. Event:** **StateFlow** is a state-holder observable designed to represent persistent UI state (e.g. `UiState.Loading`); **SharedFlow** is an event bus designed for one-shot transient events (e.g. navigation, show snackbar).\n• **Initial Value:** StateFlow requires an initial value upon instantiation; SharedFlow does not require an initial value.\n• **Replay Cache:** StateFlow has a fixed replay cache of 1 (new subscribers immediately receive the latest value); SharedFlow has a configurable replay buffer (defaults to 0).\n• **Conflation:** StateFlow conflates consecutive identical values (will not re-emit if state has not changed); SharedFlow emits every single event regardless of value equality."
            val p2 = "* **Placement Android Architecture Tip:**\nExpose `StateFlow<UiState>` from ViewModels for UI screens, and expose `SharedFlow<UiEvent>` for one-off actions that should not re-trigger when the user rotates their screen."
            val sub = "Android & App Architecture"
            val ch = "Kotlin Coroutines & StateFlow / SharedFlow for Async Work"
            val top = "StateFlow vs SharedFlow Comparison"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12. "How to / Write Code / Example" Questions

        // 12a. Reverse a string in Python
        if (clean.contains("reverse") && (clean.contains("string") || clean.contains("str"))) {
            val p1 = "* **How to Reverse a String in Python:**\n\n**Approach 1: Extended Slicing (Most Pythonic - O(N) Time, O(N) Space):**\n```python\ndef reverse_string(s: str) -> str:\n    return s[::-1]\n\nprint(reverse_string(\"placement\"))  # Output: tnemecalp\n```\n\n**Approach 2: Two-Pointer Technique (Mutable Character Array - O(N) Time, O(1) Auxiliary Space):**\n```python\ndef reverse_two_pointer(s: str) -> str:\n    chars = list(s)\n    left, right = 0, len(chars) - 1\n    while left < right:\n        chars[left], chars[right] = chars[right], chars[left]\n        left += 1\n        right -= 1\n    return \"\".join(chars)\n```"
            val p2 = "* **Placement Interview Tip:**\nBecause Python strings are strictly immutable, slicing `s[::-1]` creates a new string object in memory. If an interviewer asks to reverse a string in-place with O(1) extra memory, convert to a `list` and use two pointers."
            val sub = "Python & Coding Logic"
            val ch = "Python Strings & Algorithms"
            val top = "Reverse a String"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12b. Second highest salary in SQL
        if (clean.contains("second highest salary") || clean.contains("2nd highest salary") || (clean.contains("highest salary") && clean.contains("second"))) {
            val p1 = "* **Find Second Highest Salary in SQL:**\n\n**Approach 1: Correlated Subquery (Universal ANSI SQL):**\n```sql\nSELECT MAX(salary) AS second_highest_salary\nFROM employees\nWHERE salary < (\n    SELECT MAX(salary)\n    FROM employees\n);\n```\n\n**Approach 2: Window Function (`DENSE_RANK` - Handles ties correctly):**\n```sql\nWITH RankedSalaries AS (\n    SELECT salary,\n           DENSE_RANK() OVER (ORDER BY salary DESC) AS rnk\n    FROM employees\n)\nSELECT salary AS second_highest_salary\nFROM RankedSalaries\nWHERE rnk = 2\nLIMIT 1;\n```"
            val p2 = "* **Placement Interview Trap:**\nNever use `ORDER BY salary DESC LIMIT 1 OFFSET 1` without handling duplicates. If multiple employees share the top salary, `LIMIT 1 OFFSET 1` returns the highest salary again. Always use `DENSE_RANK()` or `MAX() < (SELECT MAX())`."
            val sub = "SQL & Database Management"
            val ch = "SQL Interview Queries"
            val top = "Second Highest Salary Query"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12c. Palindrome
        if (clean.contains("palindrome")) {
            val p1 = "* **Check Palindrome (Python):**\n\n```python\ndef is_palindrome(s: str) -> bool:\n    # Filter alphanumeric characters and convert to lowercase\n    clean = [c.lower() for c in s if c.isalnum()]\n    \n    left, right = 0, len(clean) - 1\n    while left < right:\n        if clean[left] != clean[right]:\n            return False\n        left += 1\n        right -= 1\n    return True\n\nprint(is_palindrome(\"A man, a plan, a canal: Panama\"))  # True\nprint(is_palindrome(\"race a car\"))  # False\n```"
            val p2 = "* **Complexity & Edge Cases:**\n• **Time Complexity:** O(N) where N is the length of the string.\n• **Space Complexity:** O(1) auxiliary space if checking characters directly with index pointers and `s[left].isalnum()`.\n• **Edge Cases:** Empty strings and single-character strings are valid palindromes."
            val sub = "Python & Coding Logic"
            val ch = "Two-Pointer Algorithms"
            val top = "Palindrome Verification"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12d. Fibonacci
        if (clean.contains("fibonacci")) {
            val p1 = "* **Fibonacci Series in Python (O(N) Time, O(1) Space):**\n\n```python\ndef fibonacci_sequence(n: int) -> list[int]:\n    if n <= 0:\n        return []\n    if n == 1:\n        return [0]\n    \n    seq = [0, 1]\n    for _ in range(2, n):\n        seq.append(seq[-1] + seq[-2])\n    return seq\n\nprint(fibonacci_sequence(8))  # [0, 1, 1, 2, 3, 5, 8, 13]\n```"
            val p2 = "* **Placement Interview Note:**\nNaive recursion `fib(n-1) + fib(n-2)` takes exponential O(2^N) time due to repeated subproblem calculations. Explain Dynamic Programming (Memoization / Tabulation) to achieve O(N) time, or Matrix Exponentiation for O(log N) time."
            val sub = "Python & Coding Logic"
            val ch = "Algorithmic Problem Solving"
            val top = "Fibonacci Sequence"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12e. Prime Number
        if (clean.contains("prime number") || clean.contains("check prime") || (clean.contains("prime") && (clean.contains("number") || clean.contains("is prime") || clean.contains("check")))) {
            val p1 = "* **Check Prime Number (O(sqrt(N)) Time Complexity):**\n\n```python\ndef is_prime(n: int) -> bool:\n    if n <= 1:\n        return False\n    if n <= 3:\n        return True\n    if n % 2 == 0 or n % 3 == 0:\n        return False\n    \n    # Check factors of 6k +/- 1 up to sqrt(n)\n    i = 5\n    while i * i <= n:\n        if n % i == 0 or n % (i + 2) == 0:\n            return False\n        i += 6\n    return True\n\nprint(is_prime(29))  # True\nprint(is_prime(1))   # False\n```"
            val p2 = "* **Mathematical Proof:**\nEvery composite integer n has at least one prime divisor less than or equal to sqrt(n). If no divisor is found up to floor(sqrt(n)), n is guaranteed to be prime."
            val sub = "Python & Coding Logic"
            val ch = "Mathematical Algorithms"
            val top = "Prime Number Verification"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 12f. Hello World & Basic Coding
        val isHelloWorldOrBasicCoding = clean.contains("hello world") ||
                (clean.contains("basic coding") && clean.contains("python")) || clean == "basic coding" ||
                clean.contains("first python code") || clean.contains("first program") || clean == "hello world python basic coding"
        if (isHelloWorldOrBasicCoding) {
            val p1 = "Here is the basic **Hello World** program in Python:\n\n```python\n# Python Hello World - Basic Coding\nprint(\"Hello, World!\")\n```\n\n`print()` outputs text to the screen. It is the fundamental starting point in Python programming and basic coding."
            val sub = "Python & Coding Logic"
            val top = "Python Hello World"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = "Python Basics", topic = top, content = p1))
            return LocalAiResponse(p1, "", matchedSubject = sub, matchedChapter = null, matchedTopic = top, confidenceScore = 100.0)
        }

        // 12g. Aptitude Short Definition
        val isAptitudeDef = clean.contains("aptitude") && (
                clean.contains("what is") || clean.contains("only what is") || clean.contains("define") ||
                clean.contains("short") || clean.contains("brief") || clean.contains("meaning") || clean == "what is aptitude"
        )
        if (isAptitudeDef) {
            val p1 = "Aptitude is your natural ability to learn, reason logically, and solve quantitative or analytical problems quickly. In placement exams, it tests numerical ability, logical reasoning, and verbal comprehension to evaluate problem-solving speed and accuracy."
            val sub = "Aptitude & Interview Prep"
            val top = "Aptitude"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "direct_${System.currentTimeMillis()}", subject = sub, chapter = "Placement Fundamentals", topic = top, content = p1))
            return LocalAiResponse(p1, "", matchedSubject = sub, matchedChapter = null, matchedTopic = top, confidenceScore = 100.0)
        }

        return null
    }

    private data class OverviewEntry(
        val subject: String,
        val topic: String,
        val definition: String,
        val example: String
    )

    private fun checkUniversalWhatIsOverview(
        rawQuery: String,
        lowerQuery: String,
        norm: String
    ): LocalAiResponse? {
        // Exclude creator trivia ("who created java"), comparisons ("java vs kotlin"), custom print, or multi-topic deep questions
        if (norm.contains("who ") || norm.contains(" vs ") || norm.contains("versus") ||
            norm.contains("difference between") || norm.contains("print ")
        ) {
            return null
        }
        if (Regex("\\b(?:mutability|memory model|gil|pointer|pointers|inner join|left join|normalization|1nf|2nf|3nf|bcnf|overloading|overriding|stateflow|sharedflow)\\b")
                .containsMatchIn(norm)
        ) {
            return null
        }

        val typoFixes = mapOf(
            "pyhon" to "python", "pyhton" to "python", "pythn" to "python", "phyton" to "python", "pthon" to "python", "pytohn" to "python",
            "jvaa" to "java", "jaav" to "java", "kotln" to "kotlin", "kotin" to "kotlin",
            "javascrpt" to "javascript", "typscript" to "typescript",
            "progamming" to "programming", "programing" to "programming", "progam" to "program",
            "languge" to "language", "langauge" to "language", "explian" to "explain",
            "introdution" to "introduction", "recusion" to "recursion", "recurssion" to "recursion", "recusrion" to "recursion"
        )
        val techClean = rawQuery.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9+#/\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .split(" ")
            .joinToString(" ") { typoFixes[it] ?: it }
            .let { s ->
                if (!Regex("^what i\\s+(?:am|do|did|have|had|need|want|can|could|should|will|would|like|think|feel)\\b").containsMatchIn(s)) {
                    s.replace(Regex("^what i\\s+"), "what is ")
                } else s
            }

        if (techClean in setOf("what is anything", "what is something", "anything", "what is it", "tell me anything")) {
            return LocalAiResponse(
                paragraph1 = "Name any topic, programming language, or concept—like Python, SQL Joins, Binary Search, or Cloud Computing—and I'll give you a crisp definition and example!",
                paragraph2 = "",
                matchedSubject = null,
                matchedChapter = null,
                matchedTopic = null,
                confidenceScore = 100.0,
                isGreeting = false
            )
        }

        val wantsNoCode = Regex(
            """\b(?:dont\s+give\s+cod(?:e|ing)|don\s*t\s+give\s+cod(?:e|ing)|do\s+not\s+give\s+cod(?:e|ing)|no\s+cod(?:e|ing)|without\s+cod(?:e|ing)|no\s+example|without\s+example|only\s+definition)\b"""
        ).containsMatchIn(techClean)
        val techStripped = techClean
            .replace(
                Regex("""\b(?:dont\s+give\s+cod(?:e|ing)|don\s*t\s+give\s+cod(?:e|ing)|do\s+not\s+give\s+cod(?:e|ing)|no\s+cod(?:e|ing)|without\s+cod(?:e|ing)|no\s+example|without\s+example|only\s+definition)\b"""),
                " "
            )
            .replace(Regex("\\s+"), " ")
            .trim()

        val introRegex = Regex(
            "^(?:please\\s+|can you tell me\\s+|tell me\\s+)?(?:what\\s+(?:is|are)|define|explain|meaning\\s+of|tell\\s+me\\s+about|overview\\s+of|intro(?:duction)?\\s+(?:to|of))\\s+(?:an?\\s+|the\\s+)?(.+?)(?:\\s+(?:language|programming\\s+language|programming|coding|lang|concept|in\\s+short|shortly|briefly|with\\s+(?:an?\\s+)?example|sample|program|code))*\\s*\\??$"
        )
        val candidate = introRegex.find(techStripped)?.groupValues?.get(1)?.trim()
            ?: techStripped.replace(
                Regex("\\s+(?:language|programming\\s+language|programming|lang|overview|basics|introduction|intro|basic\\s+program|sample\\s+program)$"),
                ""
            ).trim()

        if (candidate.isBlank()) return null

        val aliases = mapOf(
            "java" to "java",
            "python" to "python", "py" to "python",
            "kotlin" to "kotlin", "kt" to "kotlin",
            "c" to "c",
            "c++" to "cpp", "cpp" to "cpp", "c plus plus" to "cpp",
            "c#" to "csharp", "c sharp" to "csharp", "csharp" to "csharp",
            "javascript" to "javascript", "js" to "javascript",
            "typescript" to "typescript", "ts" to "typescript",
            "dart" to "dart", "flutter" to "dart",
            "go" to "go", "golang" to "go",
            "rust" to "rust",
            "swift" to "swift",
            "php" to "php",
            "sql" to "sql", "sql database" to "sql",
            "html" to "html", "html5" to "html",
            "css" to "css", "css3" to "css",
            "html/css" to "html_css", "html css" to "html_css", "html and css" to "html_css",
            "react" to "react", "reactjs" to "react", "react js" to "react",
            "recursion" to "recursion", "recursive function" to "recursion",
            "api" to "api", "rest api" to "api", "restful api" to "api", "apis" to "api",
            "oop" to "oop", "oops" to "oop", "object oriented programming" to "oop",
            "dsa" to "dsa", "data structures" to "dsa", "data structure" to "dsa", "data structures and algorithms" to "dsa",
            "git" to "git",
            "json" to "json",
            "http" to "http", "https" to "http",
            "binary search" to "binary_search",
            "stack" to "stack",
            "queue" to "queue",
            "linked list" to "linked_list",
            "ml" to "machine_learning", "machine learning" to "machine_learning",
            "data" to "data", "raw data" to "data",
            "database" to "database", "databases" to "database",
            "dbms" to "dbms", "rdbms" to "dbms",
            "types of statements" to "types_of_statements", "statement types" to "types_of_statements", "statements" to "types_of_statements",
            "algorithm" to "algorithm", "algorithms" to "algorithm",
            "variable" to "variable", "variables" to "variable",
            "array" to "array", "arrays" to "array",
            "string" to "string", "strings" to "string",
            "function" to "function", "functions" to "function", "method" to "function",
            "loop" to "loop", "loops" to "loop",
            "class" to "class", "classes" to "class",
            "object" to "object", "objects" to "object",
            "cloud" to "cloud", "cloud computing" to "cloud",
            "server" to "server", "web server" to "server",
            "network" to "network", "computer network" to "network", "networking" to "network",
            "operating system" to "operating_system", "operating systems" to "operating_system", "os" to "operating_system",
            "compiler" to "compiler",
            "cs" to "computer_science", "computer science" to "computer_science",
            "quiz" to "quiz"
        )

        val key = aliases[candidate] ?: return null
        val catalog = mapOf(
            "java" to OverviewEntry(
                subject = "Java",
                topic = "What is Java?",
                definition = "**Java** is a high-level, object-oriented programming language built on the *\"Write Once, Run Anywhere\"* principle using the Java Virtual Machine (JVM). It uses strict static typing and automatic garbage collection for dependable backend, Android, and enterprise apps.",
                example = "* **Example:**\n```java\npublic class Main {\n    public static void main(String[] args) {\n        System.out.println(\"Hello, World!\");\n    }\n}\n```"
            ),
            "python" to OverviewEntry(
                subject = "Python",
                topic = "What is Python?",
                definition = "**Python** is a high-level, interpreted programming language designed for clean, readable syntax and fast development. It supports object-oriented and functional styles across AI/ML, web APIs, data analysis, and scripting.",
                example = "* **Example:**\n```python\nname = \"SYNAPSE\"\nprint(\"Hello, World!\")\nprint(f\"Welcome to {name}!\")\n```"
            ),
            "kotlin" to OverviewEntry(
                subject = "Kotlin",
                topic = "What is Kotlin?",
                definition = "**Kotlin** is a modern, statically typed programming language created by JetBrains that runs on the JVM and compiles to native code. It prevents null-pointer crashes with built-in null safety and is Google's preferred language for Android.",
                example = "* **Example:**\n```kotlin\nfun main() {\n    val language = \"Kotlin\"\n    println(\"Hello, \$language!\")\n}\n```"
            ),
            "c" to OverviewEntry(
                subject = "C Programming",
                topic = "What is C Programming?",
                definition = "**C** is a fast, general-purpose procedural programming language developed by Dennis Ritchie in 1972 at Bell Labs. It offers direct memory control via pointers, making it the foundation for OS kernels, compilers, and embedded systems.",
                example = "* **Example:**\n```c\n#include <stdio.h>\n\nint main() {\n    int sum = 5 + 3;\n    printf(\"Hello, C! Sum = %d\\n\", sum);\n    return 0;\n}\n```"
            ),
            "cpp" to OverviewEntry(
                subject = "C++",
                topic = "What is C++?",
                definition = "**C++** is a high-performance compiled extension of C created by Bjarne Stroustrup adding classes, templates, and object-oriented programming. It powers competitive programming, game engines, browsers, and latency-critical systems.",
                example = "* **Example:**\n```cpp\n#include <iostream>\nusing namespace std;\n\nint main() {\n    cout << \"Hello, C++!\" << endl;\n    return 0;\n}\n```"
            ),
            "csharp" to OverviewEntry(
                subject = "C#",
                topic = "What is C#?",
                definition = "**C# (C-Sharp)** is a statically typed, object-oriented language built by Microsoft on the .NET platform. It is widely used for web APIs, Windows desktop apps, cloud services, and Unity game development.",
                example = "* **Example:**\n```csharp\nusing System;\n\nclass Program {\n    static void Main() {\n        Console.WriteLine(\"Hello, C#!\");\n    }\n}\n```"
            ),
            "javascript" to OverviewEntry(
                subject = "JavaScript",
                topic = "What is JavaScript?",
                definition = "**JavaScript** is the dynamic scripting language of the web that makes browser pages interactive. With Node.js, it also runs on backend servers to power REST APIs and real-time apps.",
                example = "* **Example:**\n```javascript\nconst greet = (name) => `Hello, \${name}!`;\nconsole.log(greet(\"JavaScript\"));\n```"
            ),
            "typescript" to OverviewEntry(
                subject = "TypeScript",
                topic = "What is TypeScript?",
                definition = "**TypeScript** is a statically typed superset of JavaScript developed by Microsoft that catches type errors before runtime. It compiles into clean JavaScript for frontend and Node.js applications.",
                example = "* **Example:**\n```typescript\nfunction add(a: number, b: number): number {\n    return a + b;\n}\nconsole.log(add(4, 6));\n```"
            ),
            "dart" to OverviewEntry(
                subject = "Dart",
                topic = "What is Dart?",
                definition = "**Dart** is a client-optimized, type-safe programming language created by Google for responsive UI apps. It powers the **Flutter** framework to compile one codebase natively to Android, iOS, web, and desktop.",
                example = "* **Example:**\n```dart\nvoid main() {\n  final greeting = 'Hello, Dart!';\n  print(greeting);\n}\n```"
            ),
            "go" to OverviewEntry(
                subject = "Go (Golang)",
                topic = "What is Go?",
                definition = "**Go (Golang)** is a fast, compiled programming language created at Google known for clean syntax and lightweight goroutines for concurrency. It is widely used for cloud microservices, Docker, Kubernetes, and backend APIs.",
                example = "* **Example:**\n```go\npackage main\nimport \"fmt\"\n\nfunc main() {\n    fmt.Println(\"Hello, Go!\")\n}\n```"
            ),
            "rust" to OverviewEntry(
                subject = "Rust",
                topic = "What is Rust?",
                definition = "**Rust** is a modern systems programming language delivering C-like performance alongside strict compile-time memory safety. Its ownership model eliminates null-pointer bugs and data races without a garbage collector.",
                example = "* **Example:**\n```rust\nfn main() {\n    let name = \"Rust\";\n    println!(\"Hello, {}!\", name);\n}\n```"
            ),
            "swift" to OverviewEntry(
                subject = "Swift",
                topic = "What is Swift?",
                definition = "**Swift** is Apple's fast, type-safe programming language built for iOS, macOS, and watchOS applications. It combines clean, expressive syntax with optional safety and Automatic Reference Counting (ARC).",
                example = "* **Example:**\n```swift\nlet platform = \"Swift\"\nprint(\"Hello, \\(platform)!\")\n```"
            ),
            "php" to OverviewEntry(
                subject = "PHP",
                topic = "What is PHP?",
                definition = "**PHP** is a server-side scripting language tailored for building dynamic websites, REST APIs, and database-driven backends. It integrates directly with MySQL and powers frameworks like Laravel.",
                example = "* **Example:**\n```php\n<?php\n\$user = \"Student\";\necho \"Hello, \" . \$user . \"!\";\n?>\n```"
            ),
            "sql" to OverviewEntry(
                subject = "SQL",
                topic = "What is SQL?",
                definition = "**Structured Query Language (SQL)** is the standard declarative language used to store, query, and manipulate data in relational databases (RDBMS) like MySQL and PostgreSQL. You specify *what* records you want, and the database engine executes the retrieval plan.",
                example = "* **Example:**\n```sql\nSELECT name, score\nFROM students\nWHERE score >= 80\nORDER BY score DESC;\n```"
            ),
            "html" to OverviewEntry(
                subject = "HTML",
                topic = "What is HTML?",
                definition = "**HTML (HyperText Markup Language)** defines the structural skeleton and semantic content of every web page. It uses tags such as `<header>`, `<h1>`, `<p>`, and `<button>` to organize text, links, and media.",
                example = "* **Example:**\n```html\n<!DOCTYPE html>\n<html>\n  <body>\n    <h1>Hello, Web!</h1>\n    <p>Welcome to HTML.</p>\n  </body>\n</html>\n```"
            ),
            "css" to OverviewEntry(
                subject = "CSS",
                topic = "What is CSS?",
                definition = "**CSS (Cascading Style Sheets)** controls the visual styling, colors, spacing, and responsive layout (Flexbox/Grid) of HTML pages. Keeping styles in CSS separates visual design from page structure.",
                example = "* **Example:**\n```css\n.card {\n  background-color: #13141b;\n  color: #ffffff;\n  padding: 16px;\n  border-radius: 12px;\n}\n```"
            ),
            "html_css" to OverviewEntry(
                subject = "HTML & CSS",
                topic = "What is HTML/CSS?",
                definition = "**HTML** defines the content and structure of a web page, while **CSS** controls its colors, typography, and layout. Together they build the visual frontend of every website.",
                example = "* **Example:**\n```html\n<style>\n  .btn { background: #ff7a00; color: #fff; padding: 8px 16px; border-radius: 8px; }\n</style>\n<button class=\"btn\">Click Me</button>\n```"
            ),
            "react" to OverviewEntry(
                subject = "React",
                topic = "What is React?",
                definition = "**React** is a declarative JavaScript library maintained by Meta for building interactive, component-based user interfaces. It tracks component state and updates changed DOM elements efficiently.",
                example = "* **Example:**\n```jsx\nfunction Welcome({ name }) {\n  return <h1>Hello, {name}!</h1>;\n}\n// Usage: <Welcome name=\"React\" />\n```"
            ),
            "recursion" to OverviewEntry(
                subject = "Algorithms",
                topic = "What is Recursion?",
                definition = "**Recursion** is a problem-solving technique where a function calls itself on a smaller subproblem until reaching a **base case**. It cleanly solves tree traversals, backtracking, and divide-and-conquer problems.",
                example = "* **Example:**\n```python\ndef factorial(n: int) -> int:\n    if n <= 1:\n        return 1  # Base case\n    return n * factorial(n - 1)\n\nprint(factorial(5))  # Output: 120\n```"
            ),
            "api" to OverviewEntry(
                subject = "Software Architecture",
                topic = "What is an API?",
                definition = "**An API (Application Programming Interface)** is a structured contract of endpoints and data formats that lets two software apps exchange data reliably. For example, a mobile app sends an HTTP request to a REST API to retrieve JSON user data.",
                example = "* **Example:**\n```http\nGET /Synapse_backend/auth/get_profile.php?user_id=5 HTTP/1.1\nAccept: application/json\n\n/* Response JSON: */\n{ \"status\": \"success\", \"user\": { \"id\": 5, \"name\": \"Kishore\" } }\n```"
            ),
            "oop" to OverviewEntry(
                subject = "Object-Oriented Programming",
                topic = "What is OOP?",
                definition = "**OOP (Object-Oriented Programming)** structures code using **classes** (blueprints) and **objects** (instances) that bundle state and behavior together. Its core pillars are Encapsulation, Inheritance, Polymorphism, and Abstraction.",
                example = "* **Example:**\n```java\nclass Student {\n    String name;\n    Student(String name) { this.name = name; }\n    void greet() { System.out.println(\"Hi, I'm \" + name); }\n}\n```"
            ),
            "dsa" to OverviewEntry(
                subject = "Data Structures & Algorithms",
                topic = "What is DSA?",
                definition = "**DSA (Data Structures & Algorithms)** focuses on storing data efficiently (arrays, hash maps, trees, graphs) and designing fast step-by-step methods (searching, sorting, dynamic programming) to solve problems within time and memory limits.",
                example = "* **Example:**\n```python\nscores = {\"Alice\": 92, \"Kishore\": 96}\nprint(scores[\"Kishore\"])  # O(1) instant Hash Map lookup\n```"
            ),
            "git" to OverviewEntry(
                subject = "Developer Tools",
                topic = "What is Git?",
                definition = "**Git** is a distributed version control system that tracks source code snapshots over time. It allows developers to work on isolated branches, revert mistakes, and collaborate safely.",
                example = "* **Example:**\n```bash\ngit checkout -b feature/login\ngit add .\ngit commit -m \"Add login validation\"\n```"
            ),
            "json" to OverviewEntry(
                subject = "Data Formats",
                topic = "What is JSON?",
                definition = "**JSON (JavaScript Object Notation)** is a lightweight, human-readable text format for key-value pairs and arrays. It is the standard payload format for REST APIs and mobile backends.",
                example = "* **Example:**\n```json\n{\n  \"id\": 101,\n  \"language\": \"Kotlin\",\n  \"isNullSafe\": true,\n  \"targets\": [\"Android\", \"JVM\"]\n}\n```"
            ),
            "http" to OverviewEntry(
                subject = "Computer Networks",
                topic = "What is HTTP?",
                definition = "**HTTP (Hypertext Transfer Protocol)** is the request-response protocol used by clients and web servers to exchange data. Requests use methods like `GET` or `POST`, and servers reply with status codes (`200 OK`, `404`) and data.",
                example = "* **Example:**\n```http\nPOST /auth/login.php HTTP/1.1\nContent-Type: application/json\n\n{\"email\": \"user@example.com\", \"password\": \"secret\"}\n```"
            ),
            "binary_search" to OverviewEntry(
                subject = "Data Structures & Algorithms",
                topic = "What is Binary Search?",
                definition = "**Binary Search** is an O(log N) search algorithm on a **sorted** list that repeatedly compares the middle element with the target and halves the remaining search interval.",
                example = "* **Example:**\n```python\ndef binary_search(nums, target):\n    l, r = 0, len(nums) - 1\n    while l <= r:\n        mid = (l + r) // 2\n        if nums[mid] == target: return mid\n        if nums[mid] < target: l = mid + 1\n        else: r = mid - 1\n    return -1\n```"
            ),
            "stack" to OverviewEntry(
                subject = "Data Structures & Algorithms",
                topic = "What is a Stack?",
                definition = "**A Stack** is a linear data structure following **LIFO (Last In, First Out)** where items are pushed and popped from the top only. It is used in call stacks, undo/redo, and bracket matching.",
                example = "* **Example:**\n```python\nstack = []\nstack.append(10)\nstack.append(20)\nprint(stack.pop())  # 20 (Last In, First Out)\n```"
            ),
            "queue" to OverviewEntry(
                subject = "Data Structures & Algorithms",
                topic = "What is a Queue?",
                definition = "**A Queue** is a linear data structure following **FIFO (First In, First Out)** where items enter at the rear and exit from the front. It powers OS task scheduling and Breadth-First Search (BFS).",
                example = "* **Example:**\n```python\nfrom collections import deque\nq = deque([\"task1\", \"task2\"])\nq.append(\"task3\")\nprint(q.popleft())  # \"task1\" (First In, First Out)\n```"
            ),
            "linked_list" to OverviewEntry(
                subject = "Data Structures & Algorithms",
                topic = "What is a Linked List?",
                definition = "**A Linked List** is a dynamic collection of nodes where each node holds data and a reference pointer to the next node. Unlike arrays, inserting at the head takes O(1) without contiguous resizing.",
                example = "* **Example:**\n```python\nclass Node:\n    def __init__(self, val, next=None):\n        self.val, self.next = val, next\n\nhead = Node(10, Node(20))\n```"
            ),
            "machine_learning" to OverviewEntry(
                subject = "AI & Machine Learning",
                topic = "What is Machine Learning?",
                definition = "**Machine Learning (ML)** is a branch of AI where models learn statistical patterns from historical data to make predictions or decisions without hard-coded rules.",
                example = "* **Example:**\n```python\n# Learn house size -> price relationship from examples\nsizes = [[1000], [1500], [2000]]\nprices = [50, 75, 100]  # Predicts ~125 for 2500 sq.ft\n```"
            ),
            "data" to OverviewEntry(
                subject = "Data & Computing",
                topic = "What is Data?",
                definition = "**Data** refers to raw facts, values, or information (such as numbers, text, images, or records) collected and stored for processing and analysis.",
                example = "* **Example:**\n```python\nname = \"Kishore\"\nage = 20\nscores = [88, 92, 95]\n```"
            ),
            "database" to OverviewEntry(
                subject = "Databases",
                topic = "What is a Database?",
                definition = "A **Database** is an organized electronic collection of structured data managed by software (like MySQL or PostgreSQL) so apps can store, search, update, and retrieve records reliably.",
                example = "* **Example:**\n```sql\nCREATE TABLE students (id INT PRIMARY KEY, name VARCHAR(50));\nINSERT INTO students VALUES (1, 'Kishore');\nSELECT * FROM students;\n```"
            ),
            "dbms" to OverviewEntry(
                subject = "SQL & Databases",
                topic = "What is DBMS?",
                definition = "**DBMS (Database Management System)** is system software (such as MySQL, PostgreSQL, or Oracle) that sits between users/apps and stored data to create, query, update, and secure databases reliably.",
                example = "* **Example:**\n```sql\nSELECT name, marks FROM students WHERE marks >= 80;\n```"
            ),
            "types_of_statements" to OverviewEntry(
                subject = "Programming & SQL",
                topic = "Types of Statements",
                definition = "**1. Programming Statements:** Declaration (`int x;`), Assignment (`x = 10;`), Conditional (`if/else`, `switch`), Looping (`for`, `while`), and Jump (`return`, `break`).\n\n**2. SQL Statements:** `DDL` (`CREATE`, `ALTER`, `DROP`), `DML` (`SELECT`, `INSERT`, `UPDATE`, `DELETE`), `DCL` (`GRANT`, `REVOKE`), and `TCL` (`COMMIT`, `ROLLBACK`).",
                example = "* **Example:**\n```python\nx = 10            # Assignment statement\nif x > 5:         # Conditional statement\n    print(\"High\")\n```"
            ),
            "algorithm" to OverviewEntry(
                subject = "Algorithms",
                topic = "What is an Algorithm?",
                definition = "An **Algorithm** is a finite, step-by-step sequence of unambiguous instructions used to solve a problem or compute a result efficiently.",
                example = "* **Example:**\n```python\ndef find_max(nums):\n    best = nums[0]\n    for x in nums:\n        if x > best: best = x\n    return best\n```"
            ),
            "variable" to OverviewEntry(
                subject = "Programming Basics",
                topic = "What is a Variable?",
                definition = "A **Variable** is a named container in memory that stores a value—such as a number, text string, or boolean—that a program can read and update during execution.",
                example = "* **Example:**\n```python\nscore = 90\nscore = score + 5  # Updated to 95\nprint(score)\n```"
            ),
            "array" to OverviewEntry(
                subject = "Data Structures",
                topic = "What is an Array?",
                definition = "An **Array** is a collection of elements stored in contiguous memory locations and accessed directly in O(1) time using an integer index starting at `0`.",
                example = "* **Example:**\n```python\nmarks = [75, 88, 92, 96]\nprint(marks[0])   # First element: 75\nprint(marks[-1])  # Last element: 96\n```"
            ),
            "string" to OverviewEntry(
                subject = "Programming Basics",
                topic = "What is a String?",
                definition = "A **String** is an ordered sequence of characters (letters, digits, symbols) enclosed in quotes to represent text in a program.",
                example = "* **Example:**\n```python\ngreeting = \"Hello SYNAPSE\"\nprint(greeting.upper())  # HELLO SYNAPSE\nprint(len(greeting))     # 13\n```"
            ),
            "function" to OverviewEntry(
                subject = "Programming Basics",
                topic = "What is a Function?",
                definition = "A **Function** is a reusable, named block of code that takes inputs (parameters), performs a specific task, and optionally returns a value.",
                example = "* **Example:**\n```python\ndef square(n: int) -> int:\n    return n * n\n\nprint(square(6))  # Output: 36\n```"
            ),
            "loop" to OverviewEntry(
                subject = "Control Flow",
                topic = "What is a Loop?",
                definition = "A **Loop** repeats a block of code multiple times automatically while a condition holds true or across items in a collection (`for` and `while` loops).",
                example = "* **Example:**\n```python\nfor i in range(1, 4):\n    print(\"Step\", i)\n# Prints Step 1, Step 2, Step 3\n```"
            ),
            "class" to OverviewEntry(
                subject = "Object-Oriented Programming",
                topic = "What is a Class?",
                definition = "A **Class** is a reusable blueprint in Object-Oriented Programming that defines the properties (attributes) and behaviors (methods) shared by objects created from it.",
                example = "* **Example:**\n```java\nclass Car {\n    String brand = \"Toyota\";\n    void honk() { System.out.println(\"Beep!\"); }\n}\n```"
            ),
            "object" to OverviewEntry(
                subject = "Object-Oriented Programming",
                topic = "What is an Object?",
                definition = "An **Object** is a concrete runtime instance created from a class, holding its own specific attribute values in memory alongside methods to act on them.",
                example = "* **Example:**\n```java\nCar myCar = new Car();  // Object instance of Car\nmyCar.honk();           // Calls method -> Beep!\n```"
            ),
            "cloud" to OverviewEntry(
                subject = "Cloud Computing",
                topic = "What is Cloud Computing?",
                definition = "**Cloud Computing** delivers computing resources—servers, storage, databases, and AI APIs—on demand over the internet on a pay-as-you-go basis instead of owning physical hardware.",
                example = "* **Example:**\nHosting a web API on AWS EC2 or Google Cloud Run and storing uploaded photos in Amazon S3 instead of managing local hardware."
            ),
            "server" to OverviewEntry(
                subject = "Backend & Networking",
                topic = "What is a Server?",
                definition = "A **Server** is a dedicated computer or program that listens for network requests from client apps (browsers, phones) and sends back web pages, files, or JSON API responses.",
                example = "* **Example:**\nXAMPP's Apache/PHP server receives an HTTP request from an Android app (`login.php`), queries MySQL, and returns JSON."
            ),
            "network" to OverviewEntry(
                subject = "Computer Networks",
                topic = "What is a Computer Network?",
                definition = "A **Computer Network** is a group of interconnected devices (phones, laptops, routers, servers) communicating over wired or wireless links using shared protocols like TCP/IP to exchange data.",
                example = "* **Example:**\nYour mobile phone joins Wi-Fi, resolves a domain name via DNS, and exchanges encrypted HTTPS packets with a backend API."
            ),
            "operating_system" to OverviewEntry(
                subject = "Operating Systems",
                topic = "What is an Operating System?",
                definition = "An **Operating System (OS)** is the core system software (like Linux, Windows, macOS, or Android) that manages hardware resources—CPU scheduling, RAM memory, files, and I/O devices—for apps.",
                example = "* **Example:**\nWhen you study in SYNAPSE while streaming music, the OS schedules CPU threads for both apps safely in isolated memory."
            ),
            "computer_science" to OverviewEntry(
                subject = "Computer Science",
                topic = "What is Computer Science?",
                definition = "**Computer Science (CS)** is the study of computation, algorithms, software design, data structures, databases, operating systems, and computer networks—how computers process information and solve real-world problems.",
                example = "* **Core Areas in SYNAPSE:**\n• **Programming:** Python, C, Java, Kotlin\n• **Problem Solving:** Data Structures & Algorithms (DSA)\n• **Systems & Data:** SQL/DBMS, OS & Computer Networks, AI"
            ),
            "compiler" to OverviewEntry(
                subject = "Programming Systems",
                topic = "What is a Compiler?",
                definition = "A **Compiler** is a translator program that reads source code written in a high-level language (like C, C++, or Rust) and converts the entire program into fast machine-executable binary code before execution.",
                example = "* **Example:**\n```bash\ngcc hello.c -o hello   # Compiles C source into machine executable\n./hello\n```"
            ),
            "quiz" to OverviewEntry(
                subject = "Assessment & Practice",
                topic = "What is a Quiz?",
                definition = "A **Quiz** is a short, focused assessment of multiple-choice or practical questions designed to test your understanding and reinforce memory through active recall.",
                example = "* **Example:**\nIn SYNAPSE, a 10-minute chapter quiz tests key concepts and automatically saves any missed questions to your **Mistake Vault** for quick review."
            )
        )

        val entry = catalog[key] ?: return null
        recordTurn(
            rawQuery,
            KnowledgeChunk(
                chunkId = "overview_${key}_${System.currentTimeMillis()}",
                subject = entry.subject,
                chapter = "",
                topic = entry.topic,
                content = "${entry.definition}\n\n${entry.example}"
            )
        )
        val nextStepPrompt = when {
            entry.subject.equals("Quiz", ignoreCase = true) || entry.subject.equals("Assessment & Practice", ignoreCase = true) -> ""
            key == "computer_science" -> "\n\nWhich area would you like to explore today—Python, DSA, SQL, OS/CN, or AI?"
            wantsNoCode -> "\n\nWould you like to go deeper into ${entry.subject} concepts or take a quick ${entry.subject} quiz?"
            else -> "\n\nWould you like to start from the basics (variables & data types), see another example, or take a quick ${entry.subject} quiz?"
        }
        val bodyExample = if (wantsNoCode) "" else entry.example
        return LocalAiResponse(
            paragraph1 = entry.definition,
            paragraph2 = (bodyExample + nextStepPrompt).trim(),
            matchedSubject = entry.subject,
            matchedChapter = null,
            matchedTopic = entry.topic,
            confidenceScore = 100.0,
            isTopicSuggestion = false
        )
    }

    private fun handleCustomPrintRequest(rawQuery: String, clean: String): LocalAiResponse? {
        val lang = when {
            clean.contains("java") && !clean.contains("javascript") -> "java"
            clean.contains("javascript") || clean.contains("js") -> "javascript"
            clean.contains("c++") || clean.contains("cpp") -> "cpp"
            Regex("\\b(?:in\\s+c|c\\s+program|c\\s+code|c\\s+language)\\b").containsMatchIn(clean) -> "c"
            else -> "python"
        }

        var phrase = ""
        val quotedMatch = Regex("[\"']([^\"']+)[\"']").find(rawQuery)
        if (quotedMatch != null) {
            phrase = quotedMatch.groupValues[1].trim()
        } else {
            var text = rawQuery.replace(Regex("^(?:please\\s+)?(?:how\\s+to\\s+)?(?:can\\s+you\\s+)?(?:write\\s+(?:a\\s+)?(?:simple\\s+)?(?:program|code)\\s+to\\s+)?(?:print|display|output)\\s+", RegexOption.IGNORE_CASE), "").trim()
            text = text.replace(Regex("\\s+(?:program\\s+code\\s+in\\s+[a-zA-Z+#]+|program\\s+in\\s+[a-zA-Z+#]+|code\\s+in\\s+[a-zA-Z+#]+|in\\s+[a-zA-Z+#]+|program\\s+code|program|code)$", RegexOption.IGNORE_CASE), "").trim()
            phrase = text
        }

        if (phrase.isBlank() || phrase.length >= 80 || phrase.equals("something", ignoreCase = true) || phrase.equals("a program", ignoreCase = true)) {
            return null
        }

        val displayPhrase = if (phrase.lowercase(Locale.ROOT) == phrase) {
            phrase.split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        } else {
            phrase
        }

        val p1: String
        val sub: String
        val top: String
        when (lang) {
            "java" -> {
                p1 = "Here is the Java program to print **\"$displayPhrase\"**:\n\n```java\npublic class Main {\n    public static void main(String[] args) {\n        System.out.println(\"$displayPhrase\");\n    }\n}\n```\n\n`System.out.println()` prints the string followed by a newline to standard output."
                sub = "Java & OOPs Fundamentals"
                top = "Java Print Statement"
            }
            "c" -> {
                p1 = "Here is the C program to print **\"$displayPhrase\"**:\n\n```c\n#include <stdio.h>\n\nint main() {\n    printf(\"$displayPhrase\\n\");\n    return 0;\n}\n```\n\n`printf()` from `<stdio.h>` outputs formatted text to the terminal."
                sub = "C Programming"
                top = "C Print Statement"
            }
            "cpp" -> {
                p1 = "Here is the C++ program to print **\"$displayPhrase\"**:\n\n```cpp\n#include <iostream>\nusing namespace std;\n\nint main() {\n    cout << \"$displayPhrase\" << endl;\n    return 0;\n}\n```\n\n`cout <<` streams the text to standard output."
                sub = "C++ Programming"
                top = "C++ Print Statement"
            }
            "javascript" -> {
                p1 = "Here is the JavaScript program to print **\"$displayPhrase\"**:\n\n```javascript\nconsole.log(\"$displayPhrase\");\n```\n\n`console.log()` writes output to the console."
                sub = "JavaScript"
                top = "JavaScript Print Statement"
            }
            else -> {
                p1 = "Here is the Python program to print **\"$displayPhrase\"**:\n\n```python\n# Print \"$displayPhrase\" in Python\nprint(\"$displayPhrase\")\n```\n\nThe `print()` function outputs the specified string directly to the console."
                sub = "Python & Coding Logic"
                top = "Python Print Statement"
            }
        }

        recordTurn(rawQuery, KnowledgeChunk(chunkId = "print_${System.currentTimeMillis()}", subject = sub, chapter = "Basic Programs", topic = top, content = p1))
        return LocalAiResponse(p1, "", matchedSubject = sub, matchedChapter = null, matchedTopic = top, confidenceScore = 100.0)
    }

    private fun checkSubjectBenefitsIntent(rawQuery: String, clean: String): LocalAiResponse? {
        val isBenefitInquiry = clean.contains("what gain") || clean.contains("gain is") || clean.contains("gain in") ||
                clean.contains("benefits of") || clean.contains("benefit of") || clean.contains("importance of") ||
                clean.contains("why study") || clean.contains("why learn") || clean.contains("why should i learn") ||
                clean.contains("why should i study") || clean.contains("advantage of") || clean.contains("advantages of") ||
                clean.contains("use of studying") || clean.contains("purpose of studying")
        if (!isBenefitInquiry) return null

        val p1 = when {
            clean.contains("aptitude") ->
                "Studying **Quantitative & Logical Aptitude** provides 3 decisive placement advantages:\n\n1. **Screening Round Filter:** Over 70% of candidate filtering in top recruitment drives (TCS, Infosys, Cognizant, Wipro, Accenture) occurs in the initial Aptitude exam.\n2. **Mental Calculation & Speed:** Trains rapid numerical calculations, percentage shortcuts, and data interpretation under strict time pressure.\n3. **Structured Deduction:** Sharpens logical deduction, blood relations, and syllogisms critical for real-world analytical and management roles."
            clean.contains("python") ->
                "Studying **Python & Coding Logic** offers 3 major benefits:\n\n1. **Clean & Concise Syntax:** Lets you focus directly on algorithmic logic without fighting verbose boilerplate code.\n2. **Industry Dominance:** The primary language for AI/ML, Data Science, backend APIs, and automation scripts.\n3. **Interview Acceptance:** Universally accepted in campus coding rounds and technical interviews."
            clean.contains("sql") || clean.contains("database") ->
                "Studying **SQL & Database Management** delivers 3 critical advantages:\n\n1. **Universal Backend Requirement:** Relational databases store the data of nearly every enterprise application.\n2. **Core Placement Focus:** Technical rounds consistently test JOINs, GROUP BY, aggregations, and query optimization.\n3. **Data Integrity (ACID):** Teaches you how transactions, indexing, and normalization maintain enterprise-grade reliability."
            clean.contains("dsa") || clean.contains("algorithm") || clean.contains("data structure") ->
                "Mastering **Data Structures & Algorithms (DSA)** provides 3 core benefits:\n\n1. **Benchmark for Product Companies:** FAANG/MAANG and high-package tech firms evaluate candidates primarily on DSA whiteboard problem solving.\n2. **Time & Space Optimization:** Equips you to analyze algorithmic complexity (\$O(1)\$ to \$O(N^2)\$) and write scalable code.\n3. **Structured Problem Solving:** Teaches how to choose the right data structure (HashMaps, Trees, Graphs, Heaps) for real-world engineering bottlenecks."
            clean.contains("ai") || clean.contains("machine learning") || clean.contains("llm") ->
                "Studying **AI & Emerging Technologies** delivers 3 cutting-edge advantages:\n\n1. **Future-Proof Skillset:** Prepares you for modern AI engineering, LLMs, fine-tuning, and RAG architectures.\n2. **Hands-On Application Building:** Learn to build intelligent systems, vector databases, and semantic search agents.\n3. **Competitive Edge:** Differentiates your resume in campus placements with modern full-stack AI skills."
            clean.contains("java") ->
                "Studying **Java & OOP** provides 3 major advantages:\n\n1. **Enterprise Standard:** The foundation of high-throughput banking systems, microservices, and Spring Boot enterprise architectures.\n2. **Strict OOP Mastery:** Solidifies encapsulation, inheritance, polymorphism, and abstraction design patterns.\n3. **Heavy Campus Demand:** Major MNCs frequently test core Java principles and multithreading."
            clean.contains("os") || clean.contains("operating system") || clean.contains("network") || clean.contains("cn") ->
                "Studying **OS & Computer Networks** gives you 3 fundamental benefits:\n\n1. **System Internals:** Understand how CPU scheduling, paging, virtual memory, and process synchronization actually work.\n2. **Network Protocol Proficiency:** Master TCP/IP, DNS, HTTP/HTTPS, and socket communication essential for backend and cloud systems.\n3. **Core CS Foundations:** Placement interviewers test deadlock conditions, threads vs processes, and OSI layers extensively."
            clean.contains("android") || clean.contains("mobile") ->
                "Studying **Android Development** offers 3 direct benefits:\n\n1. **Tangible Product Creation:** Build, test, and deploy interactive apps directly onto Android devices.\n2. **Modern Architecture:** Master Kotlin, Jetpack Compose, Coroutines, and MVVM patterns used throughout mobile engineering.\n3. **Compelling Portfolio:** Demonstrating working mobile apps with clean UI/UX makes your placement profile stand out."
            else ->
                "Mastering these subjects builds the problem-solving depth and technical accuracy required to clear preliminary campus screening rounds and excel in technical interviews!"
        }
        recordTurn(rawQuery, KnowledgeChunk(chunkId = "benefit_${System.currentTimeMillis()}", subject = "Placement Prep", chapter = "Subject Value", topic = "Why Study", content = p1))
        return LocalAiResponse(p1, "", matchedSubject = "Placement Guidance", matchedChapter = null, matchedTopic = "Subject Value & Advantages", confidenceScore = 98.0)
    }

    private fun checkPracticeQuestionsIntent(
        rawQuery: String,
        lowerQuery: String,
        normalized: String
    ): LocalAiResponse? {
        val hasQuestionKeyword = Regex("""\b(?:question|questions|interview|viva|practice|mcq|mcqs)\b""")
            .containsMatchIn(normalized)
        if (!hasQuestionKeyword) return null

        // Preserve context follow-ups ("interview questions on this") and definitional framework questions ("what is the star behavioral interview framework")
        if (Regex("""\b(?:on\s+this|about\s+this|on\s+it|about\s+it)\b""").containsMatchIn(normalized)) return null
        if (Regex("""^(?:what\s+is|explain|define)\b""").containsMatchIn(normalized) &&
            !Regex("""\b(?:questions|viva|mcq|mcqs)\b""").containsMatchIn(normalized)
        ) {
            return null
        }

        val banks: Map<String, Pair<String, List<Pair<String, String>>>> = mapOf(
            "python" to ("Python" to listOf(
                "What is the difference between a `list` and a `tuple`?" to "`list` is mutable (`[]`) and dynamically resized, while `tuple` is immutable (`()`), faster, and can be used as a dictionary key.",
                "How do `is` and `==` differ in Python?" to "`==` compares values (equality), whereas `is` checks whether two variables point to the exact same object in memory.",
                "What is the Global Interpreter Lock (GIL)?" to "The GIL is a mutex in CPython that allows only one thread to execute Python bytecode at a time; use `multiprocessing` for CPU-bound parallelism.",
                "What are `*args` and `**kwargs`?" to "`*args` collects extra positional arguments as a tuple, and `**kwargs` collects extra keyword arguments as a dictionary.",
                "What is a Python decorator?" to "A decorator is a higher-order function that wraps another function to add behavior (like logging or auth) without modifying its source code.",
                "How do generators (`yield`) save memory?" to "Generators compute and yield one item at a time lazily instead of storing the entire sequence in memory like a list.",
                "What is the difference between shallow copy and deep copy?" to "`copy.copy()` duplicates only the outer container (sharing nested objects), while `copy.deepcopy()` recursively clones all nested objects.",
                "How does a Python dictionary achieve `O(1)` average lookup?" to "Dictionaries use hash tables that map keys via `hash(key)` directly to bucket indices.",
                "What is list comprehension and when should you use it?" to "List comprehension (`[x*x for x in nums if x > 0]`) builds lists concisely and faster than manual `for` + `append()` loops.",
                "What is the purpose of `try / except / finally`?" to "`try` runs risky code, `except` handles specific errors cleanly, and `finally` always runs for cleanup (like closing files)."
            )),
            "java" to ("Java" to listOf(
                "What is the difference between JDK, JRE, and JVM?" to "JVM executes bytecode, JRE = JVM + runtime libraries, and JDK = JRE + compiler (`javac`) and developer tools.",
                "Why are `String` objects immutable in Java?" to "Immutability makes the String Pool safe, guarantees thread-safety, and prevents hashcode changes when used as `HashMap` keys.",
                "How does `==` differ from `.equals()` in Java?" to "`==` compares object references (memory addresses), while `.equals()` compares logical content (when overridden).",
                "How does `HashMap` work internally?" to "It stores key-value `Node` buckets using `hashCode()`, and resolves collisions with linked lists or balanced red-black trees (Java 8+).",
                "What is the difference between an `abstract class` and an `interface`?" to "An abstract class can hold state and constructors (single inheritance), while an interface defines a contract supporting multiple implementation.",
                "Compare `ArrayList` and `LinkedList`." to "`ArrayList` offers `O(1)` random access via a backing array; `LinkedList` offers `O(1)` insertion/deletion at known nodes but `O(n)` indexing.",
                "What is the difference between `final`, `finally`, and `finalize`?" to "`final` restricts inheritance/modification, `finally` always executes after `try/catch`, and `finalize()` was the legacy pre-GC hook.",
                "How do you create a thread in Java, and which way is preferred?" to "Extend `Thread` or implement `Runnable`/`Callable`; implementing `Runnable` is preferred because Java supports single class inheritance.",
                "What does the `static` keyword mean in Java?" to "`static` members belong to the class itself rather than any instance, so they are shared across all objects.",
                "What is the difference between checked and unchecked exceptions?" to "Checked exceptions (`IOException`) must be handled or declared at compile time; unchecked exceptions (`NullPointerException`) occur at runtime."
            )),
            "c_cpp" to ("C / C++" to listOf(
                "What is a pointer and how does `&` differ from `*`?" to "A pointer stores a memory address; `&` gets a variable's address, and `*` dereferences the value at that address.",
                "What is the difference between `malloc()` and `calloc()`?" to "`malloc(bytes)` allocates uninitialized memory, whereas `calloc(n, size)` allocates zero-initialized memory.",
                "How does a `struct` differ from a `union` in C?" to "In a `struct`, every member gets separate memory; in a `union`, all members share the same memory location (size = largest member).",
                "What is the difference between call by value and call by reference?" to "Call by value passes a copy (original unchanged); call by reference/pointer passes the address so changes affect the original.",
                "What is a dangling pointer?" to "A pointer still referencing memory that has already been freed (`free()`/`delete`); set it to `NULL`/`nullptr` after freeing.",
                "What does `static` do inside a C function?" to "A `static` local variable retains its value across multiple function calls and lives for the entire program lifetime.",
                "Compare Stack vs Heap memory." to "Stack is fast, fixed-size, and auto-managed for local variables; Heap is larger, manually managed (`malloc`/`new`), and slower.",
                "What is the difference between `#define` and `const`?" to "`#define` is a preprocessor text substitution without type checking; `const` is a typed, scoped variable enforced by the compiler.",
                "What is a `virtual` function in C++?" to "A `virtual` function enables runtime polymorphism (dynamic dispatch) via a vtable so derived overrides are called through base pointers.",
                "What causes a segmentation fault?" to "Accessing invalid or unowned memory—such as dereferencing a `NULL` pointer, out-of-bounds array access, or stack overflow."
            )),
            "sql" to ("SQL & DBMS" to listOf(
                "What is the difference between `WHERE` and `HAVING`?" to "`WHERE` filters individual rows before grouping, whereas `HAVING` filters grouped results after `GROUP BY`.",
                "Compare `INNER JOIN` and `LEFT JOIN`." to "`INNER JOIN` returns only matching rows from both tables; `LEFT JOIN` keeps all left-table rows with `NULL`s when no right match exists.",
                "What is the difference between `DELETE`, `TRUNCATE`, and `DROP`?" to "`DELETE` removes selected rows (logged/rollbackable), `TRUNCATE` removes all rows fast, and `DROP` deletes the entire table schema.",
                "What are the ACID properties in DBMS?" to "**Atomicity** (all or nothing), **Consistency** (valid state), **Isolation** (concurrent safety), and **Durability** (persisted after commit).",
                "Primary Key vs Unique Key?" to "A table has only one Primary Key (cannot be `NULL`), while it can have multiple Unique Keys (which may allow `NULL`).",
                "What is database Normalization (1NF, 2NF, 3NF)?" to "Organizing tables to reduce redundancy: 1NF (atomic values), 2NF (no partial dependencies), 3NF (no transitive dependencies).",
                "What is the difference between `UNION` and `UNION ALL`?" to "`UNION` removes duplicate rows (slower due to sorting), while `UNION ALL` keeps all rows including duplicates.",
                "How does an Index speed up SQL queries?" to "An index (usually a B-Tree) avoids full-table scans by jumping directly to row locations, trading extra write/storage cost for fast reads.",
                "What is a Foreign Key?" to "A column referencing a Primary/Unique key in another table to enforce referential integrity.",
                "What is the difference between a Subquery and a CTE (`WITH`)?" to "A CTE defines a named temporary result set using `WITH`, improving readability and enabling recursive queries over nested subqueries."
            )),
            "ai_ml" to ("AI & Machine Learning" to listOf(
                "Supervised vs Unsupervised Learning?" to "Supervised learns from labeled input-output pairs (classification/regression); Unsupervised discovers hidden patterns in unlabeled data (clustering/PCA).",
                "What is Overfitting and how do you prevent it?" to "Overfitting happens when a model memorizes training noise and fails on new data; prevent it with regularization, dropout, more data, or cross-validation.",
                "Explain the Bias-Variance tradeoff." to "High bias causes underfitting (too simple); high variance causes overfitting (too sensitive). Good models balance both for lowest test error.",
                "Precision vs Recall?" to "Precision = true positives / all predicted positives; Recall = true positives / all actual positives. F1-score is their harmonic mean.",
                "How does Gradient Descent work?" to "It iteratively updates model weights in the opposite direction of the loss gradient (`w = w - lr * ∇L`) to minimize error.",
                "Why do neural networks need non-linear activation functions (ReLU, Sigmoid)?" to "Without non-linearity, stacked layers collapse into a single linear transformation unable to learn complex patterns.",
                "What is Self-Attention in Transformers?" to "Self-attention lets every token weigh its relevance to every other token in a sequence simultaneously, capturing long-range context.",
                "Compare RAG (Retrieval-Augmented Generation) vs Fine-Tuning." to "RAG injects fresh external knowledge at query time without retraining, whereas Fine-Tuning updates model weights for style or domain tasks.",
                "Why split data into Train, Validation, and Test sets?" to "Train fits weights, Validation tunes hyperparameters, and Test gives an unbiased final evaluation on unseen data.",
                "CNN vs RNN—when is each used?" to "CNNs excel at spatial/grid data like images; RNNs (and Transformers) handle sequential data like text and time series."
            )),
            "dsa" to ("Data Structures & Algorithms" to listOf(
                "Compare Array vs Linked List." to "Arrays have `O(1)` random access and contiguous memory; Linked Lists have `O(1)` insertion/deletion at known nodes and dynamic size.",
                "Stack vs Queue?" to "Stack is LIFO (Last-In, First-Out: `push`/`pop`); Queue is FIFO (First-In, First-Out: `enqueue`/`dequeue`).",
                "What is the time complexity of Binary Search and its prerequisite?" to "`O(log n)` time (`O(1)` space), and the input array must be sorted.",
                "Compare BFS vs DFS." to "BFS uses a Queue to explore level-by-level (finds shortest unweighted path); DFS uses a Stack/recursion to explore depth-first.",
                "Merge Sort vs Quick Sort?" to "Merge Sort guarantees `O(n log n)` worst-case time (stable, `O(n)` space); Quick Sort is `O(n log n)` average in-place but `O(n²)` worst-case.",
                "How does Dynamic Programming differ from Divide & Conquer?" to "DP solves overlapping subproblems once and caches results (memoization/tabulation), whereas Divide & Conquer solves independent subproblems.",
                "What is a Binary Search Tree (BST) invariant?" to "For every node, all left-subtree values are smaller and all right-subtree values are larger, enabling `O(log n)` average search.",
                "How do you detect a cycle in a Linked List in `O(1)` space?" to "Use Floyd's Tortoise and Hare algorithm with slow (`+1`) and fast (`+2`) pointers—if they meet, a cycle exists.",
                "What is a Heap / Priority Queue used for?" to "A binary heap gives `O(1)` access to the min/max element and `O(log n)` insert/remove, ideal for Dijkstra's and Top-K problems.",
                "How are Hash Table collisions handled?" to "Using **Separate Chaining** (linked lists/buckets per slot) or **Open Addressing** (linear/quadratic probing)."
            )),
            "os" to ("Operating Systems" to listOf(
                "Process vs Thread?" to "A Process has its own isolated memory space; Threads share the same process heap/code while keeping separate stacks and registers.",
                "What are the 4 Coffman conditions for Deadlock?" to "Mutual Exclusion, Hold and Wait, No Preemption, and Circular Wait—breaking any one prevents deadlock.",
                "What is Virtual Memory and a Page Fault?" to "Virtual memory maps program addresses to physical RAM + disk; a Page Fault occurs when a needed page isn't currently in RAM.",
                "Compare Mutex vs Semaphore." to "A Mutex enforces strict ownership (only the locking thread unlocks); a Semaphore is a signaling counter allowing up to `N` threads.",
                "Paging vs Segmentation?" to "Paging splits memory into fixed-size pages (avoids external fragmentation); Segmentation splits memory into variable logical units (code, stack).",
                "What is Context Switching?" to "Saving the CPU state (registers, PC) of the current process/thread and loading another's so multitasking works.",
                "Compare Round Robin vs Shortest Job First (SJF) scheduling." to "Round Robin gives each process a fair fixed time quantum (great responsiveness); SJF minimizes average waiting time.",
                "What is Thrashing?" to "When the OS spends more time swapping pages between RAM and disk than executing instructions due to insufficient physical memory.",
                "Kernel Mode vs User Mode?" to "User mode restricts direct hardware access for safety; Kernel mode has full privileged access via system calls.",
                "What is a Race Condition?" to "A concurrency bug where the outcome depends on the unpredictable timing of multiple threads reading/writing shared data."
            )),
            "cn" to ("Computer Networks" to listOf(
                "Name the 7 layers of the OSI model." to "Physical, Data Link, Network, Transport, Session, Presentation, Application.",
                "Compare TCP vs UDP." to "TCP is connection-oriented, reliable, and ordered (HTTP, SSH); UDP is connectionless, faster, and lightweight (streaming, DNS, gaming).",
                "How does the TCP 3-Way Handshake work?" to "Client sends `SYN` → Server replies `SYN-ACK` → Client sends `ACK` to establish a reliable session.",
                "HTTP vs HTTPS?" to "HTTPS wraps HTTP inside TLS/SSL encryption, ensuring confidentiality, integrity, and server authentication via certificates.",
                "What is the difference between an IP address and a MAC address?" to "IP (Layer 3) is a logical, routable network address; MAC (Layer 2) is a permanent physical hardware identifier on a LAN.",
                "What does DNS do?" to "Domain Name System translates human-readable domain names (like `google.com`) into routable IP addresses.",
                "What is ARP (Address Resolution Protocol)?" to "ARP resolves a known local IPv4 address into its corresponding physical MAC address on a LAN.",
                "What is Subnetting / CIDR?" to "Dividing a large IP network into smaller subnets using a prefix mask (e.g., `/24`) to improve routing efficiency and security.",
                "Firewall vs Proxy Server?" to "A Firewall filters/blocks network traffic by rules/ports; a Proxy acts as an intermediary forwarding requests on behalf of clients.",
                "What is a Load Balancer?" to "Distributes incoming client traffic across multiple backend servers to improve availability, throughput, and fault tolerance."
            )),
            "aptitude" to ("Aptitude & Reasoning" to listOf(
                "Time & Work: If A finishes a job in 10 days and B in 15 days, how long together?" to "Combined rate = `1/10 + 1/15 = 5/30 = 1/6` per day, so together they finish in **6 days**.",
                "Speed: A car travels 60 km/h going and 40 km/h returning. What is the average speed?" to "Harmonic mean: `2 × 60 × 40 / (60 + 40) = 4800 / 100` = **48 km/h** (not 50!).",
                "Percentages: A price rises 20% then drops 20%. What is the net change?" to "Successive change formula `a + b + ab/100 = 20 - 20 - 400/100` = **-4% (4% decrease)**.",
                "Profit & Loss: Cost Price = ₹800, Selling Price = ₹920. Find profit %." to "Profit = `120`; Profit % = `(120 / 800) × 100` = **15%**.",
                "Simple vs Compound Interest: ₹10,000 at 10% for 2 years—what is the difference?" to "CI − SI for 2 years = `P × (r/100)² = 10000 × 0.01` = **₹100**.",
                "Permutations vs Combinations: When do you use `nPr` vs `nCr`?" to "Use `nPr` when **order matters** (arrangements/passwords); use `nCr` when **order doesn't matter** (committees/selections).",
                "Probability: What is the chance of getting at least one Head in 2 coin tosses?" to "`1 - P(TT) = 1 - 1/4` = **3/4 (75%)**.",
                "Ratio: If `A:B = 2:3` and `B:C = 4:5`, find `A:B:C`." to "Equalize `B` (LCM of 3 and 4 = 12): `A:B:C` = **8 : 12 : 15**.",
                "Boats & Streams: Boat speed = 12 km/h, stream = 3 km/h. Find downstream & upstream speed." to "Downstream = `12 + 3 = 15 km/h`; Upstream = `12 - 3 = 9 km/h`.",
                "Clocks: What is the angle between hour and minute hands at 3:30?" to "`|30H - 5.5M| = |30(3) - 5.5(30)| = |90 - 165|` = **75°**."
            )),
            "hr" to ("HR & Behavioral" to listOf(
                "How should you answer 'Tell me about yourself'?" to "Use Present-Past-Future: current degree/skills → 1 key project or achievement → why you're excited for this role (under 60 seconds).",
                "What is the STAR method for behavioral questions?" to "Structure stories as **Situation** → **Task** → **Action** (your specific steps) → **Result** (measurable outcome).",
                "How do you answer 'What is your biggest weakness?'" to "Pick a real, non-fatal skill gap (e.g., over-detailing docs) and immediately show concrete steps you take to improve it.",
                "How do you handle conflict in a team project?" to "Listen actively, focus objectively on project goals/data rather than ego, and propose a testable compromise.",
                "Why should we hire you?" to "Connect your proven technical skills + problem-solving mindset directly to the company's tech stack and fast-learning needs.",
                "Describe a time you failed and what you learned." to "Own the mistake honestly without blaming others, explain the root fix, and show how it improved your process.",
                "Where do you see yourself in 3–5 years?" to "Show ambition aligned with growth: mastering core engineering craft, mentoring juniors, and owning impactful systems.",
                "How do you handle tight deadlines or exam pressure?" to "Break work into prioritized milestones, tackle high-impact tasks first, and communicate early if blockers arise.",
                "Tell me about a challenging project you built." to "Highlight the hardest technical bottleneck, your debugging/architecture choice, and the final result.",
                "What smart questions can you ask the interviewer at the end?" to "Ask about team engineering practices, onboarding expectations in the first 90 days, or upcoming technical challenges."
            ))
        )

        val contextBlob = synchronized(contextHistory) {
            contextHistory.takeLast(3).joinToString(" ") { "${it.userQuery} ${it.matchedSubject} ${it.matchedTopic}" }.lowercase(Locale.ROOT)
        }

        fun detectSubjectKey(text: String): String? = when {
            Regex("""\b(?:python|py)\b""").containsMatchIn(text) -> "python"
            Regex("""\b(?:java|jvm|spring)\b""").containsMatchIn(text) && !text.contains("javascript") -> "java"
            Regex("""\b(?:c\+\+|cpp|c\s+programming|pointers?)\b""").containsMatchIn(text) ||
                Regex("""\bc\b""").containsMatchIn(text) -> "c_cpp"
            Regex("""\b(?:sql|dbms|database|databases|mysql|rdbms)\b""").containsMatchIn(text) -> "sql"
            Regex("""\b(?:ai|artificial\s+intelligence|ml|machine\s+learning|deep\s+learning)\b""").containsMatchIn(text) -> "ai_ml"
            Regex("""\b(?:dsa|data\s+structures?|algorithms?|arrays?|trees?|graphs?)\b""").containsMatchIn(text) -> "dsa"
            Regex("""\b(?:os|operating\s+systems?|deadlock|process|threads?)\b""").containsMatchIn(text) -> "os"
            Regex("""\b(?:cn|networks?|networking|tcp|osi|mac)\b""").containsMatchIn(text) -> "cn"
            Regex("""\b(?:aptitude|quant|quantitative|reasoning|math)\b""").containsMatchIn(text) -> "aptitude"
            Regex("""\b(?:hr|behavioral|self\s+intro)\b""").containsMatchIn(text) -> "hr"
            else -> null
        }

        val subjectKey = detectSubjectKey(normalized)
            ?: if (Regex("""\b(?:more|another|next)\b""").containsMatchIn(normalized)) detectSubjectKey(contextBlob) else null

        val p1 = if (subjectKey != null) {
            val (subjectLabel, bank) = banks.getValue(subjectKey)
            val sampled = bank.shuffled().take(5)
            buildString {
                appendLine("Here are 5 high-yield **$subjectLabel** placement & interview questions:")
                appendLine()
                sampled.forEachIndexed { idx, (qText, ansText) ->
                    appendLine("${idx + 1}. **$qText**")
                    appendLine("   $ansText")
                    if (idx < sampled.lastIndex) appendLine()
                }
                appendLine()
                append("Want 5 more $subjectLabel questions, a deep-dive explanation on any of these, or a 10-minute timed $subjectLabel quiz?")
            }
        } else {
            val mixedSubjects = listOf("python", "sql", "dsa", "os", "aptitude")
            val mixedSample = mixedSubjects.map { key ->
                val (label, bank) = banks.getValue(key)
                label to bank.random()
            }
            buildString {
                appendLine("Here are 5 top placement questions across core subjects:")
                appendLine()
                mixedSample.forEachIndexed { idx, (label, qa) ->
                    appendLine("${idx + 1}. **[$label] ${qa.first}**")
                    appendLine("   ${qa.second}")
                    if (idx < mixedSample.lastIndex) appendLine()
                }
                appendLine()
                append("Which subject would you like to drill deeper into—Python, Java, C/C++, SQL, DSA, OS, CN, AI, Aptitude, or HR?")
            }
        }

        val resolvedSubject = subjectKey?.let { banks.getValue(it).first } ?: "Placement Prep"
        recordTurn(
            rawQuery,
            KnowledgeChunk(
                chunkId = "questions_${System.currentTimeMillis()}",
                subject = resolvedSubject,
                chapter = "Practice Questions",
                topic = "$resolvedSubject Questions",
                content = p1
            )
        )
        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = "",
            matchedSubject = resolvedSubject,
            matchedChapter = "Practice Questions",
            matchedTopic = "$resolvedSubject Questions",
            confidenceScore = 100.0
        )
    }

    private fun handleCodeSnippetRequest(
        rawQuery: String,
        lowerQuery: String,
        normalized: String
    ): LocalAiResponse? {
        if (Regex("""\b(?:dont|don\s*t|do\s+not)\s+give\s+cod(?:e|ing)|\bno\s+cod(?:e|ing)|\bwithout\s+cod(?:e|ing)""").containsMatchIn(normalized)) {
            return null
        }
        if (normalized.contains("two sum")) return null
        val asksForCode = Regex("""\b(?:code|program|snippet|write|implement)\b""").containsMatchIn(normalized)
        val hasTopic = Regex("""\b(?:addition|add\s+two|sum|fibonacci|factorial|prime|reverse\s+(?:a\s+)?string|palindrome|binary\s+search|bubble\s+sort)\b""")
            .containsMatchIn(normalized)
        if (!hasTopic) return null
        if (normalized.startsWith("what is ") && !asksForCode) return null

        val lang = when {
            normalized.contains("java") && !normalized.contains("javascript") -> "java"
            normalized.contains("kotlin") -> "kotlin"
            Regex("""\b(?:in\s+c|c\s+code|c\s+program|c\s+language)\b""").containsMatchIn(normalized) -> "c"
            else -> "python"
        }

        val (title, explanation, code) = when {
            Regex("""\b(?:addition|add\s+two|sum)\b""").containsMatchIn(normalized) -> when (lang) {
                "java" -> Triple(
                    "Addition of Two Numbers in Java",
                    "Here is a clean Java program to add two numbers using `+`:",
                    "```java\npublic class Main {\n    public static void main(String[] args) {\n        int a = 10, b = 20;\n        System.out.println(\"Sum = \" + (a + b));\n    }\n}\n```"
                )
                "c" -> Triple(
                    "Addition of Two Numbers in C",
                    "Here is a clean C program to add two integers:",
                    "```c\n#include <stdio.h>\n\nint main() {\n    int a = 10, b = 20;\n    printf(\"Sum = %d\\n\", a + b);\n    return 0;\n}\n```"
                )
                "kotlin" -> Triple(
                    "Addition of Two Numbers in Kotlin",
                    "Here is a concise Kotlin snippet to add two numbers:",
                    "```kotlin\nfun main() {\n    val a = 10\n    val b = 20\n    println(\"Sum = \${a + b}\")\n}\n```"
                )
                else -> Triple(
                    "Addition of Two Numbers in Python",
                    "Here is a clean Python snippet to add two numbers:",
                    "```python\na = 10\nb = 20\nprint(\"Sum =\", a + b)\n```"
                )
            }
            normalized.contains("fibonacci") -> Triple(
                "Fibonacci Series in Python",
                "Each number is the sum of the previous two (`0, 1, 1, 2, 3, 5...`):",
                "```python\na, b = 0, 1\nfor _ in range(7):\n    print(a, end=\" \")\n    a, b = b, a + b\n```"
            )
            normalized.contains("factorial") -> Triple(
                "Factorial in Python",
                "Multiplies integers from `1` up to `n` (`5! = 120`):",
                "```python\ndef factorial(n):\n    res = 1\n    for i in range(2, n + 1):\n        res *= i\n    return res\n\nprint(factorial(5))  # 120\n```"
            )
            normalized.contains("prime") -> Triple(
                "Prime Number Check in Python",
                "Checks divisibility only up to √n for `O(√n)` time:",
                "```python\ndef is_prime(n):\n    if n < 2:\n        return False\n    for i in range(2, int(n ** 0.5) + 1):\n        if n % i == 0:\n            return False\n    return True\n\nprint(is_prime(17))  # True\n```"
            )
            normalized.contains("reverse") && normalized.contains("string") -> Triple(
                "Reverse a String in Python",
                "Python slicing `[::-1]` reverses a string cleanly in one line:",
                "```python\ntext = \"SYNAPSE\"\nprint(text[::-1])  # ESPANYS\n```"
            )
            normalized.contains("palindrome") -> Triple(
                "Palindrome Check in Python",
                "Compares the string against its reverse (`s == s[::-1]`):",
                "```python\ns = \"madam\"\nprint(s == s[::-1])  # True\n```"
            )
            normalized.contains("binary search") -> Triple(
                "Binary Search in Python",
                "Repeatedly halves a sorted list to find `target` in `O(log n)` time:",
                "```python\ndef binary_search(arr, target):\n    lo, hi = 0, len(arr) - 1\n    while lo <= hi:\n        mid = (lo + hi) // 2\n        if arr[mid] == target: return mid\n        elif arr[mid] < target: lo = mid + 1\n        else: hi = mid - 1\n    return -1\n```"
            )
            else -> Triple(
                "Bubble Sort in Python",
                "Swaps adjacent out-of-order elements until the list is sorted:",
                "```python\narr = [5, 2, 9, 1]\nfor i in range(len(arr)):\n    for j in range(len(arr) - i - 1):\n        if arr[j] > arr[j + 1]:\n            arr[j], arr[j + 1] = arr[j + 1], arr[j]\nprint(arr)\n```"
            )
        }

        val p1 = "$explanation\n\n$code\n\nWould you like me to explain it line by line, take user input with `input()`, or show another example?"
        recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_${System.currentTimeMillis()}", subject = "Coding Logic", chapter = "Programs", topic = title, content = p1))
        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = "",
            matchedSubject = "Coding Logic",
            matchedChapter = "Programs",
            matchedTopic = title,
            confidenceScore = 100.0
        )
    }

    private fun hasExplicitContextPronoun(lowerQuery: String): Boolean {
        val words = lowerQuery.split(Regex("[^a-zA-Z0-9]+")).filter { it.isNotBlank() }
        val pronouns = setOf("it", "its", "this", "that", "these", "those", "roots", "solve", "formula", "derivation")
        return words.any { it in pronouns } && words.size <= 6
    }

    private fun getLastActiveChunk(): KnowledgeChunk? {
        val lastTopicTurn = synchronized(contextHistory) {
            contextHistory.lastOrNull { it.matchedTopic != null || it.chunkId != null }
        } ?: return null

        return synchronized(chunks) {
            chunks.find { it.chunkId == lastTopicTurn.chunkId }
                ?: chunks.find { it.topic.equals(lastTopicTurn.matchedTopic, ignoreCase = true) }
        } ?: if (!lastTopicTurn.matchedTopic.isNullOrBlank()) {
            KnowledgeChunk(
                chunkId = lastTopicTurn.chunkId ?: "hist",
                subject = lastTopicTurn.matchedSubject.orEmpty(),
                chapter = lastTopicTurn.matchedChapter.orEmpty(),
                topic = lastTopicTurn.matchedTopic.orEmpty(),
                definition = "${lastTopicTurn.matchedTopic} in ${lastTopicTurn.matchedSubject}."
            )
        } else null
    }

    private fun formatChunkAccordingToPreferences(chunk: KnowledgeChunk): String {
        val defText = if (chunk.definition.isNotBlank()) chunk.definition.trim() else chunk.content.substringBefore(".")
        val formulaText = if (chunk.formulaOrCoreRule.isNotBlank()) chunk.formulaOrCoreRule.trim() else ""
        val exampleText = if (chunk.workedExample.isNotBlank()) chunk.workedExample.trim() else generateTopicExample(chunk)

        val bulletPrefix = if (useEmojis) "📘 " else "* "
        val formulaPrefix = if (useEmojis) "⚡ " else "* "
        val examplePrefix = if (useEmojis) "💡 " else "* "

        return buildString {
            appendLine("${bulletPrefix}**Concept & Definition** (${chunk.subject} · ${chunk.topic})")
            appendLine(defText)
            if (includeFormulas && formulaText.isNotBlank()) {
                appendLine()
                appendLine("${formulaPrefix}**Formula / Core Principle:** $formulaText")
            }
            if (includeExamples && exampleText.isNotBlank()) {
                appendLine()
                appendLine("${examplePrefix}**Key Example & Practical Takeaway:** $exampleText")
            }
        }.trim()
    }

    fun isRecognizedStudyTopic(query: String, lowerQuery: String, tokens: List<String>): Boolean {
        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        val words = tokens.toSet()

        // 1. Explicit placement track keywords
        val trackKeywords = setOf(
            "python", "sql", "database", "databases", "dbms", "rdbms", "mysql", "postgresql",
            "query", "queries", "table", "tables", "create table", "new table", "schema",
            "ai", "artificial intelligence", "ml", "machine learning", "deep learning", "llm", "rag", "nlp",
            "aptitude", "quant", "quantitative",
            "dsa", "data structures", "algorithms", "algorithm",
            "java", "oops", "oop",
            "os", "operating system", "operating systems", "networking", "networks", "computer networks",
            "android", "compose", "jetpack", "viewmodel", "coroutine", "coroutines", "stateflow", "sharedflow",
            "physics", "chemistry", "mathematics", "math", "maths", "biology"
        )
        if (trackKeywords.any { clean.contains(it) || words.contains(it) }) {
            return true
        }

        // 2. Technical curriculum & interview concepts
        val conceptKeywords = setOf(
            "join", "joins", "inner join", "left join", "right join", "cross join", "outer join",
            "normalization", "1nf", "2nf", "3nf", "bcnf", "acid", "transaction", "transactions",
            "index", "indexes", "indexing", "b+ tree", "primary key", "foreign key", "candidate key",
            "ddl", "dml", "dcl", "tcl", "group by", "having", "order by", "aggregate", "window function",
            "dense_rank", "rank", "partition by", "subquery", "correlated subquery", "view", "trigger",
            "list comprehension", "dict comprehension", "comprehension", "comprehensions",
            "generator", "generators", "decorator", "decorators", "yield", "lambda",
            "gil", "global interpreter lock", "mutability", "immutable", "mutable",
            "dunder", "magic method", "magic methods", "mro", "method resolution order",
            "memory model", "pass by object reference", "reference counting", "garbage collection",
            "two sum", "palindrome", "fibonacci", "prime number", "sieve of eratosthenes",
            "anagram", "reverse string", "second largest", "remove duplicates",
            "binary search", "linear search", "bubble sort", "insertion sort", "selection sort",
            "merge sort", "quicksort", "heap sort", "timsort", "radix sort",
            "stack", "queue", "deque", "priority queue", "linked list", "singly linked", "doubly linked",
            "circular linked", "binary tree", "bst", "binary search tree", "avl tree", "red black tree",
            "graph", "bfs", "dfs", "dijkstra", "bellman ford", "prim", "kruskal", "topological sort",
            "dynamic programming", "memoization", "tabulation", "knapsack", "longest common subsequence",
            "recursion", "backtracking", "two pointer", "sliding window", "divide and conquer",
            "time complexity", "space complexity", "big o", "master theorem", "asymptotic",
            "encapsulation", "inheritance", "polymorphism", "abstraction", "overloading", "overriding",
            "interface", "abstract class", "static method", "final keyword", "super keyword",
            "jvm", "jre", "jdk", "garbage collector",
            "process", "thread", "multithreading", "concurrency", "deadlock", "banker", "race condition",
            "mutex", "semaphore", "critical section", "paging", "segmentation", "virtual memory", "thrashing",
            "cpu scheduling", "round robin", "fcfs", "sjf", "context switch",
            "tcp", "udp", "three way handshake", "osi model", "tcp ip", "ip address", "subnetting",
            "dns", "http", "https", "socket", "packet", "router", "switch",
            "transformer", "transformers", "attention mechanism", "self attention",
            "tokenization", "subword", "byte pair encoding", "vector search", "cosine similarity",
            "embeddings", "vector db", "chromadb", "faiss", "gradient descent", "backpropagation",
            "loss function", "cross entropy", "overfitting", "underfitting", "regularization",
            "convolutional", "cnn", "rnn", "lstm", "gan", "diffusion", "fine tuning", "prompt engineering",
            "speed distance time", "train problem", "boats and streams", "time and work", "pipes and cisterns",
            "ratio and proportion", "percentages", "profit and loss", "simple interest", "compound interest",
            "permutations", "combinations", "probability", "blood relations", "syllogism", "seating arrangement",
            "clock problem", "calendar problem", "star method", "behavioral interview", "roots", "formula", "derivation"
        )
        if (conceptKeywords.any { clean.contains(it) || words.contains(it) }) {
            return true
        }

        // 3. Match against known knowledge chunks topics
        val matchesChunkTopic = synchronized(chunks) {
            chunks.any { c ->
                val top = c.topic.lowercase(Locale.ROOT).trim()
                top.length >= 3 && (clean == top || clean.contains(top))
            }
        }
        if (matchesChunkTopic) return true

        // 4. Multi-turn context follow-up
        val lastTopicTurn = synchronized(contextHistory) {
            contextHistory.lastOrNull { it.matchedTopic != null || it.chunkId != null }
        }
        if (lastTopicTurn != null && isFollowUpQuery(lowerQuery)) {
            return true
        }

        return false
    }

    fun isOutOfScopeQuery(normalized: String): Boolean {
        for (phrase in outOfScopePhrases) {
            if (normalized == phrase || normalized.startsWith("$phrase ") || normalized.endsWith(" $phrase") || normalized.contains(" $phrase ") || normalized.contains(phrase)) {
                if (phrase == "food" && (normalized.contains("food chain") || normalized.contains("food web") || normalized.contains("nutrition"))) {
                    continue
                }
                if (phrase == "match" && (normalized.contains("pattern match") || normalized.contains("string match"))) {
                    continue
                }
                return true
            }
        }
        return false
    }

    fun buildOutOfScopeResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = OUT_OF_SCOPE_RESPONSE,
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    fun isElaborationQuery(normalized: String): Boolean {
        val clean = normalized.lowercase(Locale.ROOT)
        return clean.contains("elaborate") || clean.contains("in detail") ||
                clean.contains("deep dive") || clean.contains("deepdive") ||
                clean.contains("step by step") || clean.contains("step-by-step") ||
                clean.contains("more detail") || clean.contains("more details") ||
                clean.contains("explain in detail") || clean.contains("explain more") ||
                clean.contains("break it down") || clean.contains("didnt understand") ||
                clean.contains("didn't understand") || clean.contains("dont understand") ||
                clean.contains("don't understand")
    }

    fun isShortenQuery(normalized: String): Boolean {
        val clean = normalized.lowercase(Locale.ROOT)
        return clean.contains("reply shortly") || clean.contains("make it short") ||
                clean.contains("short answer") || clean.contains("briefly") ||
                clean.contains("summarize") || clean.contains("in short") ||
                clean.contains("give me summary") || clean.contains("make it brief") ||
                clean.contains("explain briefly") || clean.contains("quick summary") ||
                clean.contains("crisp summary") || clean.contains("short notes") ||
                clean.contains("give me short") || clean.contains("short ha sollu") ||
                clean.contains("chinadha thaa") || clean == "short" || clean == "brief" ||
                clean.contains("explain shortly") || clean.contains("shortly") ||
                clean.contains("give me a short summary") || clean.contains("give a summary") ||
                clean.contains("short summary") || clean == "summary" || clean.contains("summary of") ||
                clean.contains("shorten this") || clean.contains("summarize this") ||
                clean.contains("give it shortly") || clean.contains("dont give in big paras") ||
                clean.contains("don't give in big paras") || clean.contains("no big paras") ||
                clean.contains("in 2 lines") || clean.contains("2 lines") || clean.contains("tldr")
    }

    fun isSimplerQuery(normalized: String): Boolean {
        val clean = normalized.lowercase(Locale.ROOT)
        return clean.contains("simple words") || clean.contains("in simple words") ||
                clean.contains("simpler") || clean.contains("easy words") || clean.contains("simple terms")
    }

    fun buildShortenedResponse(chunk: KnowledgeChunk): LocalAiResponse {
        val def = if (chunk.definition.isNotBlank()) chunk.definition.trim() else chunk.content.substringBefore(".").trim() + "."
        val shortSummary = if (def.length > 180) def.take(177) + "..." else def
        val p1 = "In short: $shortSummary"

        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = "",
            matchedSubject = chunk.subject,
            matchedChapter = chunk.chapter,
            matchedTopic = chunk.topic,
            confidenceScore = 98.0,
            isFollowUp = true
        )
    }

    /**
     * Dedicated Coding & Python Logic Intent (ChatGPT / Gemini Grade):
     * Directly generates rich, runnable Python code, step-by-step logic breakdowns,
     * time/space complexity analysis, and placement interview strategies.
     */
    private fun checkCodingLogicIntent(
        rawQuery: String,
        lowerQuery: String,
        normalized: String
    ): LocalAiResponse? {
        val clean = lowerQuery.replace(Regex("[^a-zA-Z0-9+\\-=><\\s]"), " ").trim()
        val norm = normalized.trim().lowercase(Locale.ROOT)

        // 1. Two Sum Problem Logic
        if (clean.contains("two sum") || (clean.contains("sum") && clean.contains("target")) || clean.contains("find pair")) {
            val p1 = """
### 🎯 Two Sum Problem — Optimal Hash Map Logic
*Python & Coding Logic · Algorithmic Problem Solving*

The **Two Sum** problem asks you to find the indices of two numbers in an array that add up to a specific `target`. While the brute-force approach requires nested loops with ${'$'}O(N^2)$ time, the optimal approach uses a **hash map (dictionary)** to achieve **${'$'}O(N)$ linear time** in a single pass.

```python
def two_sum(nums: list[int], target: int) -> list[int]:
    ${"\"\"\""}
    Finds indices of two numbers that sum up to target in O(N) time.
    ${"\"\"\""}
    seen = {}  # maps value -> index
    
    for i, num in enumerate(nums):
        complement = target - num
        if complement in seen:
            return [seen[complement], i]
        seen[num] = i
        
    return []

# Test run
sample_nums = [2, 7, 11, 15]
target_val = 9
print("Indices:", two_sum(sample_nums, target_val))  # Output: [0, 1]
```
            """.trimIndent()

            val p2 = """
#### 💡 How the Logic Works (Step-by-Step Dry Run)
1. **Complement Calculation:** For each element `num`, we calculate the exact remaining value needed: `complement = target - num`.
2. **Instant O(1) Lookup:** We query `seen` in amortized ${'$'}O(1)$ time to see if `complement` has already been visited.
3. **Store & Proceed:** If not found, we record `seen[num] = i` so future elements can match with it.

#### ⚡ Complexity & Placement Pro Tips
• **Time Complexity:** ${'$'}O(N)$ because we traverse the list exactly once with ${'$'}O(1)$ dictionary lookups.
• **Space Complexity:** ${'$'}O(N)$ to store up to ${'$'}N$ elements in the dictionary.
• **Interview Edge Case:** The problem guarantees exactly one solution without using the same element twice. If the array is already sorted, mention that the **Two-Pointer technique** achieves ${'$'}O(1)$ auxiliary space!

*💡 Would you like to see the Two-Pointer sorted variation or another coding challenge?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Algorithmic Problem Solving"
            val top = "Two Sum Algorithm Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_two_sum", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 2. String Reversal Logic
        if (clean.contains("reverse") && (clean.contains("string") || clean.contains("str") || clean.contains("word"))) {
            val p1 = """
### 🔄 String Reversal Logic in Python
*Python & Coding Logic · String Manipulation*

In Python, strings are **immutable** sequences of characters. Therefore, reversing a string involves creating a new reversed string rather than mutating memory in-place. Here are the 3 most common and interview-tested approaches:

```python
# Approach 1: Pythonic Slicing (Fastest & Most Idiomatic)
def reverse_slicing(s: str) -> str:
    return s[::-1]

# Approach 2: Two-Pointer In-Place Swap on List (Classic DSA)
def reverse_two_pointer(s: str) -> str:
    chars = list(s)
    left, right = 0, len(chars) - 1
    while left < right:
        chars[left], chars[right] = chars[right], chars[left]
        left += 1
        right -= 1
    return "".join(chars)

# Approach 3: Two-Pointer Word-by-Word Reversal
def reverse_words(sentence: str) -> str:
    return " ".join(sentence.split()[::-1])

print("Reversed:", reverse_slicing("Synapse"))          # "espanyS"
print("Words Reversed:", reverse_words("code in python")) # "python in code"
```
            """.trimIndent()

            val p2 = """
#### 💡 Logic Breakdown: Slicing vs Two-Pointer
• **Slicing `s[::-1]`:** Leverages Python's internal C-level `slice()` step of `-1`. It skips the Python bytecode evaluation loop, making it significantly faster in production.
• **Two-Pointer Technique:** Initializes pointers at index `0` and `len - 1`. It swaps elements and converges inward until `left >= right`, performing exactly ${'$'}\lfloor N/2 \rfloor$ swaps.

#### ⚡ Placement Interview Edge
• **Time Complexity:** ${'$'}O(N)$ linear time across all methods.
• **Space Complexity:** ${'$'}O(N)$ because Python strings are immutable and cannot be modified in-place like C-style `char[]`.
• **Viva Question:** *"Can you reverse a Python string in O(1) space?"* Answer: No, because Python strings are immutable; converting to a `bytearray` or `list` requires ${'$'}O(N)$ auxiliary allocation.

*💡 Would you like to check Palindrome logic or learn how to reverse words in a sentence?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "String Algorithms"
            val top = "String Reversal Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_rev_str", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 3. Palindrome Logic (Strings & Numbers)
        if (clean.contains("palindrome")) {
            val p1 = """
### 🔁 Palindrome Check Logic (String & Integer)
*Python & Coding Logic · Two-Pointer Patterns*

A palindrome is a sequence that reads the same forwards and backwards (e.g., `"racecar"` or `121`). Technical interviewers often ask you to validate palindromes while ignoring non-alphanumeric characters, or validate integers **without converting them to strings**.

```python
# 1. Valid String Palindrome (Ignoring Case & Special Chars)
def is_valid_palindrome(s: str) -> bool:
    left, right = 0, len(s) - 1
    while left < right:
        while left < right and not s[left].isalnum():
            left += 1
        while left < right and not s[right].isalnum():
            right -= 1
        if s[left].lower() != s[right].lower():
            return False
        left += 1
        right -= 1
    return True

# 2. Integer Palindrome without String Conversion: O(log10 N) Time
def is_number_palindrome(x: int) -> bool:
    if x < 0 or (x % 10 == 0 and x != 0):
        return False
    reversed_half = 0
    while x > reversed_half:
        reversed_half = reversed_half * 10 + x % 10
        x //= 10
    return x == reversed_half or x == reversed_half // 10

print("Is 'A man, a plan, a canal: Panama' palindrome?", is_valid_palindrome("A man, a plan, a canal: Panama")) # True
print("Is 1221 palindrome?", is_number_palindrome(1221)) # True
```
            """.trimIndent()

            val p2 = """
#### 💡 Step-by-Step Logic
1. **Two Pointers:** Moving inward from boundary ends (`left = 0`, `right = len - 1`) avoids allocating filtered substring copies, reducing auxiliary space to **${'$'}O(1)**.
2. **Modulo Arithmetic on Numbers:** Extracting digits with `x % 10` and truncating with `x //= 10` reverses only the second half of the number, preventing integer overflow risks.

#### ⚡ Placement Interview Insights
• **Time Complexity:** ${'$'}O(N)$ for string length; ${'$'}O(\log_{10} N)$ for integer digits.
• **Auxiliary Space:** Strict **${'$'}O(1)$** in-place constant space.
• **Critical Edge Cases:** Single character strings (always true), negative numbers (always false, e.g. `-121` != `121-`), and trailing zeros.

*💡 Would you like to solve Longest Palindromic Substring next?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Two-Pointer Algorithms"
            val top = "Palindrome Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_palindrome", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 4. Fibonacci Sequence Logic
        if (clean.contains("fibonacci")) {
            val p1 = """
### 📈 Fibonacci Sequence — Iterative, Generator & DP Logic
*Python & Coding Logic · Dynamic Programming & Iterators*

The Fibonacci sequence is defined recurrence: ${'$'}F(0)=0, F(1)=1$, and ${'$'}F(N) = F(N-1) + F(N-2)$. While textbook recursion has disastrous exponential **${'$'}O(2^N)$** time complexity, production systems use **Iterative Tuple Unpacking** or **Generators** for linear ${'$'}O(N)$ speed with ${'$'}O(1)$ memory.

```python
# Method 1: Iterative O(N) Time and O(1) Space
def fibonacci_iterative(n: int) -> int:
    if n <= 1:
        return n
    a, b = 0, 1
    for _ in range(2, n + 1):
        a, b = b, a + b
    return b

# Method 2: Memory-Efficient Generator using 'yield'
def fibonacci_stream(limit: int):
    a, b = 0, 1
    while a <= limit:
        yield a
        a, b = b, a + b

# Method 3: Dynamic Programming (Memoization)
from functools import lru_cache

@lru_cache(maxsize=None)
def fibonacci_memo(n: int) -> int:
    if n <= 1:
        return n
    return fibonacci_memo(n - 1) + fibonacci_memo(n - 2)

print("10th Fibonacci Number:", fibonacci_iterative(10))  # Output: 55
print("Stream up to 50:", list(fibonacci_stream(50)))    # [0, 1, 1, 2, 3, 5, 8, 13, 21, 34]
```
            """.trimIndent()

            val p2 = """
#### 💡 Why the Tuple Swap Works in Python
In `a, b = b, a + b`, the right-hand side expressions are evaluated first as a temporary tuple `(b, a + b)` before being unpacked and bound to `a` and `b`. This eliminates the need for a temporary swap variable (`temp`).

#### ⚡ Placement Complexity Comparison
| Technique | Time Complexity | Auxiliary Space | Interview Evaluation |
| :--- | :--- | :--- | :--- |
| **Naive Recursion** | ${'$'}O(2^N)$ | ${'$'}O(N)$ (Call stack) | ❌ Rejected (Redundant computations) |
| **Memoization / DP** | ${'$'}O(N)$ | ${'$'}O(N)$ (Hash table) | ✅ Accepted (Demonstrates DP understanding) |
| **Iterative Swap** | ${'$'}O(N)$ | **${'$'}O(1)** | 🌟 Optimal (Most space-efficient) |
| **Matrix Exponentiation** | ${'$'}O(\log N)$ | ${'$'}O(1)$ | 🚀 Advanced (Competitive programming) |

*💡 Would you like to explore Climbing Stairs (a classic Fibonacci DP problem)?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Algorithmic Problem Solving"
            val top = "Fibonacci Logic & Complexity"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_fibonacci", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 5. Prime Number Check Logic
        if (clean.contains("prime") && (clean.contains("number") || clean.contains("check") || clean.contains("python") || clean.contains("find") || clean.contains("sieve"))) {
            val p1 = """
### 🔢 Prime Number Logic — Trial Division & Sieve of Eratosthenes
*Python & Coding Logic · Number Theory Algorithms*

A prime number is an integer greater than 1 with no positive divisors other than 1 and itself. Testing divisibility up to ${'$'}N$ requires ${'$'}O(N)$ steps, but a mathematical observation lets us test only up to **${'$'}\sqrt{N}$**, reducing execution time by orders of magnitude.

```python
import math

# 1. Single Prime Check in O(sqrt(N)) Time
def is_prime(n: int) -> bool:
    if n <= 1:
        return False
    if n <= 3:
        return True
    if n % 2 == 0 or n % 3 == 0:
        return False
    
    # Check 6k +/- 1 up to sqrt(n)
    i = 5
    while i * i <= n:
        if n % i == 0 or n % (i + 2) == 0:
            return False
        i += 6
    return True

# 2. Sieve of Eratosthenes: All Primes up to N in O(N log log N)
def sieve_of_eratosthenes(limit: int) -> list[int]:
    is_prime_flags = [True] * (limit + 1)
    is_prime_flags[0] = is_prime_flags[1] = False
    
    for p in range(2, int(math.isqrt(limit)) + 1):
        if is_prime_flags[p]:
            for multiple in range(p * p, limit + 1, p):
                is_prime_flags[multiple] = False
                
    return [num for num, prime in enumerate(is_prime_flags) if prime]

print("Is 29 prime?", is_prime(29))  # True
print("Primes up to 30:", sieve_of_eratosthenes(30))  # [2, 3, 5, 7, 11, 13, 17, 19, 23, 29]
```
            """.trimIndent()

            val p2 = """
#### 💡 Why We Only Check up to √N
If a number ${'$'}N$ has a divisor greater than ${'$'}\sqrt{N}$, its corresponding factor pair must be strictly smaller than ${'$'}\sqrt{N}$ (since ${'$'}a \times b = N$). If no factor is found $\le \sqrt{N}$, no factor can exist above it.

#### ⚡ Complexity & Placement Strategies
• **Single Check:** ${'$'}O(\sqrt{N})$ time and ${'$'}O(1)$ space.
• **Sieve of Eratosthenes:** ${'$'}O(N \log \log N)$ time and ${'$'}O(N)$ space. Use this when the problem asks for multiple queries or range queries.
• **Edge Cases:** `0` and `1` are not prime. `2` is the only even prime number.

*💡 Would you like to see Prime Factorization or GCD/LCM Euclidean logic?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Number Theory"
            val top = "Prime Number Algorithms"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_prime", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 6. Binary Search Logic
        if (clean.contains("binary search")) {
            val p1 = """
### 🔍 Binary Search — Divide & Conquer Logic
*Python & Coding Logic · Searching & Complexity*

Binary Search finds the position of a target element within a **sorted array** by systematically halving the search space on each comparison. This achieves **${'$'}O(\log N)$ logarithmic time**, dramatically outperforming linear search (${'$'}O(N)$).

```python
def binary_search(arr: list[int], target: int) -> int:
    ${"\"\"\""}
    Returns index of target in sorted array arr, or -1 if not found.
    ${"\"\"\""}
    low = 0
    high = len(arr) - 1
    
    while low <= high:
        # Avoid integer overflow: low + (high - low) // 2
        mid = (low + high) // 2
        
        if arr[mid] == target:
            return mid
        elif arr[mid] < target:
            low = mid + 1   # Search right half
        else:
            high = mid - 1  # Search left half
            
    return -1

# Sample execution
sorted_list = [10, 23, 35, 47, 59, 72, 88, 95]
print("Index of 59:", binary_search(sorted_list, 59))  # Output: 4
print("Index of 100:", binary_search(sorted_list, 100)) # Output: -1
```
            """.trimIndent()

            val p2 = """
#### 💡 Step-by-Step Logic
1. **Loop Invariant:** The target, if present, is always within the sub-array `arr[low..high]`.
2. **Three-Way Comparison:**
   - If `arr[mid] == target`: Element found; return `mid`.
   - If `arr[mid] < target`: Target is larger; eliminate left half by shifting `low = mid + 1`.
   - If `arr[mid] > target`: Target is smaller; eliminate right half by shifting `high = mid - 1`.
3. **Termination:** If `low > high`, the element does not exist in the array.

#### ⚡ Complexity & Viva Insights
• **Time Complexity:** Best: ${'$'}O(1)$, Average/Worst: **${'$'}O(\log N)$**. For 1,000,000 items, binary search takes at most 20 comparisons!
• **Space Complexity:** **${'$'}O(1)$** for iterative; ${'$'}O(\log N)$ for recursive call stack.
• **Crucial Placement Pitfall:** The array **MUST be sorted** prior to binary search. In languages like C++/Java, use `mid = low + (high - low) / 2` to prevent 32-bit integer overflow.

*💡 Would you like to explore finding the First and Last occurrence of an element using Binary Search?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Searching Algorithms"
            val top = "Binary Search Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_bsearch", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 7. Second Largest Element in a List
        if (clean.contains("second largest") || clean.contains("second max") || clean.contains("second highest")) {
            val p1 = """
### 🥈 Finding the Second Largest Element in One Pass
*Python & Coding Logic · Array Manipulation*

The naive approach sorts the list in ${'$'}O(N \log N)$ and picks the second element from the end. However, top tech interviewers expect you to find the second largest element in **a single pass in ${'$'}O(N)$ time and ${'$'}O(1)$ space** without sorting.

```python
def find_second_largest(nums: list[int]) -> int | None:
    if len(nums) < 2:
        return None
        
    first = second = float('-inf')
    
    for num in nums:
        if num > first:
            second = first
            first = num
        elif num > second and num != first:
            second = num
            
    return second if second != float('-inf') else None

# Test runs
print(find_second_largest([12, 35, 1, 10, 34, 1]))  # Output: 34
print(find_second_largest([10, 10, 10]))              # Output: None (all identical)
```
            """.trimIndent()

            val p2 = """
#### 💡 Why This Logic Works
1. When a new element `num > first` is encountered, the current `first` is demoted to `second`, and `first` is updated to `num`.
2. When `num < first` but `num > second`, only `second` is updated.
3. The condition `num != first` ensures duplicate largest values do not contaminate `second`.

#### ⚡ Complexity & Edge Cases
• **Time Complexity:** Strict **${'$'}O(N)$** linear time.
• **Auxiliary Space:** **${'$'}O(1)$** constant space.
• **Edge Cases:** All elements identical (`[10, 10, 10]`), negative numbers (`[-5, -1, -10]`), and arrays of length $< 2$.

*💡 Would you like to see how to find the Kth Largest Element using a Min-Heap?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Array Algorithms"
            val top = "Second Largest Element Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_sec_largest", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 8. Remove Duplicates from List
        if (clean.contains("remove duplicate") || clean.contains("remove duplicates") || clean.contains("unique elements")) {
            val p1 = """
### 🧹 Remove Duplicates from List (Preserving Order)
*Python & Coding Logic · Data Structures*

While `list(set(arr))` removes duplicates, it destroys the original order because sets are unordered hash tables. Here are the two standard production and interview approaches:

```python
# Approach 1: Order-Preserving O(N) using dict.fromkeys() (Python 3.7+)
def remove_duplicates_dict(arr: list) -> list:
    return list(dict.fromkeys(arr))

# Approach 2: Using a Visited Set (Classic Algorithm)
def remove_duplicates_set(arr: list) -> list:
    seen = set()
    result = []
    for item in arr:
        if item not in seen:
            seen.add(item)
            result.append(item)
    return result

# Approach 3: In-Place for Sorted Array (LeetCode Pattern)
def remove_duplicates_sorted_inplace(nums: list[int]) -> int:
    if not nums:
        return 0
    k = 1
    for i in range(1, len(nums)):
        if nums[i] != nums[i - 1]:
            nums[k] = nums[i]
            k += 1
    return k

data = [4, 5, 4, 2, 8, 5, 1]
print("Ordered Unique:", remove_duplicates_dict(data))  # [4, 5, 2, 8, 1]
```
            """.trimIndent()

            val p2 = """
#### 💡 Why `dict.fromkeys()` Preserves Order
Since Python 3.7, dictionaries maintain insertion order by standard language specification. `dict.fromkeys()` inserts keys sequentially in ${'$'}O(N)$ time, discarding duplicates while preserving the initial arrival sequence.

#### ⚡ Placement Complexity
• **Time Complexity:** ${'$'}O(N)$ average time due to ${'$'}O(1)$ set/dictionary hashing.
• **Space Complexity:** ${'$'}O(N)$ for seen tracking.
• **In-Place Sorted Array:** Uses two pointers with **${'$'}O(1)$ space** and returns length of unique prefix.

*💡 Would you like to see how to find duplicates in an array in O(N) time without extra space?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Data Structure Operations"
            val top = "Remove Duplicates Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_rem_dup", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 9. Valid Anagram Logic
        if (clean.contains("anagram")) {
            val p1 = """
### 🔤 Valid Anagram Logic — Hash Map vs Character Array
*Python & Coding Logic · String Algorithms*

Two strings are anagrams if they contain the exact same characters with identical frequencies, rearranged in a different order (e.g., `"listen"` and `"silent"`).

```python
# Approach 1: Frequency Hash Map in O(N) Time and O(1) Space
def is_anagram(s: str, t: str) -> bool:
    if len(s) != len(t):
        return False
        
    counts = {}
    for char in s:
        counts[char] = counts.get(char, 0) + 1
        
    for char in t:
        if char not in counts or counts[char] == 0:
            return False
        counts[char] -= 1
        
    return True

# Approach 2: Using collections.Counter
from collections import Counter
def is_anagram_counter(s: str, t: str) -> bool:
    return Counter(s) == Counter(t)

print("Are 'anagram' and 'nagaram' anagrams?", is_anagram("anagram", "nagaram"))  # True
print("Are 'rat' and 'car' anagrams?", is_anagram("rat", "car"))                  # False
```
            """.trimIndent()

            val p2 = """
#### 💡 Step-by-Step Logic
1. **Length Check:** If lengths differ, return `False` immediately in ${'$'}O(1)$ time.
2. **Increment & Decrement Counter:** Tally characters from the first string, then decrement for the second string. If any character drops below zero or is missing, they cannot be anagrams.

#### ⚡ Complexity & Interview Takeaway
• **Time Complexity:** ${'$'}O(N)$ linear time. Avoid sorting strings with `sorted(s) == sorted(t)` in interviews unless requested, since sorting takes ${'$'}O(N \log N)$ time.
• **Space Complexity:** ${'$'}O(1)$ auxiliary space because the alphabet size is bounded (e.g. at most 26 English letters or 256 ASCII characters).

*💡 Would you like to explore Grouping Anagrams using Hash Maps?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "String Algorithms"
            val top = "Anagram Check Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_anagram", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 10. List & Dictionary Comprehension Logic
        if ((clean.contains("list comprehension") || clean.contains("dict comprehension") || clean.contains("comprehension")) &&
            (clean.contains("logic") || clean.contains("syntax") || clean.contains("code") || clean.contains("how to") || clean.contains("write")) &&
            !clean.startsWith("explain") && !clean.contains("define") && !clean.contains("what is")) {
            val p1 = """
### ⚡ Python List & Dictionary Comprehension Logic
*Python & Coding Logic · Idiomatic Patterns*

Comprehensions provide a concise, readable syntax for creating new collections from existing iterables. They execute at **C-level speed** inside the Python virtual machine, outperforming manual `.append()` loops.

```python
# 1. Basic & Filtered List Comprehension
numbers = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
evens_squared = [x ** 2 for x in numbers if x % 2 == 0]
print("Evens Squared:", evens_squared)  # [4, 16, 36, 64, 100]

# 2. If-Else Ternary Expression in Comprehension
labels = ["Even" if x % 2 == 0 else "Odd" for x in range(5)]
print("Labels:", labels)  # ['Even', 'Odd', 'Even', 'Odd', 'Even']

# 3. Dictionary Comprehension (Mapping words to lengths)
words = ["python", "synapse", "ai", "coding"]
word_lengths = {w: len(w) for w in words}
print("Word Lengths:", word_lengths)  # {'python': 6, 'synapse': 7, 'ai': 2, 'coding': 6}

# 4. Flattening a 2D Matrix
matrix = [[1, 2, 3], [4, 5, 6], [7, 8, 9]]
flattened = [val for row in matrix for val in row]
print("Flattened:", flattened)  # [1, 2, 3, 4, 5, 6, 7, 8, 9]
```
            """.trimIndent()

            val p2 = """
#### 💡 Syntax Rule: Where Does `if` Go?
• **Filtering only:** `[x for x in data if condition]` -> `if` goes at the **end**.
• **Ternary transformation:** `[val_if_true if condition else val_if_false for x in data]` -> `if-else` goes at the **beginning**.

#### ⚡ Performance & Clean Code Guidelines
• **Why it's faster:** In a standard `for` loop with `.append()`, Python performs an attribute lookup for `.append` on every iteration. Comprehensions utilize the dedicated `LIST_APPEND` bytecode instruction at the C level.
• **Readability Warning:** Avoid nesting more than 2 loops in a comprehension. If it spans more than 2 lines, refactor to a standard loop for maintainability.

*💡 Would you like to explore Generator Expressions or Set Comprehensions?*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Idiomatic Python"
            val top = "Comprehension Logic"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_comp", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        // 11. GENERAL PYTHON & CODING LOGIC (The Core User Request)
        val hasPrintOrProgram = clean.contains("print") || clean.contains("program")
        val isGeneralCodingLogic = !hasPrintOrProgram && (clean.contains("coding logic") || clean.contains("python logic") ||
                clean.contains("programming logic") ||
                (clean.contains("python") && (clean.contains("logic") || clean.contains("basics"))) ||
                clean in setOf(
                    "give me python and coding logic", "python and coding logic", "give me python logic",
                    "give me coding logic", "teach me python", "python basics", "python programming",
                    "python coding", "how to write logic", "coding logic in python", "python logic examples",
                    "give me python", "tell me python and coding logic", "explain python and coding logic",
                    "show me python and coding logic", "give me pyhon and coding logic", "pyhon and coding logic"
                ) ||
                (clean.contains("logic") && clean.contains("code")))

        if (isGeneralCodingLogic) {
            val p1 = """
### 🐍 Mastering Python & Coding Logic
*Python & Coding Logic · Foundational Problem Solving*

Coding logic is the thought process of breaking down a real-world objective into deterministic algorithmic steps that a computer can execute reliably and efficiently. In Python, constructing solid coding logic relies on **4 Core Structural Patterns**:

#### 1. Conditional & Decision-Making Logic (Control Flow)
Branching execution paths based on evaluated boolean expressions.

```python
def evaluate_candidate(tech_score: int, dsa_rounds: int) -> str:
    ${"\"\"\""}Evaluates placement interview outcome.${"\"\"\""}
    if tech_score >= 85 and dsa_rounds >= 2:
        return "Tier 1: SDE-1 Selected 🚀"
    elif tech_score >= 70 or dsa_rounds >= 1:
        return "Shortlisted: Second Technical Round"
    else:
        return "Needs Practice: Review Core Micro-Lessons"

print(evaluate_candidate(88, 2))  # Tier 1: SDE-1 Selected 🚀
```

#### 2. Iteration & Data Transformation Logic (Loops & Accumulators)
Processing sequences cleanly with minimal time and memory overhead.

```python
# Filtering and transforming data in O(N) linear time
raw_salaries = [6, 12, 18, 8, 24, 15, 30]

# Idiomatic List Comprehension: O(N) Time
high_packages = [pkg * 1.15 for pkg in raw_salaries if pkg >= 12]
print("Adjusted High Packages:", [round(p, 1) for p in high_packages])
# Output: [13.8, 20.7, 27.6, 17.2, 34.5]
```
            """.trimIndent()

            val p2 = """
#### 3. Algorithmic Hash-Map Logic (Frequency & Lookup Pattern)
Using dictionaries for amortized ${'$'}O(1)$ constant-time lookup and element tracking.

```python
def first_unique_char(s: str) -> str:
    ${"\"\"\""}Finds first non-repeating character in O(N) time.${"\"\"\""}
    freq = {}
    for char in s:
        freq[char] = freq.get(char, 0) + 1
        
    for char in s:
        if freq[char] == 1:
            return char
    return "None"

print("First unique in 'swiss':", first_unique_char("swiss"))  # 'w'
```

#### 4. The 4 Golden Rules of Writing Coding Logic in Placement Interviews
1. **Understand Before Typing:** Clearly identify the input types, expected output, and edge cases (e.g., empty lists, negatives, single elements) before writing code.
2. **Decompose Problems:** Break complex tasks into smaller helper functions with a single responsibility.
3. **Trace with a Dry Run:** Manually trace your variables with a small sample input (e.g. `[1, 2, 3]`) across loop iterations to verify boundary conditions.
4. **Optimize Complexity:** Strive for ${'$'}O(N)$ or ${'$'}O(N \log N)$ time complexity rather than nested brute-force ${'$'}O(N^2)$ loops.

*💡 What specific coding problem or logic would you like to build next? (e.g., Two Pointers, String Reversal, Binary Search, Palindrome, or Recursion?)*
            """.trimIndent()

            val sub = "Python & Coding Logic"
            val ch = "Algorithmic Problem Solving"
            val top = "Python & Coding Logic Principles"
            recordTurn(rawQuery, KnowledgeChunk(chunkId = "code_general_logic", subject = sub, chapter = ch, topic = top, content = "$p1\n\n$p2"))
            return LocalAiResponse(p1, p2, matchedSubject = sub, matchedChapter = ch, matchedTopic = top, confidenceScore = 99.0)
        }

        return null
    }

    /**
     * Smart Code & Query Helper: Parses raw Python code or SQL queries and produces
     * step-by-step logic breakdown, algorithmic time & space complexity, and placement interview edge cases.
     */
    fun analyzeCodeOrQuerySnippet(rawCode: String): CodeSnippetAnalysis? {
        val trimmed = rawCode.trim()
        if (trimmed.length < 10) return null

        val lower = trimmed.lowercase(Locale.ROOT)

        // Ensure this is not a general theoretical question asking "what is a select query"
        val isQuestion = lower.startsWith("what is") || lower.startsWith("explain") ||
                lower.startsWith("tell me about") || lower.startsWith("define") ||
                lower.startsWith("how does") || lower.startsWith("why is") ||
                lower.startsWith("difference between")
        if (isQuestion) return null

        // 1. Detect SQL Query Snippets
        val sqlPattern = Regex("(?i)\\b(SELECT\\s+[\\s\\S]*?\\s+FROM|INSERT\\s+INTO|UPDATE\\s+[a-zA-Z0-9_]+\\s+SET|DELETE\\s+FROM|CREATE\\s+TABLE)\\b")
        if (sqlPattern.containsMatchIn(trimmed)) {
            val hasJoin = lower.contains("join")
            val hasGroupBy = lower.contains("group by")
            val hasHaving = lower.contains("having")
            val hasOrderBy = lower.contains("order by")
            val hasWhere = lower.contains("where")

            val breakdown = buildString {
                appendLine("1. **Operation & Target Table:** Executes structured relational operation against source tables.")
                if (hasJoin) {
                    appendLine("2. **Join Strategy:** Combines records across multiple tables based on foreign key/relational predicates.")
                }
                if (hasWhere) {
                    appendLine("3. **Row Filtering (WHERE):** Filters row partitions before grouping or projection.")
                }
                if (hasGroupBy) {
                    appendLine("4. **Aggregation (GROUP BY):** Groups matched rows into summary buckets applying aggregate metrics.")
                }
                if (hasHaving) {
                    appendLine("5. **Post-Aggregation Filter (HAVING):** Prunes aggregated groups based on summary thresholds.")
                }
                if (hasOrderBy) {
                    appendLine("6. **Projection & Sorting (ORDER BY):** Emits final selected attributes ordered by designated columns.")
                }
            }.trim()

            val timeComp = if (hasJoin && !hasWhere) {
                "O(M * N) worst-case without indexes (Hash/Merge join); O(M + N) with indexed join keys."
            } else if (hasOrderBy && hasGroupBy) {
                "O(N log N) due to filesort / temporary table sorting."
            } else if (hasWhere) {
                "O(log N) for B-Tree index range scans; O(N) for full table scans."
            } else {
                "O(N) sequential table scan over matching records."
            }

            val spaceComp = if (hasGroupBy || hasOrderBy || hasJoin) {
                "O(K) auxiliary buffer memory for hash aggregation tables and sorting buffers."
            } else {
                "O(1) streaming cursor memory."
            }

            val edgeCases = "• **NULL Semantics:** In SQL, `NULL = NULL` evaluates to `UNKNOWN`, causing unexpected row omission in INNER JOINs.\n" +
                    "• **Cartesian Explosion:** Missing or non-unique JOIN conditions will trigger an accidental CROSS JOIN producing excessive rows.\n" +
                    "• **WHERE vs ON in OUTER JOINs:** Placing filters in the WHERE clause instead of ON turns a LEFT JOIN into an INNER JOIN.\n" +
                    "• **Aggregation on Empty Sets:** `COUNT(*)` returns 0, whereas `SUM()` and `AVG()` return `NULL` when 0 rows match."

            return CodeSnippetAnalysis(
                language = "SQL Query",
                logicBreakdown = breakdown,
                timeComplexity = timeComp,
                spaceComplexity = spaceComp,
                interviewEdgeCases = edgeCases
            )
        }

        // 2. Detect Python Snippets
        val hasPythonMarker = Regex("""(?m)(^\s*def\s+\w+\s*\(|^\s*class\s+\w+|^\s*for\s+\w+\s+in\s+|^\s*while\s+.*?:|^\s*if\s+.*?:|^\s*try\s*:|^\s*except[\s:]|^\s*with\s+open\s*\(|\[\s*\w+\s+for\s+\w+\s+in\s+)""").containsMatchIn(trimmed) ||
                (trimmed.contains(" = [") || trimmed.contains(" = {")) && trimmed.lines().size >= 2 ||
                (trimmed.lines().size >= 2 && trimmed.contains(":") && (lower.contains("return ") || lower.contains("def ") || lower.contains("print(")))

        if (hasPythonMarker && !trimmed.contains("SELECT", ignoreCase = true)) {
            val hasNestedLoops = Regex("(?s)for\\s+.*?:.*for\\s+.*?:").containsMatchIn(trimmed) ||
                    Regex("(?s)while\\s+.*?:.*while\\s+.*?:").containsMatchIn(trimmed)
            val hasSingleLoop = lower.contains("for ") || lower.contains("while ")
            val hasRecursion = lower.contains("def ") && Regex("def\\s+(\\w+)[\\s\\S]*?\\1\\s*\\(").containsMatchIn(trimmed)
            val hasSorting = lower.contains(".sort(") || lower.contains("sorted(")
            val hasDictOrSet = lower.contains("dict(") || lower.contains("set(") || lower.contains("{") || lower.contains(".get(")

            val breakdown = buildString {
                appendLine("1. **Declaration & Input Handling:** Prepares variables and validates function/block arguments.")
                if (hasSingleLoop || hasNestedLoops) {
                    appendLine("2. **Iterative Traversal:** Loops through sequence elements maintaining state counters or pointers.")
                }
                if (hasDictOrSet) {
                    appendLine("3. **Hashing & Fast Lookup:** Utilizes hash table operations for O(1) average lookup/insert.")
                }
                if (hasRecursion) {
                    appendLine("4. **Recursive Call Stack:** Breaks problem down into smaller self-similar subproblems with base cases.")
                }
                if (lower.contains("return ") || lower.contains("yield ")) {
                    appendLine("5. **Result Emission:** Returns calculated result or yields generator stream to caller.")
                }
            }.trim()

            val timeComp = when {
                hasNestedLoops -> "O(N²) quadratic time due to nested loop iteration over data."
                hasSorting -> "O(N log N) using Python's Timsort algorithm."
                hasRecursion -> "O(2ⁿ) if un-memoized tree recursion; O(N) with dynamic programming / memoization."
                hasSingleLoop -> "O(N) linear time passing through the collection once."
                else -> "O(1) constant time execution."
            }

            val spaceComp = when {
                hasRecursion -> "O(D) call stack frame space, where D is maximum recursion depth."
                hasDictOrSet || lower.contains(".append(") || lower.contains("[x for") -> "O(N) auxiliary space storing unique keys/elements."
                else -> "O(1) auxiliary space modifying or evaluating variables in-place."
            }

            val edgeCases = "• **Empty / None Inputs:** Check for `if not data: return ...` before accessing index 0 to avoid `IndexError`.\n" +
                    "• **Default Mutable Argument Anti-Pattern:** Avoid `def func(lst=[])`; default lists persist mutations across calls.\n" +
                    "• **Integer Division & Rounding:** Python 3 `/` returns float; use `//` for integer truncation in placement math.\n" +
                    "• **Off-by-One in Ranges:** Remember `range(start, end)` is exclusive of `end`."

            return CodeSnippetAnalysis(
                language = "Python Code",
                logicBreakdown = breakdown,
                timeComplexity = timeComp,
                spaceComplexity = spaceComp,
                interviewEdgeCases = edgeCases
            )
        }

        return null
    }

    private fun isDoubtAssistanceQuery(normalized: String): Boolean {
        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.any { it == "doubt" || it == "doubts" }) return true
        if (normalized.contains("doubt")) return true

        if (doubtPhrases.contains(normalized)) return true
        for (phrase in doubtPhrases) {
            if (phrase.length >= 8 && normalized.contains(phrase)) return true
        }

        if (words.contains("confused") && words.size <= 4) {
            return true
        }

        return false
    }

    private fun buildDoubtAssistanceResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = "💡 **SYNAPSE AI Doubt Resolution Tutor**\n\nI am ready to help you resolve any doubt across all your university subjects! Whether you are stuck on a difficult mathematical derivation, an algorithm problem, a physics law, or a complex engineering theory, I will break it down step-by-step.",
            paragraph2 = "⚡ **How We Can Solve Your Doubts:**\n" +
                    "• **Ask Direct Concepts:** Type or speak any concept (e.g. *\"Explain Eigenvalues and Eigenvectors\"*, *\"What is Backpropagation in Neural Networks?\"*, or *\"How does Dijkstra's Algorithm work?\"*)\n" +
                    "• **Step-by-Step Derivations:** Ask *\"How to solve...\"* or *\"Give me a worked example\"* for hands-on problem breakdown.\n" +
                    "• **High-Yield Exam Prep:** Ask *\"Summarize key exam takeaways for Chapter 3\"* to get concise smart notes.\n\n" +
                    "Which subject or chapter are you currently studying? Tell me your question or specific topic, and we'll break it down together!",
            confidenceScore = 98.0,
            isGreeting = false
        )
    }

    private fun isAddSubjectInquiry(normalized: String): Boolean {
        val hasAddSubject = normalized.contains("add subject") || normalized.contains("add a subject") ||
                normalized.contains("custom subject") || normalized.contains("add syllabus")
        val hasHelpOrExplain = normalized.contains("will you help") || normalized.contains("can you help") ||
                normalized.contains("help in that") || normalized.contains("help me") ||
                normalized.contains("support") || normalized.contains("explain") ||
                normalized.contains("teach") || normalized.contains("if i add") ||
                normalized.contains("also")
        if (hasAddSubject && hasHelpOrExplain) return true
        if (normalized.contains("if i add a subject") || normalized.contains("if i add subject")) return true
        return false
    }

    private fun buildAddSubjectInquiryResponse(): LocalAiResponse {
        val name = getEffectiveUserName().ifBlank { "there" }
        return LocalAiResponse(
            paragraph1 = "Yes, $name! Any custom subject or syllabus you create in **Add Subject** is saved directly to your learning space, and I will immediately help explain its topics, generate smart notes, and create practice quizzes for it.",
            paragraph2 = "",
            confidenceScore = 98.0,
            isGreeting = false
        )
    }

    private fun isSubjectCatalogQuery(normalized: String): Boolean {
        if (subjectCatalogPhrases.contains(normalized)) return true
        for (phrase in subjectCatalogPhrases) {
            if (phrase.length >= 8 && normalized.contains(phrase)) return true
        }

        val hasSubjectTerm = normalized.contains("subject") || normalized.contains("track") || normalized.contains("course")
        val hasInquiryTerm = normalized.contains("what") || normalized.contains("which") ||
                normalized.contains("list") || normalized.contains("show") ||
                normalized.contains("available") || normalized.contains("you have") ||
                normalized.contains("do you have") || normalized.contains("have right now") ||
                normalized.contains("tell me") || normalized.contains("how many") ||
                normalized.contains("all")
        if (hasSubjectTerm && hasInquiryTerm) return true

        return false
    }

    private fun buildSubjectCatalogResponse(): LocalAiResponse {
        val coreTracks = listOf(
            "Python & Coding Logic",
            "SQL & Database Management",
            "AI & Emerging Technologies",
            "Quantitative & Logical Aptitude",
            "Data Structures & Algorithms",
            "Java & Object-Oriented Programming",
            "Operating Systems & Computer Networks",
            "Android Development & Mobile Architecture"
        )
        val customTracks: List<String> = try {
            val repo = com.siamts.synapse.data.repository.SubjectCatalogRepository.getInstanceOrNull()
            repo?.getAddedSubjects()?.map { it.name }?.filter { it !in coreTracks } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val p1 = "📚 **SYNAPSE Placement & Career Tracks**\n\nI feature comprehensive career tracks curated for software engineering campus placements, technical assessments, and interview rounds:"
        val p2 = buildString {
            appendLine("⚡ **Core Tracks Available On-Device:**")
            coreTracks.forEachIndexed { idx, track ->
                appendLine("• **$track**")
            }
            if (customTracks.isNotEmpty()) {
                appendLine("\n*Custom Added Subjects in your Space:*")
                customTracks.forEach { ct ->
                    appendLine("• **$ct**")
                }
            }
            append("\n💡 You can also tap **+ Add Subject** on the Home screen anytime to create and master your own custom syllabus!")
        }

        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = p2,
            confidenceScore = 98.0,
            isTopicSuggestion = true,
            isGreeting = false
        )
    }

    fun parseNegationIntent(query: String): NegationIntentResult? {
        val lower = query.lowercase(Locale.ROOT)
        val hasNegation = lower.contains("don't want") || lower.contains("dont want") ||
                lower.contains("do not want") || lower.contains("not ") || lower.contains("no ") ||
                lower.contains("don't start") || lower.contains("dont start") || lower.contains("skip") ||
                lower.contains("instead of")
        if (!hasNegation) return null

        val isQuiz = lower.contains("quiz") || lower.contains("test") || lower.contains("questions") || lower.contains("mcq")

        val subjects = listOf(
            Triple("101", "Python & Coding Logic", listOf("python", "coding logic", "py")),
            Triple("102", "SQL & Database Management", listOf("sql", "database", "dbms", "rdbms")),
            Triple("103", "AI & Modern Tech Concepts", listOf("ai", "artificial intelligence", "modern tech", "genai", "llm", "machine learning", "ml")),
            Triple("104", "Aptitude & Interview Prep", listOf("aptitude", "quant", "quantitative", "reasoning", "logical", "interview prep")),
            Triple("105", "Data Structures & Algorithms", listOf("dsa", "data structures", "algorithms")),
            Triple("106", "Java & OOPs Mastery", listOf("java", "oops")),
            Triple("107", "OS & Computer Networks", listOf("os", "cn", "operating system", "networks", "networking")),
            Triple("108", "Android & App Architecture", listOf("android", "compose", "app dev"))
        )

        val parts = lower.split(Regex("(?:,|\\bbut\\b|\\binstead\\b|\\brather\\b|\\bi want\\b|\\bgive me\\b|\\bstart\\b|\\bswitch to\\b)"))
        val negatedIds = mutableListOf<String>()
        var posId: String? = null
        var posName: String? = null

        for (part in parts) {
            val p = part.trim()
            val isPartNegated = p.contains("don't") || p.contains("dont") || p.contains("not") || p.contains("no") || p.contains("skip")
            for ((id, name, kws) in subjects) {
                if (kws.any { p.contains(it) }) {
                    if (isPartNegated) {
                        negatedIds.add(id)
                    } else if (posId == null) {
                        posId = id
                        posName = name
                    }
                }
            }
        }

        if (posId != null && negatedIds.contains(posId)) {
            negatedIds.remove(posId)
        }

        if (negatedIds.isEmpty() && posId == null) return null

        return NegationIntentResult(
            isQuizIntent = isQuiz,
            positiveSubjectId = posId,
            positiveSubjectName = posName,
            negatedSubjectIds = negatedIds
        )
    }

    private fun isHowItWorksQuery(normalized: String): Boolean {
        if (howItWorksPhrases.contains(normalized)) return true
        for (phrase in howItWorksPhrases) {
            if (phrase.length >= 8 && normalized.contains(phrase)) return true
        }

        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.contains("how") && words.contains("should") && (words.contains("work") || words.contains("operate"))) {
            return true
        }

        return false
    }

    private fun buildHowItWorksResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = "⚙️ **How SYNAPSE AI Works & How to Study With It**\n\nSYNAPSE AI is built as your complete intelligent academic and placement preparation companion, providing fast on-device responses, interactive in-chat quizzes, and automated smart notes.",
            paragraph2 = "⚡ **Key Capabilities & Workflow:**\n" +
                    "1. 🧠 **Fast SLM + Semantic RAG**: Generates clear, verified concept explanations, formulas, code snippets, and interview breakdowns with zero hallucinations.\n" +
                    "2. 🎙️ **Live Voice Assistant**: Talk naturally to ask questions hands-free; our speech recognizer listens patiently and replies in a natural voice.\n" +
                    "3. 📝 **AI Smart Notes**: Automatically summarizes concepts into key definitions, core principles, and high-yield interview takeaways.\n" +
                    "4. 🎯 **Interactive In-Chat Quizzes**: Test your understanding with chapter-level practice questions, instant answer scoring, and explanations right inside the chat.\n" +
                    "5. 🔄 **Hybrid Backend Sync**: All your learning progress, completed chapters, notes, and quiz scores synchronize seamlessly between local storage and the database.\n\n" +
                    "To begin, select a track from the home screen, or simply type or speak your questions right here!",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private fun isGratitudeQuery(normalized: String): Boolean {
        if (gratitudePhrases.contains(normalized) || gratitudeWords.contains(normalized)) {
            return true
        }

        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.isNotEmpty() && words.size <= 4) {
            if (words.any { it in setOf("thanks", "thank", "thx", "tq") }) return true
            if (words.all { it in gratitudeWords }) return true
            if (normalized.startsWith("thank you") || normalized.startsWith("thank u") || normalized.startsWith("thanks")) return true
            if (normalized == "got it" || normalized.startsWith("got it")) return true
        }

        return false
    }

    private fun buildGratitudeResponse(): LocalAiResponse {
        return LocalAiResponse(
            paragraph1 = "You're very welcome! Let me know whenever you want to dive into another topic, formula, or practice question.",
            paragraph2 = "",
            confidenceScore = 100.0,
            isGreeting = false
        )
    }

    private fun isGreetingQuery(normalized: String): Boolean {
        val questionStarters = setOf("what", "who", "how", "why", "when", "where", "which", "explain", "define")
        val words = normalized.split(" ").filter { it.isNotBlank() }
        if (words.isNotEmpty() && words.first() in questionStarters) {
            return false
        }
        val repeatedGreetingRegex = Regex(
            """^(?:hi+|hey+|he+y+|he+l+o+|yo+|su+p+|vanakkam|namaste|gm|gn|bro+|thala+)(?:\s+(?:there|synapse|ai|friend|buddy|tutor|bro|thala))?$""",
            RegexOption.IGNORE_CASE
        )
        if (repeatedGreetingRegex.matches(normalized)) {
            return true
        }
        if (greetingWords.contains(normalized) || greetingPhrases.contains(normalized)) {
            return true
        }

        if (words.size in 1..3) {
            if (words.first() in greetingWords) return true
            if (words.any { it in greetingWords } && words.any { it in setOf("there", "synapse", "ai", "friend", "buddy", "tutor") }) {
                return true
            }
            for (gp in greetingPhrases) {
                if (normalized.contains(gp)) return true
            }
        }

        return false
    }

    private fun buildGreetingResponse(normalized: String): LocalAiResponse {
        val replyText = when {
            normalized == "gn" || normalized.contains("good night") ->
                "Good night! Rest well and keep learning tomorrow."
            normalized.contains("good morning") || normalized == "gm" ->
                "Good morning! Ready to learn something exciting today? What subject are we tackling?"
            normalized.contains("good afternoon") ->
                "Good afternoon! Hope you're having a productive day. What subject shall we explore?"
            normalized.contains("good evening") ->
                "Good evening! Let's do some focused study tonight. What can I help you understand?"
            normalized.contains("namaste") ->
                "Namaste! 🙏 How can I help you with your placement prep today?"
            normalized == "hi" || normalized == "hello" || normalized == "hey" || normalized == "vanakkam" ->
                "Hello! 👋 How can I help you with your placement prep today?"
            else ->
                "Hey! 👋 I'm doing great and ready to help—what would you like to study, code, or chat about today?"
        }

        return LocalAiResponse(
            paragraph1 = replyText,
            paragraph2 = "",
            isGreeting = true,
            confidenceScore = 100.0
        )
    }

    private fun isFollowUpQuery(lowerQuery: String): Boolean {
        val cleaned = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), "").trim()
        if (cleaned.contains("no example") || cleaned.contains("without example") ||
            cleaned.contains("no formula") || cleaned.contains("without formula") ||
            cleaned.contains("no need") || cleaned.contains("dont use") || cleaned.contains("no emoji")) {
            return false
        }
        if (isShortenQuery(cleaned)) return true
        if (isSimplerQuery(cleaned)) return true
        if (isElaborationQuery(cleaned)) return true
        if (examplePrompts.any { cleaned.contains(it) }) return true
        if (elaboratePrompts.any { cleaned.contains(it) }) return true
        if (solvePrompts.any { cleaned.contains(it) }) return true
        if (cleaned.contains("interview") || cleaned.contains("interview questions") || cleaned.contains("questions on this") || cleaned.contains("interview q")) return true
        if (cleaned == "why" || cleaned.startsWith("why ") || cleaned.contains("why does") || cleaned.contains("reason")) return true
        if (cleaned.contains("give example") || cleaned.contains("example") || cleaned.contains("code example")) return true

        val words = cleaned.split("\\s+".toRegex())
        if (words.size <= 5 && words.any { it in setOf("it", "its", "this", "that", "these", "those", "roots", "solve", "why", "short", "details", "example") }) {
            return true
        }

        return false
    }

    private fun buildContextAwareFollowUpResponse(
        lowerQuery: String,
        chunk: KnowledgeChunk
    ): LocalAiResponse {
        val cleaned = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), "").trim()

        if (isSimplerQuery(cleaned)) {
            val def = if (chunk.definition.isNotBlank()) chunk.definition.trim() else chunk.content.substringBefore(".").trim() + "."
            val p1 = "In simple terms: $def Think of this as the clearest, most straightforward way to understand it!"
            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = 98.0,
                isFollowUp = true
            )
        }

        if (isShortenQuery(cleaned) || cleaned.contains("short") || cleaned.contains("brief")) {
            return buildShortenedResponse(chunk)
        }

        if (isElaborationQuery(cleaned) || elaboratePrompts.any { cleaned.contains(it) } || cleaned == "elaborate" || cleaned.contains("details")) {
            return buildEducationalResponse(chunk, 100.0, isElaborated = true, isFollowUp = true)
        }

        if (cleaned.contains("interview") || cleaned.contains("interview question") || cleaned.contains("questions on this")) {
            val iq = generateInterviewQuestions(chunk)
            val tip = generatePlacementInterviewTip(chunk)
            return LocalAiResponse(
                paragraph1 = "* **Placement Interview Preparation** (${chunk.subject} · ${chunk.topic})\n\n$iq",
                paragraph2 = "* **Interviewer Evaluation Tip & Takeaway:**\n$tip",
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = 95.0,
                isFollowUp = true
            )
        }

        if (cleaned == "why" || cleaned.startsWith("why ") || cleaned.contains("why does") || cleaned.contains("reason")) {
            val rationale = generateEngineeringRationale(chunk)
            return LocalAiResponse(
                paragraph1 = "* **Engineering Rationale & Design Philosophy** (${chunk.subject} · ${chunk.topic})\n\n$rationale",
                paragraph2 = "* **Core Principle & Takeaway:**\nUnderstanding the architectural reasoning behind ${chunk.topic} differentiates junior coders from senior engineering talent.",
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = 95.0,
                isFollowUp = true
            )
        }

        val bulletPrefix = if (useEmojis) "📘 " else "* "
        val insightPrefix = if (useEmojis) "💡 " else "* "

        if (examplePrompts.any { cleaned.contains(it) } || (cleaned.contains("example") && !cleaned.contains("no example") && !cleaned.contains("without example"))) {
            val exampleText = if (chunk.workedExample.isNotBlank()) {
                chunk.workedExample
            } else {
                generateTopicExample(chunk)
            }
            return LocalAiResponse(
                paragraph1 = "${bulletPrefix}**Practical Example & Implementation** (${chunk.subject} · ${chunk.topic})\n\nHere is a real-world scenario illustrating **${chunk.topic}**:",
                paragraph2 = "$exampleText\n\n${insightPrefix}*Core Principle & Takeaway:* Derived from ${chunk.chapter} (${chunk.subject}).",
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = 95.0,
                isFollowUp = true
            )
        }

        if (solvePrompts.any { cleaned.contains(it) } || cleaned.contains("root") || cleaned.contains("solve")) {
            val stepGuide = generateSolveGuide(chunk)
            val formulaText = if (chunk.formulaOrCoreRule.isNotBlank()) chunk.formulaOrCoreRule else chunk.content.substringBefore(".")
            return LocalAiResponse(
                paragraph1 = "${bulletPrefix}**Method & Solving Steps** (${chunk.subject} · ${chunk.topic})\n\nHere is how to solve and evaluate problems for **${chunk.topic}**:",
                paragraph2 = "$stepGuide\n\n${insightPrefix}*Core Principle:* $formulaText.",
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = 90.0,
                isFollowUp = true
            )
        }

        return LocalAiResponse(
            paragraph1 = "${bulletPrefix}**In-Depth Breakdown** (${chunk.subject} · ${chunk.topic})\n\nExpanding further on **${chunk.topic}**:",
            paragraph2 = "${chunk.content.ifBlank { "${chunk.definition}\n\n${chunk.formulaOrCoreRule}" }}\n\n${insightPrefix}*Core Principle & Takeaway:* Mastering ${chunk.topic} connects directly to advanced applications in ${chunk.chapter}.",
            matchedSubject = chunk.subject,
            matchedChapter = chunk.chapter,
            matchedTopic = chunk.topic,
            confidenceScore = 90.0,
            isFollowUp = true
        )
    }

    fun generateRealLifeAnalogy(chunk: KnowledgeChunk): String {
        val sub = chunk.subject.lowercase(Locale.ROOT)
        val topic = chunk.topic.lowercase(Locale.ROOT)
        val chapter = chunk.chapter.lowercase(Locale.ROOT)

        return when {
            sub.contains("python") || sub.contains("coding") -> {
                when {
                    topic.contains("mutab") || chapter.contains("mutab") ->
                        "Think of an immutable object as an engraved metal plaque: once stamped, its text cannot change—to change it, you must forge an entirely new plaque. A mutable object is like a whiteboard where you can erase and rewrite items in-place without buying a new board."
                    topic.contains("gil") || chapter.contains("gil") || topic.contains("thread") ->
                        "Think of the GIL like a busy restaurant kitchen with four cooks but only one head chef's knife. Even with four cooks standing ready, only one can chop at any single moment, meaning CPU-heavy tasks must create separate standalone kitchens (multiprocessing) to chop simultaneously."
                    topic.contains("generator") || topic.contains("iterator") ->
                        "Think of a generator like a vending machine that dispenses a single snack only when a coin is inserted. A regular list is like hauling an entire grocery store into your living room before eating a single bite."
                    topic.contains("oop") || topic.contains("class") ->
                        "Think of a class as an architectural blueprint for a house, and an object as the physical brick-and-mortar house constructed from that blueprint. Multiple distinct houses can be built from one blueprint."
                    else ->
                        "Think of ${chunk.topic} like a specialized power tool in a software engineer's toolbox. Used in the right scenario, it minimizes boilerplate code and prevents unexpected runtime failures."
                }
            }
            sub.contains("sql") || sub.contains("database") -> {
                when {
                    topic.contains("join") || chapter.contains("join") ->
                        "Think of an INNER JOIN like comparing two class attendance sheets: only students whose names appear on BOTH sheets get marked present. A LEFT JOIN ensures every student on the primary sheet is listed, attaching extra info only if they also signed the second sheet."
                    topic.contains("index") || chapter.contains("index") ->
                        "Think of a database index like the alphabetized index at the back of a thick textbook. Instead of reading every page from 1 to 1000 (full table scan), you look up the keyword and jump directly to the target page."
                    topic.contains("acid") || topic.contains("transaction") ->
                        "Think of an ACID transaction like an ATM withdrawal: either the cash comes out and your account deducts together, or the entire transaction aborts cleanly—your money is never left in an inconsistent half-way state."
                    topic.contains("group") || topic.contains("aggregat") ->
                        "Think of GROUP BY like sorting a box of mixed fruits into separate baskets by fruit type, then weighing each basket individually with an aggregate scale."
                    else ->
                        "Think of ${chunk.topic} like the structural foundation of a high-rise building. It enforces data consistency and prevents catastrophic collapses during high-traffic load."
                }
            }
            sub.contains("ai") || sub.contains("tech") || sub.contains("concept") -> {
                when {
                    topic.contains("rag") || chapter.contains("rag") ->
                        "Think of RAG like giving an intelligent student an open-book library during a difficult final exam. Instead of relying solely on memorized intuition, the AI searches authoritative reference books in real-time before composing its answer."
                    topic.contains("neural") || topic.contains("deep learning") || topic.contains("gradient") ->
                        "Think of training a neural network like tuning a complex sound board with hundreds of knobs. When the music sounds distorted (high loss), you gently nudge each knob in the direction that makes the sound clearer (backpropagation)."
                    topic.contains("transformer") || topic.contains("attention") ->
                        "Think of attention mechanisms like a highlighter pen while reading a dense contract. Rather than treating every single word equally, the reader highlights and cross-references only the key contractual clauses."
                    else ->
                        "Think of ${chunk.topic} like an automated smart assistant that learns statistical patterns from millions of past observations to make accurate real-time predictions."
                }
            }
            sub.contains("aptitude") || sub.contains("interview") -> {
                when {
                    topic.contains("speed") || topic.contains("distance") || topic.contains("train") ->
                        "Think of relative speed like walking on an airport moving walkway. If you walk forward along with the walkway, your speeds add up; if you try walking backwards against it, your net speed is the difference."
                    topic.contains("work") || topic.contains("time") ->
                        "Think of work problems in terms of baking cookies. If Person A bakes 5 cookies an hour and Person B bakes 4 cookies an hour, their combined oven produces 9 cookies every hour."
                    topic.contains("probability") ->
                        "Think of probability like rolling a fair die: having 1 winning face out of 6 possibilities gives you an exact quantifiable 1-in-6 chance of success."
                    else ->
                        "Think of ${chunk.topic} like finding a mathematical shortcut through a maze: applying the fundamental formula allows you to bypass tedious trial-and-error arithmetic."
                }
            }
            else -> {
                "Think of ${chunk.topic} as a foundational building block in ${chunk.subject}. Just as a master blueprint specifies tolerances and constraints before assembly, understanding this principle ensures reliable system performance."
            }
        }
    }

    fun generatePlacementInterviewTip(chunk: KnowledgeChunk): String {
        val sub = chunk.subject.lowercase(Locale.ROOT)
        val topic = chunk.topic.lowercase(Locale.ROOT)
        val chapter = chunk.chapter.lowercase(Locale.ROOT)

        return when {
            sub.contains("python") || sub.contains("coding") -> {
                when {
                    topic.contains("mutab") || chapter.contains("mutab") ->
                        "Placement rounds often test mutating a list while iterating over it (which skips elements) and using mutable default arguments in functions (`def foo(a=[])`). Always explain why dict keys must be immutable and hashable."
                    topic.contains("gil") || chapter.contains("gil") || topic.contains("thread") ->
                        "Interviewers will ask: 'Does multi-threading speed up CPU-bound tasks in Python?' The definitive answer is NO due to the GIL; explain when to switch to `multiprocessing` or asynchronous I/O (`asyncio`)."
                    topic.contains("generator") || topic.contains("iterator") ->
                        "Emphasize the difference between eager evaluation (lists consuming O(N) memory immediately) versus lazy evaluation (generators yielding values one-by-one with O(1) auxiliary memory)."
                    else ->
                        "Always state both Time and Space complexity before writing code. Identify potential boundary conditions like empty inputs, single-element arrays, and negative values."
                }
            }
            sub.contains("sql") || sub.contains("database") -> {
                when {
                    topic.contains("join") || chapter.contains("join") ->
                        "A classic interview trap is asking the difference between `ON` and `WHERE` conditions in `LEFT JOIN`. Remember: filtering the right table in `WHERE` turns the query into an `INNER JOIN` by discarding NULL rows!"
                    topic.contains("index") || chapter.contains("index") ->
                        "Be ready to explain 'Sargable queries'. Applying functions on indexed columns (e.g. `WHERE YEAR(created_at) = 2024`) invalidates B-Tree index lookups and causes slow full-table scans."
                    topic.contains("acid") || topic.contains("transaction") ->
                        "Expect questions on transaction isolation levels (Read Uncommitted, Read Committed, Repeatable Read, Serializable) and how they mitigate dirty reads, non-repeatable reads, and phantom reads."
                    topic.contains("group") || topic.contains("having") ->
                        "Remember: `WHERE` filters rows BEFORE grouping occurs, whereas `HAVING` filters aggregated groups AFTER `GROUP BY` calculation."
                    else ->
                        "Relational schema questions frequently evaluate normal forms (1NF, 2NF, 3NF, BCNF) and when deliberate denormalization is acceptable for read-heavy reporting systems."
                }
            }
            sub.contains("ai") || sub.contains("tech") || sub.contains("concept") -> {
                when {
                    topic.contains("rag") || chapter.contains("rag") ->
                        "Interviewers test chunking strategies (fixed size vs semantic splitting), choice of vector distance metrics (cosine similarity vs dot product vs euclidean), and reranking methods to prevent hallucination."
                    topic.contains("neural") || topic.contains("deep learning") || topic.contains("gradient") ->
                        "Be prepared to explain the vanishing and exploding gradient problem, and how activation functions like ReLU and architectural innovations like residual skip connections solve it."
                    topic.contains("overfitting") || topic.contains("regularization") ->
                        "Highlight techniques to prevent overfitting: Dropout, L1/L2 weight regularization, Early Stopping, and Data Augmentation."
                    else ->
                        "Focus on balancing model accuracy with deployment latency and memory footprint—companies look for engineers who understand production trade-offs."
                }
            }
            sub.contains("aptitude") || sub.contains("interview") -> {
                when {
                    topic.contains("speed") || topic.contains("distance") || topic.contains("train") ->
                        "Unit conversion is the #1 student trap! Always convert km/h to m/s by multiplying by 5/18 (or m/s to km/h by multiplying by 18/5) before solving."
                    topic.contains("work") || topic.contains("time") ->
                        "Use the LCM method to assume a total units of work. It eliminates messy fractions and lets you calculate integer daily efficiencies in seconds."
                    topic.contains("percentage") || topic.contains("profit") ->
                        "Use successive percentage change formula: a + b + (ab/100) to solve successive discounts or double percentage alterations instantly."
                    else ->
                        "Apply answer elimination: inspect unit digits, test divisibility rules, and eliminate absurd options first to solve questions in under 45 seconds."
                }
            }
            else -> {
                "Interviewers look for candidates who explain both the 'how' and the 'why'—always state time complexity, potential failure edge cases, and practical engineering trade-offs."
            }
        }
    }

    fun generateInterviewQuestions(chunk: KnowledgeChunk): String {
        val sub = chunk.subject
        val topic = chunk.topic
        return buildString {
            appendLine("• **Q1 (Core Mechanics & Theory):** How would you explain the internal mechanism of **$topic** to a junior developer, and what core technical problem does it solve in $sub?")
            appendLine()
            appendLine("• **Q2 (Edge Cases & Failure Scenarios):** In high-concurrency production systems, what are the most dangerous edge cases, performance bottlenecks, or failure modes associated with **$topic**, and how do you safeguard against them?")
            appendLine()
            append("• **Q3 (System Design & Tradeoffs):** When evaluating alternative engineering solutions, under what specific architectural conditions would you choose NOT to implement **$topic**?")
        }
    }

    fun generateEngineeringRationale(chunk: KnowledgeChunk): String {
        val sub = chunk.subject
        val topic = chunk.topic
        return buildString {
            appendLine("• **The Engineering Motivation:** Modern software systems demand predictable performance, data integrity, and resource bounds. **$topic** was designed to eliminate non-deterministic race conditions and minimize operational latency in $sub.")
            appendLine()
            appendLine("• **Architectural Trade-Offs:** Every engineering abstraction incurs a cost. While **$topic** provides structural safety and consistency, it requires strict adherence to invariant contracts and consumes auxiliary operational resources.")
            appendLine()
            append("• **Real-World Impact at Scale:** Without **$topic**, distributed production workloads risk catastrophic cascading failures, deadlocks, and silent data corruption under heavy concurrent traffic.")
        }
    }

    private fun generateTopicExample(chunk: KnowledgeChunk): String {
        val sub = chunk.subject.lowercase(Locale.ROOT)
        val topic = chunk.topic.lowercase(Locale.ROOT)
        val chapter = chunk.chapter.lowercase(Locale.ROOT)

        return when {
            sub.contains("python") || sub.contains("coding") -> {
                when {
                    topic.contains("mutab") || chapter.contains("mutab") || topic.contains("memory") -> {
                        "```python\n# Immutable int & tuple vs Mutable list\na = [1, 2, 3]\nb = a\nb.append(4)  # Modifies in-place: id(a) == id(b)\nprint(a)      # Output: [1, 2, 3, 4]\n\nx = (1, 2)\n# x[0] = 9   # Raises TypeError: 'tuple' object does not support item assignment\n```"
                    }
                    topic.contains("gil") || chapter.contains("gil") || topic.contains("thread") -> {
                        "```python\nimport multiprocessing as mp\n\ndef heavy_computation(n):\n    return sum(i * i for i in range(n))\n\nif __name__ == '__main__':\n    with mp.Pool(processes=4) as pool:\n        results = pool.map(heavy_computation, [1000000] * 4)\n    print('Parallel CPU-bound execution completed bypassing GIL!')\n```"
                    }
                    topic.contains("generator") || topic.contains("iterator") -> {
                        "```python\ndef fibonacci_gen(limit):\n    a, b = 0, 1\n    while a < limit:\n        yield a\n        a, b = b, a + b\n\nfor num in fibonacci_gen(50):\n    print(num, end=' ')  # Memory-efficient O(1) auxiliary space streaming\n```"
                    }
                    else -> {
                        "```python\n# Practical Placement Logic Example\ndef solve_two_sum(nums, target):\n    seen = {}\n    for i, num in enumerate(nums):\n        diff = target - num\n        if diff in seen:\n            return [seen[diff], i]\n        seen[num] = i\n    return []\n# O(N) Time and O(N) Space hash map optimization\n```"
                    }
                }
            }
            sub.contains("sql") || sub.contains("database") -> {
                when {
                    topic.contains("join") || chapter.contains("join") -> {
                        "```sql\n-- Retrieve students with their enrolled courses (including students with no courses)\nSELECT s.student_id, s.name, c.course_title\nFROM students s\nLEFT JOIN enrollments e ON s.student_id = e.student_id\nLEFT JOIN courses c ON e.course_id = c.course_id\nWHERE s.active_status = 1;\n```"
                    }
                    topic.contains("group") || topic.contains("aggregat") || topic.contains("having") -> {
                        "```sql\n-- Find departments with average salary exceeding $85,000\nSELECT department_id, COUNT(*) AS employee_count, ROUND(AVG(salary), 2) AS avg_salary\nFROM employees\nGROUP BY department_id\nHAVING AVG(salary) > 85000\nORDER BY avg_salary DESC;\n```"
                    }
                    topic.contains("index") || chapter.contains("index") -> {
                        "```sql\n-- Create composite B-Tree index to avoid full table scans\nCREATE INDEX idx_user_orders ON orders (user_id, order_date DESC);\n-- Explain query execution plan\nEXPLAIN SELECT * FROM orders WHERE user_id = 1042 ORDER BY order_date DESC LIMIT 10;\n```"
                    }
                    else -> {
                        "```sql\n-- High-performance transactional query with ACID safety\nSTART TRANSACTION;\nUPDATE accounts SET balance = balance - 500 WHERE account_id = 101;\nUPDATE accounts SET balance = balance + 500 WHERE account_id = 102;\nCOMMIT;\n```"
                    }
                }
            }
            sub.contains("ai") || sub.contains("tech") || sub.contains("concept") -> {
                when {
                    topic.contains("rag") || chapter.contains("rag") -> {
                        "In an enterprise RAG pipeline: A user queries 'What is the refund policy?'. The vector embedding is computed, top-3 matching chunks from the policy PDF are retrieved via cosine similarity in Pinecone, and injected into the prompt: 'Context: [chunks] Question: [query] Answer based on context only.'"
                    }
                    topic.contains("loss") || topic.contains("gradient") || topic.contains("backprop") -> {
                        "In training a classification model: Cross-entropy loss measures deviation from ground truth. The optimizer calculates partial derivatives ∂L/∂w for each weight layer via the chain rule and updates weights: w = w - η * ∇L."
                    }
                    else -> {
                        "In self-attention mechanisms, input tokens are mapped into Query (Q), Key (K), and Value (V) matrices. Attention weights are computed via Softmax(Q·Kᵀ / √dₖ)·V, allowing the network to weight contextual importance across the entire sequence in parallel."
                    }
                }
            }
            sub.contains("aptitude") || sub.contains("interview") -> {
                when {
                    topic.contains("speed") || topic.contains("distance") || topic.contains("train") -> {
                        "A 150m long train travels at 54 km/h (54 × 5/18 = 15 m/s). To cross a 250m long platform, total distance = 150 + 250 = 400m. Time = Distance / Speed = 400 / 15 = 26.67 seconds."
                    }
                    topic.contains("work") || topic.contains("time") -> {
                        "Person A can finish a project in 12 days; Person B in 15 days. Total work (LCM of 12 & 15) = 60 units. A's efficiency = 5 units/day, B's efficiency = 4 units/day. Working together = 5 + 4 = 9 units/day. Time required = 60 / 9 = 6.67 days."
                    }
                    topic.contains("profit") || topic.contains("loss") || topic.contains("percentage") -> {
                        "If an article is bought at \$400 and marked up by 30% (\$520), then sold with a 10% discount: Selling Price = 520 × 0.90 = \$468. Net Profit = 468 - 400 = \$68 (Net Profit % = 17%)."
                    }
                    else -> {
                        "Probability problem: Selecting 2 cards from a standard 52-card deck without replacement. Probability of getting 2 Aces = (4/52) × (3/51) = 1/221."
                    }
                }
            }
            sub.contains("mathematics") -> {
                if (chunk.chapter.contains("Quadratic", ignoreCase = true)) {
                    "Consider a projectile trajectory: h(t) = -5t² + 20t. Setting height to ground (h(t) = 0) yields -5t(t - 4) = 0. Roots are t = 0 (launch) and t = 4s (impact). The quadratic formula allows calculating the exact flight duration and apex height."
                } else {
                    "In calculus, if a car's displacement is s(t) = 3t² + 4t meters, the instantaneous velocity is the derivative v(t) = s'(t) = 6t + 4 m/s. At t = 2s, velocity equals 16 m/s."
                }
            }
            sub.contains("computer science") -> {
                if (chunk.chapter.contains("Algorithms", ignoreCase = true)) {
                    "Searching for target 42 in sorted array [10, 20, 30, 42, 50, 70]: Binary search inspects midpoint 30 < 42, narrows to right half [42, 50, 70], checks 42 = 42! Located in 2 comparisons instead of scanning 4 elements linearly."
                } else {
                    "A browser's 'Back' and 'Forward' buttons use two Stacks (LIFO). When you click Back, the current URL pushes onto the Forward stack and pops from the Back stack in O(1) constant time."
                }
            }
            sub.contains("data science") -> {
                "When predicting house prices, if a linear regression model predicts \$300,000 for a house actually selling at \$320,000, residual error is \$20,000. Evaluating over test sets using RMSE or R² validates real-world generalization."
            }
            sub.contains("artificial intelligence") -> {
                "In computer vision, an image of handwritten digit '8' is fed into neural layers. Gradient descent computes cross-entropy loss against true label and updates weights backwards via backpropagation so the network learns edge and loop detectors."
            }
            sub.contains("physics") -> {
                "Applying Newton's second law F = ma: Accelerating a 1,200 kg car at 2.5 m/s² requires net horizontal engine force F = 1,200 × 2.5 = 3,000 Newtons."
            }
            sub.contains("chemistry") -> {
                "Neutralizing stomach acid (HCl) with antacid magnesium hydroxide Mg(OH)₂: 2 HCl + Mg(OH)₂ → MgCl₂ + 2 H₂O. The hydronium and hydroxide ions combine into water, raising pH towards neutrality."
            }
            sub.contains("biology") -> {
                "In human respiration, hemoglobin binds four O₂ molecules in pulmonary capillaries and releases them in oxygen-depleted peripheral muscle tissues via allosteric cooperative binding."
            }
            sub.contains("world history") || sub.contains("history") -> {
                "The Industrial Revolution led to steam locomotives, enabling transport of raw coal from Welsh mines to Manchester manufacturing factories within hours instead of days."
            }
            else -> {
                "In practice, ${chunk.topic} is applied in ${chunk.subject} systems to model real-world phenomena accurately."
            }
        }
    }

    private fun generateSolveGuide(chunk: KnowledgeChunk): String {
        return "1. Identify the given variables and establish standard algebraic or scientific representations.\n" +
                "2. Apply the fundamental formula or mechanism for ${chunk.topic}.\n" +
                "3. Compute the target parameters and verify units and boundary conditions.\n" +
                "4. Interpret the physical or algorithmic meaning of the calculated result."
    }

    private fun tokenize(text: String): List<String> {
        return tokenCache.getOrPut(text) {
            val cleaned = text.replace(Regex("[^a-zA-Z0-9\\s]"), " ")
            cleaned.split("\\s+".toRegex())
                .map { it.trim() }
                .filter { it.length > 1 && !stopWords.contains(it) }
        }
    }

    private fun computeRelevanceScore(
        cleanQuery: String,
        tokens: List<String>,
        chunk: KnowledgeChunk
    ): Double {
        val isJoinChunk = chunk.chapter.contains("JOIN", ignoreCase = true) || chunk.topic.contains("JOIN", ignoreCase = true)
        if (isJoinChunk) {
            val hasSqlContext = cleanQuery.contains("sql") || cleanQuery.contains("database") ||
                    cleanQuery.contains("table") || cleanQuery.contains("query") ||
                    cleanQuery.contains("inner join") || cleanQuery.contains("left join") ||
                    cleanQuery.contains("right join") || cleanQuery.contains("cross join") ||
                    cleanQuery.contains("outer join") || cleanQuery.contains("join on")
            if (!hasSqlContext) return 0.0
            val falsePatterns = listOf("right now", "all right", "right here", "add subject", "join class", "join meeting")
            for (p in falsePatterns) {
                if (cleanQuery.contains(p) && !cleanQuery.contains("right join")) return 0.0
            }
        }

        var score = 0.0
        var matchedConceptTokens = 0

        // Filter and stem query tokens
        val validTokens = tokens
            .map { it.lowercase(Locale.ROOT).trim() }
            .filter { it.isNotBlank() && !stopWords.contains(it) }

        if (validTokens.isEmpty()) return 0.0

        val genericCodeQueryWords = setOf(
            "code", "codes", "program", "programs", "example", "examples", "snippet",
            "addition", "multiplication", "subtraction", "division", "multiply", "subtract", "divide", "sum", "write", "give"
        )
        val hasHttpDomainHint = cleanQuery.contains("http") || cleanQuery.contains("status") || cleanQuery.contains("auth") || cleanQuery.contains("header")
        val conceptTokens = validTokens.filter {
            !genericSubjectWords.contains(it) && (hasHttpDomainHint || !genericCodeQueryWords.contains(it))
        }
        val subjectTokens = validTokens.filter { genericSubjectWords.contains(it) }

        // Normalization & Stemming of Chunk Fields
        val normTopic = chunk.topic.lowercase(Locale.ROOT)
        val normChapter = chunk.chapter.lowercase(Locale.ROOT)
        val normSubject = chunk.subject.lowercase(Locale.ROOT)
        val normDef = chunk.definition.lowercase(Locale.ROOT)
        val normContent = chunk.content.lowercase(Locale.ROOT)
        val normFormula = chunk.formulaOrCoreRule.lowercase(Locale.ROOT)

        val titleRawTokens = (tokenize(normChapter) + tokenize(normTopic)).map { it.lowercase(Locale.ROOT) }
        val titleStems = titleRawTokens.map { stem(it) }.toSet()
        val titleWordsSet = titleRawTokens.toSet()

        val kwPhrases = chunk.keywords.map { it.lowercase(Locale.ROOT).trim() }.toSet()
        val kwWordSet = kwPhrases.flatMap { tokenize(it) }.map { it.lowercase(Locale.ROOT) }.toSet()
        val kwStems = kwWordSet.map { stem(it) }.toSet()

        val bodyRawTokens = (tokenize(normDef) + tokenize(normContent) + tokenize(normFormula)).map { it.lowercase(Locale.ROOT) }
        val bodyWordSet = bodyRawTokens.toSet()
        val bodyStems = bodyRawTokens.map { stem(it) }.toSet()

        // 1. Strict word-boundary & stem matching (no substring false positives like "go" -> "google")
        for (token in conceptTokens) {
            if (token.length < 2) continue
            val tokenStem = stem(token)
            var tokenMatched = false

            // Chapter Title / Topic Name Match: +15 points per matched word/stem
            val matchedTitle = titleWordsSet.contains(token) || titleStems.contains(tokenStem)
            if (matchedTitle) {
                score += 15.0
                tokenMatched = true
            }

            // Keywords / Tags Match: +10 points per matched keyword/word/stem
            val matchedKeyword = kwPhrases.contains(token) || kwPhrases.contains(tokenStem) ||
                    kwWordSet.contains(token) || kwStems.contains(tokenStem)
            if (matchedKeyword) {
                score += 10.0
                tokenMatched = true
            }

            // Definition / Content Body Match: +3 points per matched word/stem
            val matchedBody = bodyWordSet.contains(token) || bodyStems.contains(tokenStem)
            if (matchedBody) {
                score += 3.0
                tokenMatched = true
            }

            if (tokenMatched) {
                matchedConceptTokens++
            }
        }

        // Multi-word phrase bonus (whole word boundary check)
        for (kw in kwPhrases) {
            if (kw.length >= 4 && !genericSubjectWords.contains(kw) &&
                Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(cleanQuery)
            ) {
                score += 15.0
                matchedConceptTokens++
            }
        }
        if (normTopic.length >= 4 && cleanQuery.contains(normTopic)) {
            score += 20.0
            matchedConceptTokens++
        }

        // 2. Generic Subject Name Match (+1 point tie-breaker ONLY when combined with a concept match)
        if (matchedConceptTokens > 0) {
            val chunkSubjectStem = stem(normSubject)
            for (subToken in subjectTokens) {
                val subTokenStem = stem(subToken)
                if (normSubject == subToken || chunkSubjectStem == subTokenStem || normSubject.contains(subToken)) {
                    score += 1.0 // Tie-breaker only!
                    break
                }
            }
        } else if (conceptTokens.isEmpty() && subjectTokens.isNotEmpty()) {
            // If user only asked about subject with no concept (e.g. "physics"): modest base score
            for (subToken in subjectTokens) {
                if (normSubject.contains(subToken)) {
                    score += 5.0
                    break
                }
            }
        }

        return score
    }

    /**
     * Builds structured conceptual explanation with clear Definition, Formula / Core Principle, and Key Example.
     * Defaults to concise (3-5 lines max) unless elaboration is explicitly requested.
     */
    fun buildEducationalResponse(
        chunk: KnowledgeChunk,
        score: Double,
        isElaborated: Boolean = false,
        isFollowUp: Boolean = false
    ): LocalAiResponse {
        val definitionText = if (chunk.definition.isNotBlank()) {
            chunk.definition.trim()
        } else {
            val sentences = chunk.content.split(Regex("(?<=\\.)\\s+"))
            if (sentences.size > 2) sentences.take(2).joinToString(" ").trim() else sentences.take(1).joinToString(" ").trim()
        }

        val formulaText = if (chunk.formulaOrCoreRule.isNotBlank()) {
            chunk.formulaOrCoreRule.trim()
        } else {
            val sentences = chunk.content.split(Regex("(?<=\\.)\\s+"))
            if (sentences.size > 2) sentences.drop(2).joinToString(" ").trim() else "Applying ${chunk.topic} is fundamental to mastering ${chunk.subject}."
        }

        val exampleText = if (chunk.workedExample.isNotBlank()) {
            chunk.workedExample.trim()
        } else {
            generateTopicExample(chunk)
        }

        val analogyText = generateRealLifeAnalogy(chunk)
        val interviewTipText = generatePlacementInterviewTip(chunk)

        val bulletPrefix = if (useEmojis) "📘 " else "* "
        val formulaPrefix = if (useEmojis) "⚡ " else "* "
        val examplePrefix = if (useEmojis) "💡 " else "* "

        return if (isElaborated) {
            val p1 = if (useEmojis) {
                "### ${chunk.topic}\n" +
                "**In-Depth Breakdown: ${chunk.topic}** (${chunk.subject} · ${chunk.chapter})\n\n" +
                "**1. Theoretical Foundations & Mechanism:**\n" +
                "${chunk.content}\n\n" +
                "**2. Real-Life Analogy:**\n$analogyText" +
                (if (includeFormulas && formulaText.isNotBlank()) "\n\n**3. Mathematical Formulations & Derivations:**\n$formulaText" else "")
            } else {
                "* **In-Depth Breakdown: ${chunk.topic}** (${chunk.subject} · ${chunk.chapter})\n\n" +
                "* **Theoretical Foundations & Mechanism:**\n" +
                "${chunk.content}\n\n" +
                "* **Real-Life Analogy:**\n$analogyText" +
                (if (includeFormulas && formulaText.isNotBlank()) "\n\n* **Mathematical Formulations & Derivations:**\n$formulaText" else "")
            }

            val p2 = if (useEmojis) {
                buildString {
                    if (includeFormulas && formulaText.isNotBlank()) {
                        appendLine("#### ⚡ Formula / Core Principle")
                        appendLine(formulaText)
                        appendLine()
                    }
                    if (includeExamples && exampleText.isNotBlank()) {
                        appendLine("#### 💡 Key Example & Practical Takeaway")
                        appendLine(exampleText)
                    }
                }.trim()
            } else {
                buildString {
                    if (includeFormulas && formulaText.isNotBlank()) {
                        appendLine("* **Formula / Core Principle:** $formulaText")
                    }
                    if (includeExamples && exampleText.isNotBlank()) {
                        appendLine("* **Key Example & Practical Takeaway:** $exampleText")
                    }
                }.trim()
            }

            LocalAiResponse(
                paragraph1 = p1.trim(),
                paragraph2 = p2,
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = score,
                isGreeting = false,
                isFollowUp = isFollowUp
            )
        } else {
            val p1 = if (useEmojis) {
                "### ${chunk.topic}\n" +
                "**Concept & Definition** (${chunk.subject} · ${chunk.chapter})\n\n" +
                "$definitionText\n\n" +
                "**Real-Life Analogy:**\n$analogyText"
            } else {
                "* **Concept & Definition** (${chunk.subject} · ${chunk.chapter})\n\n" +
                "$definitionText\n\n" +
                "* **Real-Life Analogy:** $analogyText"
            }

            val p2 = if (useEmojis) {
                buildString {
                    if (includeFormulas && formulaText.isNotBlank()) {
                        appendLine("#### ⚡ Formula / Core Principle")
                        appendLine(formulaText)
                        appendLine()
                    }
                    if (includeExamples && exampleText.isNotBlank()) {
                        appendLine("#### 💡 Key Example & Practical Takeaway")
                        appendLine(exampleText)
                    }
                }.trim()
            } else {
                buildString {
                    if (includeFormulas && formulaText.isNotBlank()) {
                        appendLine("* **Formula / Core Principle:** $formulaText")
                    }
                    if (includeExamples && exampleText.isNotBlank()) {
                        appendLine("* **Key Example & Practical Takeaway:** $exampleText")
                    }
                }.trim()
            }

            LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = p2,
                matchedSubject = chunk.subject,
                matchedChapter = chunk.chapter,
                matchedTopic = chunk.topic,
                confidenceScore = score,
                isGreeting = false,
                isFollowUp = isFollowUp
            )
        }
    }

    /**
     * Synthesizes rich, structured educational responses across academic domains.
     */
    private fun synthesizeGenerativeEducationalResponse(
        query: String,
        lowerQuery: String,
        tokens: List<String>
    ): LocalAiResponse? {
        val q = lowerQuery.replace(Regex("[^a-zA-Z0-9\\s]"), " ").trim()
        val bPrefix = if (useEmojis) "📘 " else "* "
        val fPrefix = if (useEmojis) "⚡ " else "* "
        val ePrefix = if (useEmojis) "💡 " else "* "

        // 1. PYTHON & CODING LOGIC
        if (q.contains("gil") || (q.contains("global") && q.contains("interpreter") && q.contains("lock"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\nCPython Architecture: A mutex mechanism that allows only one native thread to execute Python bytecode at a time, preventing race conditions on reference counting garbage collection.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nUse `multiprocessing` instead of `threading` for CPU-bound tasks (e.g. image processing) to utilize multiple CPU cores concurrently.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · Concurrency & Runtime)\n\nThe Global Interpreter Lock (GIL) is a thread-synchronization mechanism used by the standard CPython interpreter. It ensures that only one native thread executes Python bytecode at any given moment, safeguarding Python's internal memory management against concurrency bugs.",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Python Memory Model & Internals",
                matchedTopic = "Global Interpreter Lock (GIL)",
                confidenceScore = 95.0
            )
        }

        if (q.contains("mutable") || q.contains("immutable") || (q.contains("list") && q.contains("tuple"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Mutable (In-Place Modifications): list, dict, set, bytearray\n• Immutable (Hashable & Fixed): int, float, str, tuple, frozenset\nIdentity Check: `id(a)` remains identical for mutable in-place mutations.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nTuples can be used as dictionary keys because they are hashable, whereas lists will raise `TypeError: unhashable type: 'list'`.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · Core Types & Memory)\n\nIn Python, mutable objects can have their state or contents modified after instantiation without changing their memory identity (`id()`). Immutable objects cannot be altered once allocated; any modification creates an entirely new object in memory.",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Data Structures & Memory Model",
                matchedTopic = "Mutable vs Immutable Types",
                confidenceScore = 95.0
            )
        }

        if (q.contains("decorator") || q.contains("decorators")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\nSyntax Sugar: `@my_decorator def func(): ...` translates directly to `func = my_decorator(func)`. Relies on First-Class Functions and Closures in Python.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nUsed extensively for execution timing, logging, authentication guards, and caching (e.g. `@functools.lru_cache`).")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · Advanced Functions)\n\nA Decorator is a higher-order function that accepts another function as an argument, dynamically extends its behavior, and returns a new callable without altering the original function's source code.",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Functional Python",
                matchedTopic = "Python Decorators",
                confidenceScore = 95.0
            )
        }

        if (q.contains("generator") || q.contains("generators") || q.contains("yield")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\nState Preservation: `yield` returns a value and suspends local function state until `next()` is called. Memory consumption remains O(1) regardless of sequence size.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nReading a 50GB server log file line-by-line using `def read_lines(): for l in file: yield l` executes without consuming system RAM.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · Iterators & Memory)\n\nA Generator is an iterator function that produces a sequence of values lazily on-the-fly using the `yield` statement, avoiding the overhead of allocating the entire collection in memory.",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Iterators & Memory",
                matchedTopic = "Generators & Yield",
                confidenceScore = 95.0
            )
        }

        if (q.contains("oop") || q.contains("object oriented") || (q.contains("class") && q.contains("object"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**The 4 Pillars of OOP**\n\n1. **Encapsulation:** Bundling data and methods while restricting direct external access.\n2. **Inheritance:** Deriving child classes from parents to promote code reuse.\n3. **Polymorphism:** Unified interfaces supporting varied underlying implementations.\n4. **Abstraction:** Hiding complex internal implementation details behind clean interfaces.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nIn placement interviews, always emphasize how OOP promotes SOLID principles, maintainability, and clean software architecture.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · Object-Oriented Programming)\n\nObject-Oriented Programming (OOP) is a software design paradigm structured around 'objects'—instances of classes that bundle internal state (attributes) with behavior (methods).",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Object-Oriented Programming",
                matchedTopic = "OOP Fundamentals & 4 Pillars",
                confidenceScore = 95.0
            )
        }

        if (q.contains("polymorphism") || q.contains("polymorphic")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Compile-time (Static): Method Overloading (simulated in Python via default arguments or `*args`).\n• Runtime (Dynamic): Method Overriding where child class redefines a parent method.\n• Python Duck Typing: *\"If it walks like a duck and quacks like a duck, it's a duck.\"*\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nCalling `shape.area()` executes circle area formula for `Circle` and rectangle formula for `Rectangle` through dynamic method dispatch.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Python & Coding Logic · OOP Principles)\n\nPolymorphism allows different classes to define methods with the same name, enabling client code to interact with varied object types through a uniform interface.",
                paragraph2 = p2,
                matchedSubject = "Python & Coding Logic",
                matchedChapter = "Object-Oriented Programming",
                matchedTopic = "Polymorphism & Dynamic Dispatch",
                confidenceScore = 95.0
            )
        }

        // 2. DATA STRUCTURES & ALGORITHMS
        if (q.contains("recursion") || q.contains("recursive")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• **Base Case:** Halting condition that returns without recursing, preventing infinite loops and StackOverflowError.\n• **Recursive Step:** Breaking problem into smaller subproblems moving toward base case.\n• Time Complexity: Solved via Master Theorem or Recursion Tree: `T(n) = a*T(n/b) + f(n)`.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nFactorial: `def fact(n): return 1 if n <= 1 else n * fact(n - 1)`. In interview coding rounds, always identify the base case before writing recursive logic.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Problem Solving)\n\nRecursion is a computational technique where a function solves a problem by calling itself with smaller inputs until reaching a well-defined base case.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Recursion & Backtracking",
                matchedTopic = "Recursion & Call Stack",
                confidenceScore = 95.0
            )
        }

        if (q.contains("binary search")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Midpoint formula: `mid = left + (right - left) / 2` (prevents integer overflow).\n• Search Space: Halved on each iteration: `N → N/2 → N/4 → ... → 1`.\n• Time Complexity: O(log n) worst/average, O(1) best. Space Complexity: O(1) iterative.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nSearching 1 billion elements takes at most ~30 comparisons using Binary Search, compared to 1 billion iterations in linear search.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Searching)\n\nBinary Search is a high-speed search algorithm operating on sorted arrays. It repeatedly divides the search interval in half by comparing the target with the middle element.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Searching & Sorting",
                matchedTopic = "Binary Search Algorithm",
                confidenceScore = 95.0
            )
        }

        if (q.contains("linked list") || (q.contains("singly") && q.contains("list"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Node Structure: `[Data | NextPointer]`.\n• Insert/Delete at Head: O(1) pointer updates without shifting elements.\n• Access by Index: O(n) sequential traversal (no random indexing).\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nTop interview problem: Reverse a linked list using 3 pointers (`prev`, `curr`, `next`) in O(n) time and O(1) space, and detecting cycles using Floyd's Tortoise and Hare algorithm.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Linear Structures)\n\nA Linked List is a linear data structure where elements (nodes) are stored non-contiguously in memory, linked together using pointers.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Linear Data Structures",
                matchedTopic = "Linked Lists",
                confidenceScore = 95.0
            )
        }

        if (q.contains("stack") && !q.contains("full stack") && !q.contains("stack trace")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• LIFO Order: Last In, First Out.\n• Operations: `push(x)` O(1), `pop()` O(1), `peek()` O(1).\n• Primary Applications: Call stack, undo/redo buffers, balanced parenthesis matching, monotonic stack for Next Greater Element.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nBalanced Parentheses: Push opening brackets onto stack; on closing bracket, pop and verify matching type. If stack is empty at end, string is valid.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Linear Structures)\n\nA Stack is a sequential data structure governed by the Last-In-First-Out (LIFO) principle, where insertions and removals occur exclusively at the top.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Linear Data Structures",
                matchedTopic = "Stack Data Structure",
                confidenceScore = 95.0
            )
        }

        if (q.contains("queue") && !q.contains("priority queue") && !q.contains("message queue")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• FIFO Order: First In, First Out.\n• Operations: `enqueue(x)` at rear O(1), `dequeue()` from front O(1).\n• Variants: Circular Queue, Double-Ended Queue (Deque), Priority Queue.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nPrint job spooling, operating system CPU round-robin task queues, and Breadth-First Search (BFS) graph traversals.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Linear Structures)\n\nA Queue is a linear data structure adhering to the First-In-First-Out (FIFO) principle, where elements are inserted at the rear and removed from the front.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Linear Data Structures",
                matchedTopic = "Queue Data Structure",
                confidenceScore = 95.0
            )
        }

        if (q.contains("hashmap") || q.contains("hash table") || (q.contains("hash") && q.contains("collision"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Index mapping: `index = hash(key) % array_capacity`.\n• Collision Resolution: Separate Chaining (linked lists/BSTs) or Open Addressing (Linear Probing, Quadratic Probing).\n• Time Complexity: O(1) average lookup/insert/delete, O(n) worst case under pathological collisions.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nTwo Sum problem: Store array elements in a HashMap to check if `target - num` exists in O(1) time, reducing O(n^2) brute force to O(n).")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Hashing)\n\nA Hash Table (HashMap) is an associative data structure mapping keys to values using a mathematical hash function, providing O(1) average-time operations.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Hashing & Lookup",
                matchedTopic = "HashMaps & Hash Tables",
                confidenceScore = 95.0
            )
        }

        if (q.contains("binary tree") || q.contains("bst") || (q.contains("tree") && q.contains("traversal"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• BST Invariant: For every node, `All(left.val) < node.val < All(right.val)`.\n• Inorder Traversal (`Left, Root, Right`): Produces sorted ascending order in a BST.\n• Time Complexity: O(log n) balanced (AVL, Red-Black), O(n) skewed.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nIn technical interviews, recursive traversals (Inorder, Preorder, Postorder) and Level-Order traversal using BFS queues are tested heavily.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Hierarchical Structures)\n\nA Binary Search Tree (BST) is a hierarchical node-based data structure where each node has at most two children, maintaining the invariant that left descendants are strictly smaller and right descendants are larger.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Trees & Graphs",
                matchedTopic = "Binary Search Trees",
                confidenceScore = 95.0
            )
        }

        if (q.contains("dynamic programming") || q.contains("dp") || q.contains("memoization")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Two Essential Properties: 1. Overlapping Subproblems, 2. Optimal Substructure.\n• Top-Down: Recursion + Memoization (caching results in array/map).\n• Bottom-Up: Iteration + Tabulation (filling DP table iteratively).\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nFibonacci: Reduces naive O(2^n) exponential tree to O(n) linear time and O(1) space by tracking only the last two computed terms.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Data Structures & Algorithms · Optimization)\n\nDynamic Programming (DP) is an algorithmic optimization paradigm that solves complex problems by breaking them into overlapping subproblems, storing subproblem results to avoid redundant recomputations.",
                paragraph2 = p2,
                matchedSubject = "Data Structures & Algorithms",
                matchedChapter = "Dynamic Programming",
                matchedTopic = "Dynamic Programming Fundamentals",
                confidenceScore = 95.0
            )
        }

        // 3. SQL & DATABASE MANAGEMENT
        if (q.contains("acid") || (q.contains("atomicity") && q.contains("consistency"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• **A - Atomicity:** All-or-nothing execution via WAL (Write-Ahead Logging).\n• **C - Consistency:** Preserves database constraints (FK, Unique, Check).\n• **I - Isolation:** Prevents dirty reads, non-repeatable reads, and phantom reads.\n• **D - Durability:** Committed data survives crashes and power loss.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nBank Transfer: Debiting Account A and Crediting Account B must either both commit or both roll back together to maintain total account balances.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (SQL & Database Management · Transaction Management)\n\nACID is an acronym representing the four cornerstone properties of reliable relational database transactions: Atomicity, Consistency, Isolation, and Durability. These properties ensure transactional data integrity even during concurrent access and hardware crashes.",
                paragraph2 = p2,
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Transactions & Concurrency",
                matchedTopic = "ACID Properties",
                confidenceScore = 95.0
            )
        }

        if (q.contains("join") || (q.contains("inner") && q.contains("outer"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• `INNER JOIN`: Returns rows with matches in both tables (intersection).\n• `LEFT JOIN`: Returns all rows from left table + matched right table rows (NULL if no match).\n• `FULL JOIN`: Union of left and right joins with NULL padding for non-matches.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\n`SELECT u.name, o.id FROM Users u LEFT JOIN Orders o ON u.id = o.user_id` preserves all users, even those who haven't placed an order yet.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (SQL & Database Management · Relational Queries)\n\nAn SQL JOIN clause combines rows from two or more tables based on a related common column between them. Joins form the primary relational algebra operation for querying normalized data.",
                paragraph2 = p2,
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Advanced SQL Queries",
                matchedTopic = "SQL Joins",
                confidenceScore = 95.0
            )
        }

        if (q.contains("normalization") || q.contains("1nf") || q.contains("2nf") || q.contains("3nf") || q.contains("bcnf")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Normal Forms Hierarchy**\n\n• **1NF:** Atomic values only; no repeating groups.\n• **2NF:** 1NF + No partial dependency (non-prime attributes depend on full candidate key).\n• **3NF:** 2NF + No transitive dependency (non-prime attributes depend only on candidate key).\n• **BCNF:** For every functional dependency `X → Y`, `X` must be a super key.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nPrevents Insertion, Update, and Deletion anomalies while minimizing redundant data storage across relational tables.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (SQL & Database Management · Database Design)\n\nDatabase Normalization is the systematic process of structuring relational database schemas to eliminate redundant data and avoid data modification anomalies.",
                paragraph2 = p2,
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Database Design & Schemas",
                matchedTopic = "Database Normalization (1NF to BCNF)",
                confidenceScore = 95.0
            )
        }

        if (q.contains("indexing") || (q.contains("index") && (q.contains("b-tree") || q.contains("database")))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Structure: Balanced Multi-Way Search Tree (B+ Tree) stored on disk.\n• Search Complexity: Reduces table scan O(n) to index seek O(log n).\n• Trade-off: Accelerates `SELECT` queries but adds overhead to `INSERT`, `UPDATE`, and `DELETE`.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nClustered index dictates the physical row order on disk (one per table, usually Primary Key); Non-clustered indices hold pointers back to data rows.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (SQL & Database Management · Query Optimization)\n\nA Database Index is a auxiliary data structure (typically a B+ Tree) that enables rapid retrieval of rows from a database table without scanning every single row.",
                paragraph2 = p2,
                matchedSubject = "SQL & Database Management",
                matchedChapter = "Query Optimization",
                matchedTopic = "Database Indexing & B-Trees",
                confidenceScore = 95.0
            )
        }

        // 4. OPERATING SYSTEMS & NETWORKS
        if (q.contains("deadlock") || (q.contains("dead") && q.contains("lock"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**The 4 Coffman Conditions**\n\n1. **Mutual Exclusion:** Resources cannot be shared simultaneously.\n2. **Hold and Wait:** Process holds one resource while requesting another.\n3. **No Preemption:** Resources cannot be forcibly revoked.\n4. **Circular Wait:** Closed chain of processes each waiting for resource held by next.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nBanker's Algorithm is used for deadlock avoidance by simulating resource allocation for safety before granting requests.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Operating Systems & Networks · Concurrency)\n\nA Deadlock is a system state where a set of concurrent processes are permanently blocked because each process holds a resource and waits for another resource held by another process in the set.",
                paragraph2 = p2,
                matchedSubject = "Operating Systems & Networks",
                matchedChapter = "Process Synchronization",
                matchedTopic = "Deadlocks & Coffman Conditions",
                confidenceScore = 95.0
            )
        }

        if ((q.contains("process") && q.contains("thread")) || q.contains("process vs thread")) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Key Architectural Differences**\n\n• **Process:** Independent program in execution with private virtual address space, PCB, and system file descriptors. Heavyweight context switch.\n• **Thread:** Lightweight unit of execution within a process, sharing code, data, and heap segments, but maintaining private stack and registers.\n• Communication: Processes use IPC (pipes, sockets); threads communicate via shared memory.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nA browser tab crash in Chrome is isolated because each tab runs as a separate process, whereas a crash in a thread takes down the entire process.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Operating Systems & Networks · OS Architecture)\n\nA Process is an independent execution unit with its own private address space, whereas a Thread is a lightweight sub-execution thread running inside a process sharing its memory.",
                paragraph2 = p2,
                matchedSubject = "Operating Systems & Networks",
                matchedChapter = "Process & Thread Architecture",
                matchedTopic = "Process vs Thread",
                confidenceScore = 95.0
            )
        }

        if (q.contains("tcp") || q.contains("udp") || (q.contains("transmission") && q.contains("protocol"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Protocol Comparison**\n\n• **TCP (Transmission Control Protocol):** Connection-oriented, guaranteed delivery via 3-Way Handshake (SYN → SYN-ACK → ACK), sequence numbers, flow control (sliding window), and retransmissions.\n• **UDP (User Datagram Protocol):** Connectionless, lightweight, unordered datagrams without error recovery.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nTCP powers web pages (HTTP/HTTPS), email (SMTP), and file transfer where zero packet loss is mandatory. UDP powers video streaming, VoIP, and multiplayer gaming where low latency beats reliability.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Operating Systems & Networks · Transport Layer)\n\nTCP and UDP are the two primary Transport Layer protocols in the Internet Protocol suite. TCP provides reliable, ordered, error-checked data delivery, whereas UDP delivers minimal-overhead, low-latency datagrams.",
                paragraph2 = p2,
                matchedSubject = "Operating Systems & Networks",
                matchedChapter = "Transport Layer Protocols",
                matchedTopic = "TCP vs UDP",
                confidenceScore = 95.0
            )
        }

        // 5. AI & MODERN TECH CONCEPTS
        if (q.contains("rag") || (q.contains("retrieval") && q.contains("augmented"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\nArchitecture: Query → Embedding Model → Vector Search (Cosine Similarity) → Top-K Chunks Retrieved → Context-Injected Prompt → LLM Synthesis → Accurate Answer.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nEnterprise search bots retrieve company PDFs from vector databases to answer employee questions with citations instead of hallucinating outdated training data.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (AI & Modern Tech Concepts · Generative AI & LLMs)\n\nRetrieval-Augmented Generation (RAG) is an AI architectural framework that enhances Large Language Model outputs by dynamically retrieving authoritative knowledge from external databases before generating an answer, drastically eliminating hallucinations.",
                paragraph2 = p2,
                matchedSubject = "AI & Modern Tech Concepts",
                matchedChapter = "Generative AI & LLMs",
                matchedTopic = "Retrieval-Augmented Generation (RAG)",
                confidenceScore = 95.0
            )
        }

        if (q.contains("machine learning") || (q.contains("ml") && !q.contains("html"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Three Major Paradigms**\n\n1. **Supervised Learning:** Training on labeled dataset `(X, y)` for Classification and Regression.\n2. **Unsupervised Learning:** Finding latent patterns in unlabeled data `X` via Clustering (K-Means) and Dimensionality Reduction (PCA).\n3. **Reinforcement Learning:** Agent learns optimal policies via reward maximization in an environment.\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nKey trade-off: Bias-Variance Tradeoff. High bias leads to underfitting; high variance leads to overfitting.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (AI & Modern Tech Concepts · Artificial Intelligence)\n\nMachine Learning is a subset of artificial intelligence enabling computational systems to learn patterns and make predictions from historical data without being explicitly programmed with rigid deterministic rules.",
                paragraph2 = p2,
                matchedSubject = "AI & Modern Tech Concepts",
                matchedChapter = "Machine Learning Foundations",
                matchedTopic = "Machine Learning Paradigms",
                confidenceScore = 95.0
            )
        }

        // 6. APTITUDE & INTERVIEW PREP
        if (q.contains("time and work") || (q.contains("efficiency") && q.contains("work"))) {
            val p2 = buildString {
                if (includeFormulas) {
                    appendLine("${fPrefix}**Formula / Core Principle**\n\n• Work Done = Efficiency × Time\n• If A takes x days and B takes y days, combined rate = (1/x) + (1/y) = (x+y)/(x*y)\n• Combined Days = (x*y)/(x+y)\n")
                }
                if (includeExamples) {
                    appendLine("${ePrefix}**Key Example & Practical Takeaway**\nIf A completes a job in 12 days and B in 24 days: Combined Days = (12 * 24) / (12 + 24) = 288 / 36 = 8 days.")
                }
            }.trim()
            return LocalAiResponse(
                paragraph1 = "${bPrefix}**Concept & Definition** (Aptitude & Interview Prep · Quantitative Aptitude)\n\nTime and Work problems evaluate rates of task completion and workforce efficiency. Problems are solved using unit-rate methods or LCM total-work models.",
                paragraph2 = p2,
                matchedSubject = "Aptitude & Interview Prep",
                matchedChapter = "Arithmetic & Word Problems",
                matchedTopic = "Time and Work",
                confidenceScore = 95.0
            )
        }

        return null
    }

    /**
     * Dynamically synthesizes an articulate, structured 5-bullet educational explanation
     * for ANY open-ended technical, placement, coding, mathematical, or scientific concept query.
     */
    private data class DynamicDomainSpec(
        val subject: String,
        val chapter: String,
        val details: String,
        val analogy: String
    )

    private fun generateDynamicConceptExplanation(
        query: String,
        lowerQuery: String,
        normalized: String,
        tokens: List<String>
    ): LocalAiResponse? {
        val q = lowerQuery.trim()
        val casualSlangWords = setOf("bhai", "bro", "macha", "mapla", "thala", "da", "dei", "dost", "machan", "nanba")
        if (tokens.all { it in casualSlangWords } || (tokens.size <= 1 && tokens.first() in casualSlangWords)) {
            return null
        }

        // Extract topic name by removing leading question fluff
        val cleanTopic = q
            .replace(Regex("(?i)^(what is|what are|explain|define|describe|tell me about|how does|how do|why is|why do|can you explain|what do you know about|elaborate on|teach me|write about|notes on|summary of|overview of|give notes on)\\s+"), "")
            .replace(Regex("(?i)\\s+(in detail|with example|with code|in simple terms|for placement|for interview)$"), "")
            .replace(Regex("[^a-zA-Z0-9\\s+\\-=]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleanTopic.length < 2) return null

        val capitalizedTopic = cleanTopic.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.ROOT) else c.toString() } }

        // Determine domain & tailored engineering context
        val words = tokens.toSet()
        val spec = when {
            words.any { it in setOf("python", "code", "loop", "function", "class", "decorator", "yield", "variable", "list", "dict", "tuple", "set", "lambda", "generator", "iter", "gil", "oops", "inheritance", "polymorphism", "encapsulation", "dunder", "magic", "cpython") } ->
                DynamicDomainSpec(
                    "Python & Coding Logic",
                    "Core Language & Logic",
                    "• **Memory & Execution Model:** Evaluated under Python's execution model and CPython runtime semantics.\n• **Syntax Pattern:** Idiomatic Pythonic implementation adhering to PEP 8 standards with modular design.\n• **Performance Trade-Off:** Evaluated on reference-counting memory overhead versus developer agility.",
                    "Focus on object mutability, time/space complexity, and clean Pythonic idioms."
                )
            words.any { it in setOf("sql", "query", "database", "table", "dbms", "rdbms", "join", "schema", "acid", "index", "key", "foreign", "primary", "select", "where", "group", "having", "transaction", "rollback", "commit", "normalization") } ->
                DynamicDomainSpec(
                    "SQL & Database Management",
                    "Relational Database Systems",
                    "• **Relational Algebra Invariant:** Operates over relation sets with mathematical closure and query predictability.\n• **Query Execution Plan:** Leverages B+ Tree indexing to minimize disk I/O cost and page fetches.\n• **ACID Concurrency:** Guarantees transactional consistency across multi-threaded operations.",
                    "Focus on indexing strategy, join selectivity, and ACID transaction boundaries."
                )
            words.any { it in setOf("ai", "model", "neural", "llm", "rag", "transformer", "learning", "cloud", "docker", "ml", "deep", "loss", "gradient", "weights", "bias", "embedding", "vector", "clustering", "classification", "regression") } ->
                DynamicDomainSpec(
                    "AI & Modern Tech Concepts",
                    "Modern Artificial Intelligence",
                    "• **Mathematical Foundation:** Loss minimization via gradient-based backpropagation and optimization.\n• **Vector Representation:** High-dimensional semantic embeddings compared using cosine similarity.\n• **Generalization Trade-off:** Managing model complexity to prevent overfitting and ensure real-world robustness.",
                    "Focus on bias-variance trade-offs, attention scaling, and retrieval grounding."
                )
            words.any { it in setOf("aptitude", "speed", "distance", "work", "ratio", "percentage", "probability", "train", "profit", "loss", "discount", "interest", "clock", "calendar", "permutation", "combination") } ->
                DynamicDomainSpec(
                    "Aptitude & Interview Prep",
                    "Quantitative Problem Solving",
                    "• **Mathematical Invariant:** Governed by algebraic equivalence and proportional balance equations.\n• **Speed Math Shortcut:** Utilize fractional representations and ratio scaling to solve under 45 seconds.\n• **Boundary Validation:** Double-check unit conversions (e.g. km/h to m/s) and zero-edge conditions.",
                    "Write down known units first, apply ratio shortcuts, and verify bounds quickly."
                )
            words.any { it in setOf("algorithm", "array", "tree", "graph", "stack", "queue", "search", "sort", "recursion", "dp", "dynamic", "binary", "heap", "hash", "linked", "list", "node", "bfs", "dfs", "dijkstra") } ->
                DynamicDomainSpec(
                    "Data Structures & Algorithms",
                    "Algorithmic Engineering",
                    "• **Asymptotic Complexity:** Formulate both Big-O Time Complexity and Auxiliary Space Complexity.\n• **Structural Invariant:** Data properties maintained during insertion, deletion, and traversal.\n• **Boundary Edge Cases:** Always verify empty inputs, single elements, duplicates, and boundary limits.",
                    "Identify the invariant first, optimize from brute force to O(N log N) or O(N), and verify edge cases."
                )
            words.any { it in setOf("os", "process", "thread", "memory", "deadlock", "tcp", "udp", "ip", "network", "http", "socket", "kernel", "paging", "mutex", "semaphore", "virtual", "cache", "osi", "dns", "port") } ->
                DynamicDomainSpec(
                    "Operating Systems & Networks",
                    "Systems Engineering",
                    "• **System Architecture:** Strict separation between kernel-space and user-space privilege levels.\n• **Concurrency Synchronization:** Primitives prevent race conditions, deadlocks, and priority inversion.\n• **Network Packet Flow:** Layered protocols ensure reliable delivery, congestion control, and data integrity.",
                    "Trace execution across user/kernel boundaries or protocol layers step by step."
                )
            words.any { it in setOf("placement", "resume", "interview", "hr", "star", "behavioral", "communication", "soft skills") } ->
                DynamicDomainSpec(
                    "Placement & Technical Engineering",
                    "Foundational Computer Science",
                    "• **Architectural Invariant:** High cohesion and loose coupling governing system interactions.\n• **Engineering Execution:** Clean, maintainable design patterns built for scalability and fault tolerance.\n• **Interview Evaluation:** Evaluated on clarity, trade-off analysis, and concrete real-world applications.",
                    "Structure answers concisely with a clear definition, concrete example, and trade-offs."
                )
            else -> null
        } ?: return null

        val domainSubject = spec.subject
        val domainChapter = spec.chapter
        val domainDetails = spec.details
        val domainGuidance = spec.analogy

        return null
    }

    /**
     * Builds structured academic guidance for open-ended or unfamiliar questions without ever showing an error.
     */
    private fun buildAcademicGuidanceResponse(query: String, tokens: List<String> = emptyList()): LocalAiResponse {
        val cleanTopic = query
            .replace(Regex("(?i)^(what is|explain|tell me about|how does|what are|define|how do|why is|why do|can you explain)\\s+"), "")
            .replace(Regex("[^a-zA-Z0-9+#/\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleanTopic.isNotBlank()) {
            val capitalizedTopic = cleanTopic.split(Regex("\\s+"))
                .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

            val p1 = "Let's explore **$capitalizedTopic** together! Tell me whether you'd like a quick overview, a step-by-step beginner guide (say *\"start from scratch\"*), or a practical code example—and you can also say *\"random subject\"* anytime."

            return LocalAiResponse(
                paragraph1 = p1,
                paragraph2 = "",
                matchedSubject = capitalizedTopic,
                matchedChapter = null,
                matchedTopic = null,
                confidenceScore = 75.0,
                isGreeting = false
            )
        }

        val p1 = "🎓 **SYNAPSE AI Placement & Career Companion**\n\n" +
                "I am your intelligent career companion, equipped with comprehensive study materials spanning 4 high-impact career tracks: Python & Coding Logic, SQL & Database Management, AI & Modern Tech Concepts, and Aptitude & Interview Prep."
        val p2 = "⚡ **Here is How We Can Study Right Now:**\n\n" +
                "• **Master Specific Concepts:** Ask e.g. *\"Explain Python GIL\"*, *\"What is B-Tree Indexing in SQL?\"*, *\"How does RAG work?\"*, or *\"Speed math shortcuts for Time & Work\"*\n" +
                "• **In-Chat 10-Question Quizzes:** Say *\"Test me on Python\"* or *\"Start a 10-question SQL quiz\"* for instant practice and auto-grading.\n" +
                "• **High-Yield Smart Notes:** Ask me to generate revision notes and formula cheat-sheets for any topic.\n\n" +
                "Which track or concept would you like to explore?"

        return LocalAiResponse(
            paragraph1 = p1,
            paragraph2 = p2,
            confidenceScore = 60.0,
            isGreeting = false
        )
    }

    /**
     * Retrieves the most relevant local curriculum knowledge chunks for a given query,
     * formatted as a clean context block for On-Device Small Language Model (SLM) prompting.
     */
    fun retrieveContext(userQuery: String): String? {
        val clean = userQuery.lowercase(Locale.ROOT)
        val tokens = tokenize(clean)
        if (tokens.isEmpty()) return null

        val scored = synchronized(chunks) {
            chunks.map { chunk ->
                Pair(computeRelevanceScore(clean, tokens, chunk), chunk)
            }
        }

        val topChunks = scored.filter { it.first >= 4.0 }.sortedByDescending { it.first }.take(2)
        if (topChunks.isEmpty()) return null

        return topChunks.joinToString("\n\n---\n\n") { (_, c) ->
            "Subject: ${c.subject}\nChapter: ${c.chapter}\nTopic: ${c.topic}\nDefinition: ${c.definition}\nRule/Formula: ${c.formulaOrCoreRule}\nContent: ${c.content}"
        }
    }

    /**
     * Synthesizes short, sweet, high-yield Smart Notes on-device from RAG knowledge chunks.
     * Extracts:
     * 1. Key Definition (1-2 sentences)
     * 2. Core Formulas / Laws (clean bullet points)
     * 3. 3 High-Yield Exam Takeaways
     */
    fun generateSmartNotes(chapterTitle: String, subjectName: String, lessonText: String? = null): SmartNotesResult {
        val lowerChapter = chapterTitle.lowercase(Locale.ROOT)
        val chapterTokens = tokenize(lowerChapter)
        val chapterStems = chapterTokens.map { stem(it) }.toSet()

        val matchedChunk = synchronized(chunks) {
            chunks.firstOrNull { c ->
                val normCh = c.chapter.lowercase(Locale.ROOT)
                val normTop = c.topic.lowercase(Locale.ROOT)
                (normCh.isNotBlank() && (lowerChapter.contains(normCh) || normCh.contains(lowerChapter) || stem(normCh) == stem(lowerChapter))) ||
                (normTop.isNotBlank() && (lowerChapter.contains(normTop) || normTop.contains(lowerChapter) || stem(normTop) == stem(lowerChapter))) ||
                c.keywords.any { kw -> chapterTokens.contains(kw.lowercase(Locale.ROOT)) || chapterStems.contains(stem(kw)) }
            }
        }

        val definition = if (matchedChunk != null && matchedChunk.definition.isNotBlank()) {
            matchedChunk.definition
        } else if (!lessonText.isNullOrBlank()) {
            val firstSentence = lessonText.split(Regex("[.!?]\\s+")).firstOrNull()?.trim()
            if (!firstSentence.isNullOrBlank()) "$firstSentence."
            else "$chapterTitle is a fundamental core concept in $subjectName essential for academic mastery."
        } else {
            "$chapterTitle is an essential core concept in $subjectName exploring foundational principles and applied real-world mechanisms."
        }

        val formulas = mutableListOf<String>()
        if (matchedChunk != null && matchedChunk.formulaOrCoreRule.isNotBlank()) {
            formulas.add(matchedChunk.formulaOrCoreRule)
        }
        if (matchedChunk != null && matchedChunk.workedExample.isNotBlank()) {
            formulas.add("Application: ${matchedChunk.workedExample}")
        }
        if (formulas.isEmpty()) {
            formulas.add("Core Principle: Analyze primary parameters and maintain structural invariants for $chapterTitle.")
            formulas.add("Standard Equation / Rule: Ground theoretical derivations on foundational $subjectName laws.")
        }

        val takeaways = listOf(
            "Foundational Theory: Master the rigorous definition of $chapterTitle, key axioms, and underlying theoretical constraints.",
            "Quantitative Mastery: Memorize and practice applying the governing equations and operational formulas to multi-step numerical calculations.",
            "Exam & Viva Scoring: State all underlying hypotheses explicitly, review real-world applications, and systematically verify dimensional consistency."
        )

        val md = buildString {
            appendLine("# $chapterTitle - University Smart Notes")
            appendLine("**Subject:** $subjectName\n")
            appendLine("### 📘 Chapter Executive Summary & Key Definition")
            appendLine(definition)
            appendLine()
            appendLine("### ⚡ Key Equations / Rules Box (Core Formulas & Laws)")
            formulas.forEach { appendLine("• $it") }
            appendLine()
            appendLine("### 💡 High-Yield Exam Takeaways & Revision Points")
            takeaways.forEachIndexed { i, t -> appendLine("${i + 1}. $t") }
        }

        return SmartNotesResult(
            title = chapterTitle,
            subject = subjectName,
            keyDefinition = definition,
            coreFormulasOrLaws = formulas,
            examTakeaways = takeaways,
            fullMarkdown = md
        )
    }

    fun getAllChunks(): List<KnowledgeChunk> = synchronized(chunks) { chunks.toList() }

    fun getSubjectKnowledge(subjectKey: String): SubjectKnowledge? = synchronized(subjectMap) {
        subjectMap[subjectKey.lowercase(Locale.ROOT)]
    }

    private fun logD(tag: String, message: String) {
        try {
            Log.d(tag, message)
        } catch (_: Throwable) {
            println("[$tag] $message")
        }
    }

    private fun logW(tag: String, message: String) {
        try {
            Log.w(tag, message)
        } catch (_: Throwable) {
            System.err.println("[$tag] $message")
        }
    }

    private fun logE(tag: String, message: String, throwable: Throwable? = null) {
        try {
            Log.e(tag, message, throwable)
        } catch (_: Throwable) {
            System.err.println("[$tag] $message ${throwable?.message.orEmpty()}")
        }
    }

    fun recordLastTopic(topic: String, subject: String = "", content: String = "") {
        if (content.isNotBlank()) {
            lastAssistantMessage = content
        }
        val detectedSubject = when {
            subject.isNotBlank() -> subject
            Regex("\\bc\\s+programming\\b|\\bstdio\\.h\\b|\\bprintf\\b|\\bwhat is c\\b", RegexOption.IGNORE_CASE).containsMatchIn("$topic $content") -> "C Programming"
            content.contains("python", ignoreCase = true) || topic.contains("python", ignoreCase = true) -> "Python"
            content.contains("kotlin", ignoreCase = true) || topic.contains("kotlin", ignoreCase = true) -> "Kotlin"
            (content.contains("java", ignoreCase = true) && !content.contains("javascript", ignoreCase = true)) -> "Java"
            content.contains("sql", ignoreCase = true) || topic.contains("sql", ignoreCase = true) -> "SQL"
            else -> ""
        }
        val effectiveTopic = topic.ifBlank { detectedSubject }
        if (effectiveTopic.isBlank()) return
        recordTurn(
            effectiveTopic,
            KnowledgeChunk(
                chunkId = "sync_${System.currentTimeMillis()}",
                subject = detectedSubject.ifBlank { "Placement Prep" },
                chapter = "Discussion",
                topic = effectiveTopic,
                definition = content.ifBlank { "$effectiveTopic in $detectedSubject." },
                content = content.ifBlank { "$effectiveTopic in $detectedSubject." }
            )
        )
    }

    private fun checkExplainPreviousAnswerIntent(normalized: String): LocalAiResponse? {
        val q = normalized.trim()
        if (q !in setOf("explain", "explain it", "explain this", "elaborate", "why", "how")) {
            return null
        }
        val prev = lastAssistantMessage.trim()
        if (prev.isBlank()) return null

        // Check if previous assistant message contained a multiplication/arithmetic equation
        val mulMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*[×*]\\s*(\\d+(?:\\.\\d+)?)\\s*=\\s*(\\d+(?:\\.\\d+)?)").find(prev)
        if (mulMatch != null) {
            val a = mulMatch.groupValues[1]
            val b = mulMatch.groupValues[2]
            val res = mulMatch.groupValues[3]
            val reply = when {
                b == "10" || b == "100" || b == "1000" -> {
                    val zeros = b.length - 1
                    val word = if (zeros == 1) "one place to the left (adding one zero)" else "$zeros places to the left (adding $zeros zeros)"
                    "Multiplying **$a** by **$b** shifts the digits $word, giving **$res** (`$a × $b = $res`)."
                }
                else -> "Multiplication repeats addition: taking **$a** groups of **$b** gives **$res** (`$a × $b = $res`)."
            }
            lastAssistantMessage = reply
            return LocalAiResponse(
                paragraph1 = reply,
                paragraph2 = "",
                matchedSubject = "Mathematics",
                matchedTopic = "Step-by-Step Explanation",
                confidenceScore = 100.0,
                isFollowUp = true
            )
        }

        val addSubMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*([+\\-/])\\s*(\\d+(?:\\.\\d+)?)\\s*=\\s*(\\d+(?:\\.\\d+)?)").find(prev)
        if (addSubMatch != null) {
            val a = addSubMatch.groupValues[1]
            val op = addSubMatch.groupValues[2]
            val b = addSubMatch.groupValues[3]
            val res = addSubMatch.groupValues[4]
            val opWord = when (op) {
                "+" -> "Adding $b to $a"
                "-" -> "Subtracting $b from $a"
                "/" -> "Dividing $a into $b equal parts"
                else -> "Evaluating $a $op $b"
            }
            val reply = "$opWord gives **$res** (`$a $op $b = $res`)."
            lastAssistantMessage = reply
            return LocalAiResponse(
                paragraph1 = reply,
                paragraph2 = "",
                matchedSubject = "Mathematics",
                matchedTopic = "Step-by-Step Explanation",
                confidenceScore = 100.0,
                isFollowUp = true
            )
        }

        // General previous assistant message explanation
        val summary = prev.replace(Regex("[*#`]"), "").trim().take(280)
        val reply = "To break down the previous point step-by-step: $summary"
        return LocalAiResponse(
            paragraph1 = reply,
            paragraph2 = "",
            matchedTopic = "Follow-Up Explanation",
            confidenceScore = 95.0,
            isFollowUp = true
        )
    }

    private fun checkMathEvaluationIntent(rawQuery: String): LocalAiResponse? {
        val trimmed = rawQuery.trim()
        if (trimmed.isBlank()) return null

        // Ignore score sharing like "48/100 in quiz" or programming questions
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("scored") || lower.contains("score") || lower.contains("in quiz") ||
            lower.contains("c++") || lower.contains("c#") || lower.contains("http")
        ) {
            return null
        }

        // Handle "<X>% of <Y>" (e.g. "15% of 200", "15% of 200 = 30")
        val pctEqMatch = Regex("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*([+-]?\\d+(?:\\.\\d+)?)(?:\\s*=\\s*([+-]?\\d+(?:\\.\\d+)?))?\\s*\\??\\s*$", RegexOption.IGNORE_CASE)
            .find(trimmed)
        if (pctEqMatch != null) {
            val pct = pctEqMatch.groupValues[1].toDoubleOrNull() ?: return null
            val base = pctEqMatch.groupValues[2].toDoubleOrNull() ?: return null
            val actual = (pct / 100.0) * base
            val pctStr = formatMathNumber(pct)
            val baseStr = formatMathNumber(base)
            val actualStr = formatMathNumber(actual)
            val proposedStr = pctEqMatch.groupValues[3].trim()

            val reply = if (proposedStr.isNotEmpty()) {
                val proposed = proposedStr.toDoubleOrNull() ?: return null
                val isCorrect = kotlin.math.abs(actual - proposed) < 1e-6
                val verdict = if (isCorrect) {
                    "Your proposed value **${formatMathNumber(proposed)}** is **correct**!"
                } else {
                    "Your proposed value **${formatMathNumber(proposed)}** is **incorrect** (the exact answer is **$actualStr**, not ${formatMathNumber(proposed)})."
                }
                "**Step-by-step calculation:**\n`($pctStr / 100) × $baseStr = $actualStr`\n\n$verdict"
            } else {
                "**Step-by-step calculation:**\n`($pctStr / 100) × $baseStr = $actualStr`\n\n**Answer:** **$actualStr**"
            }
            lastAssistantMessage = reply
            return LocalAiResponse(
                paragraph1 = reply,
                paragraph2 = "",
                matchedSubject = "Mathematics",
                matchedTopic = "Arithmetic & Percentages",
                confidenceScore = 100.0
            )
        }

        // Strip trailing question marks and whitespace, normalize 'x'/'×' between digits/parens to '*'
        val cleaned = trimmed.trimEnd('?', '!', ' ', '\t')
            .replace("×", "*")
            .replace("÷", "/")
            .replace(Regex("(?<=[\\d)])\\s*[xX]\\s*(?=[\\d(])"), " * ")
            .replace(Regex("^(?:what\\s+is|calculate|evaluate|solve|compute)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()

        val hasMathOperator = cleaned.any { it in setOf('+', '-', '*', '/', '%', '=') }
        val hasDigit = cleaned.any { it.isDigit() }
        if (!hasMathOperator || !hasDigit) return null

        val parts = cleaned.split("=")
        if (parts.size > 2) return null

        val lhsExpr = parts[0].trim()
        val lhsVal = evaluateArithmeticExpression(lhsExpr) ?: return null
        val lhsFormattedExpr = lhsExpr
            .replace(Regex("\\s*([+\\-*/%])\\s*"), " $1 ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val actualStr = formatMathNumber(lhsVal)

        val reply = if (parts.size == 2) {
            val rhsVal = evaluateArithmeticExpression(parts[1].trim()) ?: return null
            val rhsStr = formatMathNumber(rhsVal)
            val isCorrect = kotlin.math.abs(lhsVal - rhsVal) < 1e-6
            val verdict = if (isCorrect) {
                "Your proposed value **$rhsStr** is **correct**!"
            } else {
                "Your proposed value **$rhsStr** is **incorrect** (the exact result is **$actualStr**, not $rhsStr)."
            }
            "**Step-by-step calculation:**\n`$lhsFormattedExpr = $actualStr`\n\n$verdict"
        } else {
            "**Step-by-step calculation:**\n`$lhsFormattedExpr = $actualStr`\n\n**Answer:** **$actualStr**"
        }

        lastAssistantMessage = reply
        return LocalAiResponse(
            paragraph1 = reply,
            paragraph2 = "",
            matchedSubject = "Mathematics",
            matchedTopic = "Arithmetic Calculation",
            confidenceScore = 100.0
        )
    }

    private fun formatMathNumber(value: Double): String {
        val roundedLong = value.toLong()
        return if (kotlin.math.abs(value - roundedLong.toDouble()) < 1e-9) {
            roundedLong.toString()
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }

    private fun evaluateArithmeticExpression(expr: String): Double? {
        if (expr.isBlank()) return null
        val allowed = expr.all { it.isDigit() || it in setOf('+', '-', '*', '/', '%', '.', '(', ')', ' ') }
        if (!allowed) return null

        return try {
            val parser = object {
                var pos = 0
                fun skipSpaces() {
                    while (pos < expr.length && expr[pos] == ' ') pos++
                }
                fun parseExpr(): Double {
                    var x = parseTerm()
                    while (true) {
                        skipSpaces()
                        if (pos < expr.length && expr[pos] == '+') {
                            pos++
                            x += parseTerm()
                        } else if (pos < expr.length && expr[pos] == '-') {
                            pos++
                            x -= parseTerm()
                        } else {
                            return x
                        }
                    }
                }
                fun parseTerm(): Double {
                    var x = parseFactor()
                    while (true) {
                        skipSpaces()
                        when {
                            pos < expr.length && expr[pos] == '*' -> { pos++; x *= parseFactor() }
                            pos < expr.length && expr[pos] == '/' -> {
                                pos++
                                val d = parseFactor()
                                if (d == 0.0) throw ArithmeticException("Division by zero")
                                x /= d
                            }
                            pos < expr.length && expr[pos] == '%' -> {
                                pos++
                                val d = parseFactor()
                                if (d == 0.0) throw ArithmeticException("Modulo by zero")
                                x %= d
                            }
                            else -> return x
                        }
                    }
                }
                fun parseFactor(): Double {
                    skipSpaces()
                    if (pos < expr.length && expr[pos] == '+') { pos++; return parseFactor() }
                    if (pos < expr.length && expr[pos] == '-') { pos++; return -parseFactor() }
                    if (pos < expr.length && expr[pos] == '(') {
                        pos++
                        val x = parseExpr()
                        skipSpaces()
                        if (pos >= expr.length || expr[pos] != ')') throw IllegalArgumentException("Missing ')'")
                        pos++
                        return x
                    }
                    val start = pos
                    while (pos < expr.length && (expr[pos].isDigit() || expr[pos] == '.')) pos++
                    if (start == pos) throw IllegalArgumentException("Unexpected char")
                    return expr.substring(start, pos).toDouble()
                }
            }
            val result = parser.parseExpr()
            parser.skipSpaces()
            if (parser.pos != expr.length || result.isNaN() || result.isInfinite()) null else result
        } catch (_: Throwable) {
            null
        }
    }

    private fun checkGibberishInput(rawQuery: String, normalized: String): LocalAiResponse? {
        val trimmed = rawQuery.trim()
        if (trimmed.contains("\n") || trimmed.contains("http") || trimmed.contains("(") || trimmed.contains("{")) {
            return null
        }
        val words = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return null

        val knownLongTechWords = setOf(
            "javascript", "typescript", "programming", "authentication", "authorization",
            "polymorphism", "encapsulation", "implementation", "multithreading", "synchronization",
            "backpropagation", "normalization", "datastructures", "microservices", "recommendation",
            "configuration", "initialization", "understanding", "interviewing", "architecture"
        )
        val hasLongKeyboardMash = words.any { w ->
            w.length >= 14 &&
                w !in knownLongTechWords &&
                (Regex("[bcdfghjklmnpqrstvwxyz]{5,}").containsMatchIn(w) ||
                    Regex("(.)\\1{2,}").containsMatchIn(w) ||
                    words.size <= 2)
        }
        val allTokensNoVowels = words.all { w -> w.length >= 4 && !Regex("[aeiouy]").containsMatchIn(w) }

        if (hasLongKeyboardMash || allTokensNoVowels) {
            return LocalAiResponse(
                paragraph1 = "I didn't quite catch that—could you rephrase your question or tell me which topic you want to study?",
                paragraph2 = "",
                confidenceScore = 100.0
            )
        }
        return null
    }

    private fun checkScoreSharingIntent(rawQuery: String, lowerQuery: String, normalized: String): LocalAiResponse? {
        val rawLower = rawQuery.lowercase(Locale.ROOT)
        val scoreRatioRegex = Regex("\\b(?:i\\s+)?(?:scored|got|achieved|earned|my\\s+score\\s+is|score\\s+is)\\s+(\\d+(?:\\.\\d+)?)\\s*(?:/|out\\s+of)\\s*(\\d+(?:\\.\\d+)?)")
        val scorePercentRegex = Regex("\\b(?:i\\s+)?(?:scored|got|achieved|earned|my\\s+score\\s+is|score\\s+is)\\s+(\\d+(?:\\.\\d+)?)\\s*%")
        val bareScoreRegex = Regex("\\b(\\d+(?:\\.\\d+)?)\\s*/\\s*(\\d+(?:\\.\\d+)?)\\s+in\\s+(?:quiz|test|exam|python|sql|java|c|dsa|aptitude)\\b")

        val ratioMatch = scoreRatioRegex.find(rawLower) ?: bareScoreRegex.find(rawLower)
        val percentMatch = scorePercentRegex.find(rawLower)

        if (ratioMatch == null && percentMatch == null) return null

        val pct: Int
        val displayScore: String
        if (ratioMatch != null) {
            val num = ratioMatch.groupValues[1].toDoubleOrNull() ?: 0.0
            val den = ratioMatch.groupValues[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: 100.0
            pct = ((num / den) * 100.0).toInt().coerceIn(0, 100)
            displayScore = "${ratioMatch.groupValues[1]}/${ratioMatch.groupValues[2]}"
        } else {
            pct = (percentMatch!!.groupValues[1].toDoubleOrNull() ?: 0.0).toInt().coerceIn(0, 100)
            displayScore = "$pct%"
        }

        val reply = when {
            pct >= 80 -> "Great job scoring **$displayScore** ($pct%)! Keep your momentum going by trying a slightly harder topic or a Mixed Quiz to sharpen speed."
            pct >= 55 -> "Solid effort on scoring **$displayScore** ($pct%)! Review the few questions you missed in your **Mistake Vault**, do a quick 5-minute recap, and you'll cross 80% next try."
            else -> "Good effort taking the quiz and scoring **$displayScore** ($pct%)—every attempt builds retention! Open your **Mistake Vault** to review the exact questions you missed, do a focused 5-minute revision of those concepts, and retake the quiz when ready."
        }
        lastAssistantMessage = reply
        return LocalAiResponse(
            paragraph1 = reply,
            paragraph2 = "",
            matchedSubject = "Quiz Feedback",
            matchedTopic = "Score Coaching",
            confidenceScore = 100.0
        )
    }

    fun recordLastUserQuery(userQuery: String) {
        val trimmed = userQuery.trim()
        if (trimmed.isNotBlank() && !isReaskPrompt(normalizeQuery(trimmed))) {
            lastUserQuery = trimmed
        }
    }

    private fun isReaskPrompt(normalized: String): Boolean {
        val q = normalized.trim()
        return q in setOf(
            "i asked you", "i asked u", "answer me", "you didnt answer", "you did not answer",
            "answer my question", "reply to my question", "answer", "tell me"
        ) || q.contains("i asked you") || q.contains("you didnt answer") || q.contains("you did not answer")
    }

    private fun checkReAnswerPreviousQuestion(normalized: String): LocalAiResponse? {
        if (!isReaskPrompt(normalized)) return null
        val prev = lastUserQuery.trim()
        if (prev.isNotBlank() && !isReaskPrompt(normalizeQuery(prev))) {
            return generateResponse(prev)
        }
        return checkInterestingConceptRequest("interesting concept")
    }

    private fun checkInterestingConceptRequest(normalized: String): LocalAiResponse? {
        val q = normalized.trim()
        val isInteresting = q.contains("interesting concept") || q.contains("interesting topic") ||
            q.contains("concept to read") || q.contains("topic to read") ||
            q.contains("suggest a topic") || q.contains("suggest topic") || q.contains("suggest a concept") ||
            q.contains("something interesting") || q.contains("random concept") ||
            q.contains("anything interesting") || q.contains("teach me something new")
        if (!isInteresting) return null

        data class InterestingConcept(val subject: String, val topic: String, val body: String, val code: String)
        val concepts = listOf(
            InterestingConcept(
                "DSA", "Binary Search (O(log N))",
                "**Binary Search — Finding Items in Logarithmic Time**\n\nInstead of scanning a sorted list one by one, Binary Search checks the middle element and discards half of the search space each step. Even across 1 billion sorted items, it takes at most ~30 comparisons!",
                "```python\ndef binary_search(arr, target):\n    l, r = 0, len(arr) - 1\n    while l <= r:\n        m = (l + r) // 2\n        if arr[m] == target: return m\n        l, r = (m + 1, r) if arr[m] < target else (l, m - 1)\n    return -1\n```"
            ),
            InterestingConcept(
                "DSA", "Hash Tables (O(1) Lookup)",
                "**Hash Tables — Instant O(1) Lookups**\n\nA hash table converts a key into a direct array index using a hash function, letting you retrieve values in O(1) average time without scanning every item. Python `dict` and Java `HashMap` both rely on this.",
                "```python\nscores = {\"Alice\": 91, \"Kishore\": 96}\nprint(scores.get(\"Kishore\"))  # Instant O(1) -> 96\n```"
            ),
            InterestingConcept(
                "Algorithms", "Recursion",
                "**Recursion — Solving Big Problems with Self-Calls**\n\nRecursion breaks a problem into smaller versions of itself until reaching a stopping condition called the base case. Trees, directory search, and divide-and-conquer algorithms rely on it.",
                "```python\ndef factorial(n):\n    return 1 if n <= 1 else n * factorial(n - 1)\nprint(factorial(5))  # 120\n```"
            ),
            InterestingConcept(
                "SQL & Databases", "ACID Transactions in SQL",
                "**ACID Transactions — Safe All-or-Nothing Updates**\n\nACID guarantees that multi-step database operations either commit completely or roll back cleanly (**Atomicity**, **Consistency**, **Isolation**, **Durability**), protecting money transfers from crashes.",
                "```sql\nSTART TRANSACTION;\nUPDATE accounts SET balance = balance - 500 WHERE id = 1;\nUPDATE accounts SET balance = balance + 500 WHERE id = 2;\nCOMMIT;\n```"
            ),
            InterestingConcept(
                "Computer Networks", "How HTTPS/TLS Encryption Works",
                "**How HTTPS/TLS Keeps Your Data Private**\n\nWhen you open an `https://` URL, client and server verify a digital certificate, use asymmetric cryptography to agree on a shared session key, and encrypt traffic rapidly with symmetric AES.",
                "```http\nGET /auth/login.php HTTP/1.1  # Encrypted inside TLS tunnel\n```"
            ),
            InterestingConcept(
                "Algorithms", "Big-O Time Complexity",
                "**Big-O Time Complexity — Measuring Scaling Speed**\n\nBig-O shows how runtime scales as input size N grows: O(1) stays flat, O(log N) halves work each step, O(N) scans once, and O(N^2) nests loops.",
                "```python\n# O(N) linear pass instead of O(N^2) pairwise checks\nprint(max([12, 45, 7, 89, 23]))  # 89\n```"
            ),
            InterestingConcept(
                "AI & ML", "Neural Networks",
                "**Neural Networks — Learning Patterns with Weights**\n\nNeural networks stack layers of weighted connections and activation functions that tune themselves via backpropagation until predictions match real-world targets.",
                "```python\n# Single ReLU neuron computation\noutput = max(0, 0.8 * 2.0 + 0.5 * 1.0 - 0.3)\n```"
            ),
            InterestingConcept(
                "Software Architecture", "REST APIs",
                "**REST APIs — Stateless Client-Server Messaging**\n\nA REST API lets apps exchange JSON over HTTP verbs (`GET`, `POST`, `PUT`, `DELETE`) cleanly without keeping session state tied to a single server.",
                "```http\nPOST /Synapse_backend/auth/ai_tutor.php?action=chat\n{\"question\": \"What is REST?\"}\n```"
            )
        )
        val picked = concepts[interestingConceptIdx % concepts.size]
        interestingConceptIdx++
        lastAssistantMessage = "${picked.body}\n\n${picked.code}"
        recordTurn(
            picked.topic,
            KnowledgeChunk(
                chunkId = "concept_${interestingConceptIdx}_${System.currentTimeMillis()}",
                subject = picked.subject,
                chapter = "Interesting Concept",
                topic = picked.topic,
                definition = picked.body,
                content = "${picked.body}\n\n${picked.code}"
            )
        )
        return LocalAiResponse(
            paragraph1 = picked.body,
            paragraph2 = picked.code,
            matchedSubject = picked.subject,
            matchedChapter = "Concept Spotlight",
            matchedTopic = picked.topic,
            confidenceScore = 100.0
        )
    }

    private fun checkHowToGuideIntent(lowerQuery: String, normalized: String): LocalAiResponse? {
        val clean = normalized.trim()
        return when {
            Regex("\\bhow\\s+to\\s+(?:develop|build|make|create|design)\\s+(?:an?\\s+)?(?:mobile\\s+|android\\s+)?apps?\\b")
                .containsMatchIn(clean) -> {
                val p1 = "**How to Develop an App — 5-Step Roadmap:**\n\n" +
                    "1. **Define Idea & Screens:** Sketch your main user flow and UI screens (Login, Home, Detail).\n" .plus(
                    "2. **Choose Tech Stack:** Pick **Kotlin + Jetpack Compose** (native Android), Swift (iOS), or Flutter / React Native.\n"
                    ).plus(
                    "3. **Build UI & State:** Implement reactive UI components backed by `ViewModel` and `StateFlow`.\n"
                    ).plus(
                    "4. **Connect Storage & APIs:** Store local data in **Room DB** and sync with a backend REST API via **Retrofit**.\n"
                    ).plus(
                    "5. **Test & Release:** Write unit tests, debug on device, and build your signed `.apk` / `.aab`."
                    )
                val p2 = "* **Starter Jetpack Compose Snippet (`MainActivity.kt`):**\n```kotlin\n@Composable\nfun HelloAppScreen() {\n    var clicks by remember { mutableStateOf(0) }\n    Button(onClick = { clicks++ }) {\n        Text(\"Clicked \$clicks times\")\n    }\n}\n```"
                lastAssistantMessage = "$p1\n\n$p2"
                LocalAiResponse(
                    paragraph1 = p1,
                    paragraph2 = p2,
                    matchedSubject = "App Development",
                    matchedChapter = "Practical Guide",
                    matchedTopic = "How to Develop an App",
                    confidenceScore = 100.0
                )
            }
            Regex("\\bhow\\s+to\\s+(?:develop|build|make|create|design)\\s+(?:a\\s+)?(?:website|web\\s*app|webpage)\\b")
                .containsMatchIn(clean) -> {
                val p1 = "**How to Build a Website — 5-Step Roadmap:**\n\n" +
                    "1. **Plan Structure & Layout:** List your core pages and navigation.\n" +
                    "2. **Structure with HTML:** Use semantic tags (`<header>`, `<main>`, `<section>`).\n" +
                    "3. **Style with CSS:** Apply Flexbox/Grid and responsive mobile breakpoints.\n" +
                    "4. **Add Interactivity:** Use JavaScript or React to handle events and API calls.\n" +
                    "5. **Deploy Online:** Publish via GitHub Pages, Vercel, or Netlify."
                val p2 = "* **Starter Web Snippet (`index.html`):**\n```html\n<!DOCTYPE html>\n<html>\n  <body>\n    <h1>My First Website</h1>\n    <button onclick=\"alert('Hello!')\">Click Me</button>\n  </body>\n</html>\n```"
                lastAssistantMessage = "$p1\n\n$p2"
                LocalAiResponse(
                    paragraph1 = p1,
                    paragraph2 = p2,
                    matchedSubject = "Web Development",
                    matchedChapter = "Practical Guide",
                    matchedTopic = "How to Build a Website",
                    confidenceScore = 100.0
                )
            }
            Regex("\\bhow\\s+to\\s+(?:learn|start|master)\\s+(?:coding|programming|code)\\b")
                .containsMatchIn(clean) -> {
                val p1 = "**How to Learn Coding — 5-Step Roadmap:**\n\n" +
                    "1. **Pick One Starter Language:** Begin with **Python** (clean syntax) or **C** (strong fundamentals).\n" +
                    "2. **Master Basics:** Variables, data types, `if/else` conditions, and loops.\n" +
                    "3. **Functions & Logic:** Break problems into functions and solve 2–3 small exercises daily.\n" +
                    "4. **Learn DSA:** Arrays, Hash Maps, Recursion, Trees, and Big-O complexity.\n" +
                    "5. **Build Real Projects:** Create a calculator, notes app, or REST API client."
                val p2 = "* **First Python Practice Snippet:**\n```python\ndef is_even(n: int) -> bool:\n    return n % 2 == 0\n\nprint(is_even(10))  # True\n```"
                lastAssistantMessage = "$p1\n\n$p2"
                LocalAiResponse(
                    paragraph1 = p1,
                    paragraph2 = p2,
                    matchedSubject = "Programming Roadmap",
                    matchedChapter = "Practical Guide",
                    matchedTopic = "How to Learn Coding",
                    confidenceScore = 100.0
                )
            }
            Regex("\\bhow\\s+to\\s+(?:prepare|crack|study)\\s+(?:for\\s+)?(?:placements?|interviews?|campus)\\b")
                .containsMatchIn(clean) -> {
                val p1 = "**How to Prepare for Placements — 5-Step Roadmap:**\n\n" +
                    "1. **DSA Daily:** Master Arrays, Strings, Hash Maps, Two Pointers, Stacks/Queues, and Binary Search.\n" +
                    "2. **One Core Language & OOPs:** Be fluent in Python, Java, or C++.\n" +
                    "3. **CS Fundamentals:** Revise SQL Joins/Normalization, OS Processes/Deadlocks, and TCP/HTTP.\n" +
                    "4. **Strong Projects:** Be ready to walk through 2 real projects you built.\n" +
                    "5. **Aptitude & Mocks:** Practice timed quantitative shortcuts and behavioral STAR answers."
                val p2 = "* **High-Yield SQL Interview Check:**\n```sql\nSELECT MAX(salary) FROM employees\nWHERE salary < (SELECT MAX(salary) FROM employees);\n```"
                lastAssistantMessage = "$p1\n\n$p2"
                LocalAiResponse(
                    paragraph1 = p1,
                    paragraph2 = p2,
                    matchedSubject = "Placement Prep",
                    matchedChapter = "Practical Guide",
                    matchedTopic = "Placement Preparation Roadmap",
                    confidenceScore = 100.0
                )
            }
            else -> null
        }
    }

    private fun detectSubjectFromBlob(blob: String): String {
        return when {
            Regex("\\bc\\s+programming\\b|\\bstdio\\.h\\b|\\bprintf\\b|\\bwhat is c\\b|\\bc language\\b|\\bstart c\\b").containsMatchIn(blob) -> "C Programming"
            blob.contains("c++") || blob.contains("cout") -> "C++"
            blob.contains("python") -> "Python"
            blob.contains("kotlin") -> "Kotlin"
            blob.contains("java") && !blob.contains("javascript") -> "Java"
            blob.contains("sql") || blob.contains("database") -> "SQL"
            blob.contains("dsa") || blob.contains("data structure") || blob.contains("algorithm") -> "DSA"
            blob.contains("aptitude") || blob.contains("quant") || blob.contains("percentage") -> "Aptitude"
            else -> ""
        }
    }

    private fun checkProgressiveStepFollowUp(lowerQuery: String, normalized: String): LocalAiResponse? {
        val clean = normalized.trim()
        val explicitStartSubject = when {
            Regex("^start\\s+(?:learning\\s+)?c(?:\\s+programming|\\s+language)?$").matches(clean) -> "C Programming"
            Regex("^start\\s+(?:learning\\s+)?python(?:\\s+programming)?$").matches(clean) -> "Python"
            Regex("^start\\s+(?:learning\\s+)?java(?:\\s+programming)?$").matches(clean) -> "Java"
            Regex("^start\\s+(?:learning\\s+)?kotlin(?:\\s+programming)?$").matches(clean) -> "Kotlin"
            Regex("^start\\s+(?:learning\\s+)?sql$").matches(clean) -> "SQL"
            Regex("^start\\s+(?:learning\\s+)?dsa$").matches(clean) -> "DSA"
            Regex("^start\\s+(?:learning\\s+)?aptitude$").matches(clean) -> "Aptitude"
            else -> ""
        }

        val stepMatch = Regex("\\bstep\\s*([1-4]|one|two|three|four)\\b").find(clean)
        val isNextStep = clean == "next" || clean == "next step" || clean == "continue" || clean == "go on"
        val isScratch = Regex("\\b(?:go\\s+from\\s+scratch|from\\s+scratch|start\\s+from\\s+(?:the\\s+)?basics?|from\\s+basics?|start\\s+from\\s+beginning|teach\\s+from\\s+zero)\\b")
            .containsMatchIn(clean)

        if (explicitStartSubject.isBlank() && stepMatch == null && !isNextStep && !isScratch) {
            return null
        }

        val requestedStep = when {
            explicitStartSubject.isNotBlank() || isScratch -> 1
            stepMatch != null -> when (stepMatch.groupValues[1]) {
                "1", "one" -> 1
                "2", "two" -> 2
                "3", "three" -> 3
                "4", "four" -> 4
                else -> 1
            }
            isNextStep -> (currentStepNumber.coerceAtLeast(1) + 1).coerceAtMost(4)
            else -> 1
        }

        val lastTurnText = synchronized(contextHistory) {
            contextHistory.takeLast(3).joinToString(" ") { "${it.userQuery} ${it.matchedSubject} ${it.matchedTopic}" }
        }
        val inferredSubject = explicitStartSubject.ifBlank {
            currentStepSubject.ifBlank {
                detectSubjectFromBlob("$lastTurnText $lastAssistantMessage ${lowerQuery}".lowercase(Locale.ROOT))
            }
        }
        if (inferredSubject.isBlank()) return null

        return buildProgressiveLessonResponse(inferredSubject, requestedStep)
    }

    private fun checkRandomSubjectRequest(normalized: String): LocalAiResponse? {
        val clean = normalized.trim()
        val isRandom = clean.contains("random subject") || clean.contains("random subjects") ||
            clean.contains("random topic") || clean.contains("any random") ||
            clean.contains("surprise me") || clean == "pick a subject"
        if (!isRandom) return null

        val subjects = listOf("C Programming", "Python", "Java", "Kotlin", "SQL", "DSA", "Aptitude")
        val chosen = subjects[randomTopicRotationIdx % subjects.size]
        randomTopicRotationIdx++
        return buildProgressiveLessonResponse(chosen, 1)
    }

    private fun buildProgressiveLessonResponse(subject: String, step: Int): LocalAiResponse {
        val clampedStep = step.coerceIn(1, 4)
        currentStepSubject = subject
        currentStepNumber = clampedStep

        data class StepLesson(val topic: String, val body: String, val code: String)
        val lesson: StepLesson = when (subject) {
            "C Programming" -> when (clampedStep) {
                1 -> StepLesson(
                    "C Basics: Structure, Variables & printf",
                    "**Step 1 of C Programming: Structure, Variables & Data Types**\n\nEvery C program begins execution inside `main()`. You declare strongly typed variables (`int`, `float`, `char`) and use `printf()` from `<stdio.h>` to display output.",
                    "* **Beginner Runnable Example:**\n```c\n#include <stdio.h>\n\nint main() {\n    int age = 20;\n    float score = 92.5;\n    printf(\"Age: %d, Score: %.1f\\n\", age, score);\n    return 0;\n}\n```\n\nSay **\"step 2\"** whenever you're ready for Input (`scanf`) & Conditionals!"
                )
                2 -> StepLesson(
                    "C Step 2: Conditionals (if / else) & User Input",
                    "**Step 2 of C Programming: Conditionals & `scanf()` Input**\n\nUse `scanf()` to read user input into a variable's memory address (`&var`), and use `if / else if / else` branches to make decisions.",
                    "* **Runnable Example:**\n```c\n#include <stdio.h>\n\nint main() {\n    int marks = 85;\n    if (marks >= 90) printf(\"Grade A\\n\");\n    else if (marks >= 75) printf(\"Grade B\\n\");\n    else printf(\"Keep practicing!\\n\");\n    return 0;\n}\n```\n\nSay **\"step 3\"** next to learn Loops (`for` / `while`) & Functions!"
                )
                3 -> StepLesson(
                    "C Step 3: Loops & Functions",
                    "**Step 3 of C Programming: Loops (`for` / `while`) & Functions**\n\nLoops repeat blocks of code cleanly, while functions break logic into reusable, parameterized building blocks.",
                    "* **Runnable Example:**\n```c\n#include <stdio.h>\n\nint square(int n) { return n * n; }\n\nint main() {\n    for (int i = 1; i <= 4; i++) {\n        printf(\"%d^2 = %d\\n\", i, square(i));\n    }\n    return 0;\n}\n```\n\nSay **\"step 4\"** next for Arrays & Pointers!"
                )
                else -> StepLesson(
                    "C Step 4: Arrays & Pointers Basics",
                    "**Step 4 of C Programming: Arrays & Pointers**\n\nArrays store fixed-size lists of elements in contiguous memory, while a pointer (`int *p = &x`) holds the memory address of a variable directly.",
                    "* **Runnable Example:**\n```c\n#include <stdio.h>\n\nint main() {\n    int nums[3] = {10, 20, 30};\n    int *ptr = nums;  // Points to first element\n    printf(\"First = %d, Address = %p\\n\", *ptr, (void*)ptr);\n    return 0;\n}\n```"
                )
            }
            "Python" -> when (clampedStep) {
                1 -> StepLesson(
                    "Python Step 1: Variables & Output",
                    "**Step 1 of Python: Variables, Types & Output**\n\nPython infers types dynamically (`int`, `float`, `str`, `bool`) with clean, readable syntax and prints values using `print()`.",
                    "* **Runnable Example:**\n```python\nname = \"Student\"\nstep = 1\nprint(f\"Hello {name}, starting Python Step {step}!\")\n```\n\nSay **\"step 2\"** for Conditionals & Lists!"
                )
                2 -> StepLesson(
                    "Python Step 2: Conditionals & Lists",
                    "**Step 2 of Python: Conditionals & Dynamic Lists**\n\nUse indentation with `if / elif / else` for control flow, and square-bracket lists `[]` to store ordered, mutable items.",
                    "* **Runnable Example:**\n```python\nscores = [82, 91, 76]\nfor s in scores:\n    grade = \"Pass\" if s >= 80 else \"Review\"\n    print(s, \"->\", grade)\n```\n\nSay **\"step 3\"** for Functions & Dictionaries!"
                )
                3 -> StepLesson(
                    "Python Step 3: Functions & Dictionaries",
                    "**Step 3 of Python: Functions & Hash Maps (`dict`)**\n\nDefine reusable functions with `def` and store O(1) key-value pairs inside dictionaries `{}`.",
                    "* **Runnable Example:**\n```python\ndef get_mark(records, name):\n    return records.get(name, 0)\n\nmarks = {\"Kishore\": 95, \"Sri\": 88}\nprint(get_mark(marks, \"Kishore\"))  # 95\n```\n\nSay **\"step 4\"** for List Comprehensions & OOP!"
                )
                else -> StepLesson(
                    "Python Step 4: Comprehensions & Classes",
                    "**Step 4 of Python: List Comprehensions & Classes**\n\nList comprehensions transform sequences in one clean line, and `class` bundles state + behavior cleanly.",
                    "* **Runnable Example:**\n```python\nsquares = [x * x for x in range(1, 6)]\nprint(squares)  # [1, 4, 9, 16, 25]\n```"
                )
            }
            "Java" -> when (clampedStep) {
                1 -> StepLesson(
                    "Java Step 1: Class, main() & Variables",
                    "**Step 1 of Java: Classes, `main()` & Variables**\n\nEvery Java program runs inside a `class` starting at `public static void main(String[] args)` using statically typed variables.",
                    "* **Runnable Example:**\n```java\npublic class Main {\n    public static void main(String[] args) {\n        String name = \"Student\";\n        System.out.println(\"Hello \" + name + \" — Step 1\");\n    }\n}\n```\n\nSay **\"step 2\"** for Loops & Methods!"
                )
                2 -> StepLesson(
                    "Java Step 2: Conditionals & Loops",
                    "**Step 2 of Java: Conditionals & Loops**\n\nJava uses `if / else` and typed `for` / `while` loops for deterministic iteration.",
                    "* **Runnable Example:**\n```java\nfor (int i = 1; i <= 3; i++) {\n    if (i % 2 == 1) System.out.println(\"Odd: \" + i);\n}\n```\n\nSay **\"step 3\"** for Classes & Objects!"
                )
                3 -> StepLesson(
                    "Java Step 3: Classes & Constructors",
                    "**Step 3 of Java: Objects & Constructors**\n\nConstructors initialize object fields when calling `new ClassName(...)`.",
                    "* **Runnable Example:**\n```java\nclass Student {\n    String name;\n    Student(String n) { this.name = n; }\n}\n```\n\nSay **\"step 4\"** for Collections (`ArrayList` / `HashMap`)!"
                )
                else -> StepLesson(
                    "Java Step 4: ArrayList & HashMap",
                    "**Step 4 of Java: Dynamic Collections**\n\nUse `ArrayList` for resizable lists and `HashMap` for O(1) key-value lookups.",
                    "* **Runnable Example:**\n```java\nimport java.util.*;\nvar map = new HashMap<String, Integer>();\nmap.put(\"Java\", 100);\nSystem.out.println(map.get(\"Java\"));\n```"
                )
            }
            "Kotlin" -> when (clampedStep) {
                1 -> StepLesson(
                    "Kotlin Step 1: val/var & main()",
                    "**Step 1 of Kotlin: `val`, `var` & `fun main()`**\n\nKotlin uses `val` for immutable references, `var` for mutable variables, and `println()` for output.",
                    "* **Runnable Example:**\n```kotlin\nfun main() {\n    val language = \"Kotlin\"\n    println(\"Learning \$language — Step 1\")\n}\n```\n\nSay **\"step 2\"** for Null Safety & `when`!"
                )
                2 -> StepLesson(
                    "Kotlin Step 2: Null Safety & when()",
                    "**Step 2 of Kotlin: Null Safety (`?.`, `?:`) & `when`**\n\nNullable types (`String?`) prevent `NullPointerException` at compile time using safe calls (`?.`) and the Elvis operator (`?:`).",
                    "* **Runnable Example:**\n```kotlin\nfun main() {\n    val nickname: String? = null\n    println(nickname ?: \"Guest\")\n}\n```\n\nSay **\"step 3\"** for Data Classes & Collections!"
                )
                3 -> StepLesson(
                    "Kotlin Step 3: Data Classes & Collections",
                    "**Step 3 of Kotlin: `data class` & List Operations**\n\n`data class` auto-generates `equals`, `hashCode`, `toString`, and `copy()` in one line.",
                    "* **Runnable Example:**\n```kotlin\ndata class Topic(val id: Int, val name: String)\nval t = Topic(1, \"Coroutines\")\nprintln(t)\n```\n\nSay **\"step 4\"** for Lambdas & Coroutines!"
                )
                else -> StepLesson(
                    "Kotlin Step 4: Extension Functions & Lambdas",
                    "**Step 4 of Kotlin: Higher-Order Functions & Extensions**\n\nFilter, transform, and extend classes cleanly using Kotlin's concise lambdas.",
                    "* **Runnable Example:**\n```kotlin\nval evens = (1..6).filter { it % 2 == 0 }\nprintln(evens) // [2, 4, 6]\n```"
                )
            }
            "SQL" -> when (clampedStep) {
                1 -> StepLesson(
                    "SQL Step 1: CREATE TABLE & SELECT",
                    "**Step 1 of SQL: Tables, `INSERT` & `SELECT`**\n\nSQL organizes records in tables of rows and columns. Start by creating a table, inserting rows, and filtering with `WHERE`.",
                    "* **Example:**\n```sql\nCREATE TABLE students (id INT PRIMARY KEY, name VARCHAR(50), marks INT);\nINSERT INTO students VALUES (1, 'Kishore', 92);\nSELECT name, marks FROM students WHERE marks >= 80;\n```\n\nSay **\"step 2\"** for `GROUP BY` & Aggregates!"
                )
                2 -> StepLesson(
                    "SQL Step 2: Aggregates & GROUP BY",
                    "**Step 2 of SQL: `COUNT`, `AVG` & `GROUP BY`**\n\nGroup rows by a category column to compute summaries like totals, averages, and counts.",
                    "* **Example:**\n```sql\nSELECT dept, AVG(salary) AS avg_sal\nFROM employees\nGROUP BY dept\nHAVING AVG(salary) > 50000;\n```\n\nSay **\"step 3\"** for `INNER JOIN` & `LEFT JOIN`!"
                )
                3 -> StepLesson(
                    "SQL Step 3: Relational JOINs",
                    "**Step 3 of SQL: Combining Tables with `JOIN`**\n\n`INNER JOIN` returns matching rows across tables; `LEFT JOIN` keeps every row from the left table.",
                    "* **Example:**\n```sql\nSELECT s.name, d.dept_name\nFROM students s\nLEFT JOIN departments d ON s.dept_id = d.id;\n```\n\nSay **\"step 4\"** for Indexes & Window Functions!"
                )
                else -> StepLesson(
                    "SQL Step 4: Indexes & Window Functions",
                    "**Step 4 of SQL: B-Tree Indexes & `DENSE_RANK()`**\n\nUse indexes on filter columns for O(log N) seeks and window functions for ranking without collapsing rows.",
                    "* **Example:**\n```sql\nSELECT name, salary, DENSE_RANK() OVER (ORDER BY salary DESC) AS rnk FROM employees;\n```"
                )
            }
            "DSA" -> when (clampedStep) {
                1 -> StepLesson(
                    "DSA Step 1: Arrays & Time Complexity",
                    "**Step 1 of DSA: Big-O Complexity & Two Pointers**\n\nArrays give O(1) index access. Scanning with two pointers solves sorted pair problems in O(N) time and O(1) space.",
                    "* **Runnable Example:**\n```python\narr = [2, 4, 7, 11]\nl, r = 0, len(arr) - 1\nwhile l < r and arr[l] + arr[r] != 9:\n    if arr[l] + arr[r] < 9: l += 1\n    else: r -= 1\nprint(l, r)\n```\n\nSay **\"step 2\"** for Hash Maps & Stacks!"
                )
                2 -> StepLesson(
                    "DSA Step 2: Hash Maps & Stacks",
                    "**Step 2 of DSA: Hash Maps (O(1) Lookup) & LIFO Stacks**\n\nHash tables trade memory for O(1) average lookup; stacks undo recent states and validate nested brackets.",
                    "* **Runnable Example:**\n```python\nseen = {}\nfor i, x in enumerate([2, 7, 11]):\n    if 9 - x in seen: print([seen[9 - x], i])\n    seen[x] = i\n```\n\nSay **\"step 3\"** for Binary Search & Recursion!"
                )
                3 -> StepLesson(
                    "DSA Step 3: Binary Search",
                    "**Step 3 of DSA: Binary Search (O(log N))**\n\nHalve a sorted array every iteration by checking the middle index.",
                    "* **Runnable Example:**\n```python\ndef bs(a, t):\n    l, r = 0, len(a) - 1\n    while l <= r:\n        m = (l + r) // 2\n        if a[m] == t: return m\n        l, r = (m + 1, r) if a[m] < t else (l, m - 1)\n    return -1\n```\n\nSay **\"step 4\"** for Trees, Graphs & BFS!"
                )
                else -> StepLesson(
                    "DSA Step 4: BFS Graph Traversal",
                    "**Step 4 of DSA: Breadth-First Search (BFS)**\n\nUse a Queue (`deque`) to visit shortest unweighted paths level by level.",
                    "* **Runnable Example:**\n```python\nfrom collections import deque\nq, seen = deque([0]), {0}\n# Pop node, visit unvisited neighbors\n```"
                )
            }
            else -> when (clampedStep) {
                1 -> StepLesson(
                    "Aptitude Step 1: Percentages & Ratios",
                    "**Step 1 of Aptitude: Fast Percentages & Fractions**\n\nMemorize key fraction equivalents (`1/2 = 50%`, `1/4 = 25%`, `1/8 = 12.5%`, `1/6 = 16.67%`) to solve percentage problems in seconds.",
                    "* **Quick Example:**\n`25% of 320` = `1/4 × 320 = 80`.\nNet change shortcut: `a + b + (a×b)/100`.\n\nSay **\"step 2\"** for Time, Speed & Distance!"
                )
                2 -> StepLesson(
                    "Aptitude Step 2: Speed, Distance & Time",
                    "**Step 2 of Aptitude: Unit Conversion & Relative Speed**\n\nConvert `km/h` to `m/s` by multiplying by `5/18` (`m/s` to `km/h` by `18/5`).",
                    "* **Quick Example:**\n`72 km/h × 5/18 = 20 m/s`.\nA 200m train at 20 m/s crosses a pole in `200 / 20 = 10 seconds`.\n\nSay **\"step 3\"** for Time & Work (LCM Method)!"
                )
                3 -> StepLesson(
                    "Aptitude Step 3: Time & Work (LCM)",
                    "**Step 3 of Aptitude: Total Work = LCM(Days)**\n\nInstead of fractions, take the LCM of individual days as Total Units of Work to find daily efficiency cleanly.",
                    "* **Quick Example:**\nA takes 10d, B takes 15d -> Total = `LCM(10,15) = 30 units`.\nA = 3 u/day, B = 2 u/day -> Together = `30 / 5 = 6 days`.\n\nSay **\"step 4\"** for Probability & Combinations!"
                )
                else -> StepLesson(
                    "Aptitude Step 4: Permutations & Probability",
                    "**Step 4 of Aptitude: Counting & Probability**\n\n`P(Event) = Favorable Outcomes / Total Outcomes`. Use `nCr` when order doesn't matter and `nPr` when order matters.",
                    "* **Quick Example:**\nProbability of getting at least 1 head in 2 coin tosses = `1 - P(TT) = 1 - 1/4 = 3/4`."
                )
            }
        }

        recordTurn(
            "$subject Step $clampedStep",
            KnowledgeChunk(
                chunkId = "step_${subject}_${clampedStep}_${System.currentTimeMillis()}",
                subject = subject,
                chapter = "Basics · Step $clampedStep",
                topic = lesson.topic,
                definition = lesson.body,
                content = "${lesson.body}\n\n${lesson.code}"
            )
        )
        lastAssistantMessage = "${lesson.body}\n\n${lesson.code}"
        return LocalAiResponse(
            paragraph1 = lesson.body,
            paragraph2 = lesson.code,
            matchedSubject = subject,
            matchedChapter = "Step $clampedStep",
            matchedTopic = lesson.topic,
            confidenceScore = 100.0,
            isFollowUp = true
        )
    }

    private fun isAnySubjectFollowUp(normalized: String): Boolean {
        val q = normalized.trim()
        return q == "any subject" || q == "any subjects" ||
            q == "any subject?" || q == "any subjects?" ||
            q.startsWith("any subject ") || q.contains("any other subject") || q.contains("any custom subject")
    }

    private fun checkFromScratchFollowUp(lowerQuery: String, normalized: String): LocalAiResponse? {
        if (normalized.startsWith("how to")) return null
        val isScratch = Regex("\\b(?:go\\s+from\\s+scratch|from\\s+scratch|start\\s+from\\s+(?:the\\s+)?basics?|from\\s+basics?|start\\s+from\\s+beginning|teach\\s+from\\s+zero)\\b")
            .containsMatchIn(normalized)
        val isWantStudyLang = Regex("\\b(?:want\\s+(?:to\\s+)?study|study\\s+about|start\\s+learning|teach\\s+me|learn)\\s+(?:about\\s+)?(?:python|c\\s+programming|c|java|kotlin|sql)\\b")
            .containsMatchIn(normalized)
        if (!isScratch && !isWantStudyLang) return null

        val lastTurnText = synchronized(contextHistory) {
            contextHistory.takeLast(3).joinToString(" ") { "${it.userQuery} ${it.matchedSubject} ${it.matchedTopic}" }
        }
        val contextBlob = "$lowerQuery $lastTurnText $lastAssistantMessage".lowercase(Locale.ROOT)
        return when {
            Regex("\\bc\\s+programming\\b|\\bstdio\\.h\\b|\\bprintf\\b|\\bwhat is c\\b|\\bc language\\b").containsMatchIn(contextBlob) ||
                Regex("\\b(?:study|learn|teach\\s+me)\\s+(?:about\\s+)?c\\b").containsMatchIn(normalized) ||
                lowerQuery.contains(" c ") -> {
                LocalAiResponse(
                    paragraph1 = "Awesome, let's dive into C! 🚀 **Lesson 1 (Basics: Variables, Data Types & `printf`)**\n\nEvery C program starts inside `main()`, declares typed variables (`int`, `float`, `char`), and uses `printf()` from `<stdio.h>` for output.",
                    paragraph2 = "```c\n#include <stdio.h>\n\nint main() {\n    int age = 20;\n    float score = 92.5;\n    printf(\"Age: %d, Score: %.1f\\n\", age, score);\n    return 0;\n}\n```\n\nReady for Step 2 (if/else & loops), or want to try a quick practice question first?",
                    matchedSubject = "C Programming",
                    matchedChapter = "Basics · Step 1",
                    matchedTopic = "C Basics: Variables & printf",
                    confidenceScore = 100.0,
                    isFollowUp = true
                )
            }
            contextBlob.contains("python") -> {
                LocalAiResponse(
                    paragraph1 = "Awesome, let's dive into Python! 🚀 **Lesson 1 (Basics: Variables, Data Types & Print)**\n\nPython lets you store values in variables without explicit type keywords (`int`, `str`, `float`, `list`) and displays output cleanly with `print()`.",
                    paragraph2 = "```python\nname = \"Student\"\nstep = 1\nprint(f\"Hello {name}, starting Python Step {step}!\")\n```\n\nReady for Step 2 (if/else & loops), or want to try a quick practice question first?",
                    matchedSubject = "Python",
                    matchedChapter = "Basics · Step 1",
                    matchedTopic = "Python Basics: Variables & print",
                    confidenceScore = 100.0,
                    isFollowUp = true
                )
            }
            contextBlob.contains("kotlin") -> {
                LocalAiResponse(
                    paragraph1 = "Awesome, let's dive into Kotlin! 🚀 **Lesson 1 (Basics: `val`/`var` & `fun main()`)**\n\nKotlin uses `val` for read-only values, `var` for mutable variables, and `println()` inside `fun main()`.",
                    paragraph2 = "```kotlin\nfun main() {\n    val language = \"Kotlin\"\n    var step = 1\n    println(\"Learning \$language - Step \$step\")\n}\n```\n\nReady for Step 2 (if/else & loops), or want to try a quick practice question first?",
                    matchedSubject = "Kotlin",
                    matchedChapter = "Basics · Step 1",
                    matchedTopic = "Kotlin Basics: val, var & main",
                    confidenceScore = 100.0,
                    isFollowUp = true
                )
            }
            contextBlob.contains("java") && !contextBlob.contains("javascript") -> {
                LocalAiResponse(
                    paragraph1 = "Awesome, let's dive into Java! 🚀 **Lesson 1 (Basics: Classes, `main()` & Variables)**\n\nJava programs run inside a `class` starting at `public static void main(String[] args)` using typed variables like `int` and `String`.",
                    paragraph2 = "```java\npublic class Main {\n    public static void main(String[] args) {\n        String name = \"Student\";\n        System.out.println(\"Welcome to Java, \" + name);\n    }\n}\n```\n\nReady for Step 2 (if/else & loops), or want to try a quick practice question first?",
                    matchedSubject = "Java",
                    matchedChapter = "Basics · Step 1",
                    matchedTopic = "Java Basics: Class & Variables",
                    confidenceScore = 100.0,
                    isFollowUp = true
                )
            }
            contextBlob.contains("sql") -> {
                LocalAiResponse(
                    paragraph1 = "Awesome, let's dive into SQL! 🚀 **Lesson 1 (Basics: Tables, `SELECT` & `WHERE`)**\n\nSQL organizes data into tables of rows and columns. Start with creating a table, inserting a row, and querying with `SELECT` and `WHERE`.",
                    paragraph2 = "```sql\nCREATE TABLE students (id INT PRIMARY KEY, name VARCHAR(50), marks INT);\nINSERT INTO students VALUES (1, 'Kishore', 92);\nSELECT name, marks FROM students WHERE marks >= 80;\n```\n\nReady for Step 2 (JOINs & GROUP BY), or want to try a quick practice question first?",
                    matchedSubject = "SQL",
                    matchedChapter = "Basics · Step 1",
                    matchedTopic = "SQL Basics: SELECT & WHERE",
                    confidenceScore = 100.0,
                    isFollowUp = true
                )
            }
            else -> null
        }
    }

    companion object {
        const val OUT_OF_SCOPE_RESPONSE =
            "I'm **SYNAPSE AI**, your study & placement companion with Learn modules, Quizzes, Mistake Vault, 3D Notes, Focus Timer, Analytics, and PDF Reports—ask me any coding, CS, math, or study question and we'll dive right in!"

        private const val TAG = "LocalAIEngine"
        private const val MAX_CONTEXT_TURNS = 5

        @Volatile
        private var INSTANCE: LocalAIEngine? = null

        fun init(context: Context): LocalAIEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalAIEngine(context.applicationContext).also { INSTANCE = it }
            }
        }

        fun getInstance(context: Context? = null): LocalAIEngine {
            return INSTANCE ?: synchronized(this) {
                val appContext = context?.applicationContext ?: try {
                    SynapseApplication.getAppContext()
                } catch (e: Exception) {
                    null
                }
                INSTANCE ?: LocalAIEngine(appContext).also { INSTANCE = it }
            }
        }

        fun registerChunks(newChunks: List<KnowledgeChunk>) {
            getInstance().registerChunks(newChunks)
        }
    }
}
