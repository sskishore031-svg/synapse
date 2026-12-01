package com.siamts.synapse.data.model

import com.google.gson.annotations.SerializedName

data class AiChatMessageHistoryDto(
    @SerializedName("role")
    val role: String,
    @SerializedName("content")
    val content: String
)

data class AiTutorRequest(
    @SerializedName("question")
    val question: String,
    @SerializedName("preferred_name")
    val preferredName: String? = null,
    @SerializedName("include_formulas")
    val includeFormulas: Boolean? = null,
    @SerializedName("include_examples")
    val includeExamples: Boolean? = null,
    @SerializedName("use_emojis")
    val useEmojis: Boolean? = null,
    @SerializedName("consecutive_unclear")
    val consecutiveUnclear: Int? = null,
    @SerializedName("history")
    val history: List<AiChatMessageHistoryDto>? = null,
    @SerializedName("available_subjects")
    val availableSubjects: List<String>? = null
)

data class AiTutorResponse(
    @SerializedName("status")
    val status: String = "",
    @SerializedName("reply")
    val reply: String? = null,
    @SerializedName("data")
    val data: AiTutorDataDto? = null
)

data class AiTutorDataDto(
    @SerializedName("question")
    val question: String = "",
    @SerializedName("reply")
    val reply: String? = null,
    @SerializedName("paragraph1")
    val paragraph1: String = "",
    @SerializedName("paragraph2")
    val paragraph2: String = "",
    @SerializedName("answer")
    val answer: String = "",
    @SerializedName("matched_subject")
    val matchedSubject: String? = null,
    @SerializedName("matched_chapter")
    val matchedChapter: String? = null,
    @SerializedName("matched_topic")
    val matchedTopic: String? = null,
    @SerializedName("tutor_name")
    val tutorName: String = "FRIDAY AI",
    @SerializedName("created_at")
    val createdAt: String = ""
)

data class AiTutorHistoryResponse(
    @SerializedName("status")
    val status: String,
    @SerializedName("data")
    val data: AiTutorHistoryDataDto? = null
)

data class AiTutorHistoryDataDto(
    @SerializedName("total_messages")
    val totalMessages: Int = 0,
    @SerializedName("messages")
    val messages: List<AiTutorChatMessageDto> = emptyList()
)

data class AiTutorChatMessageDto(
    @SerializedName("id")
    val id: Int,
    @SerializedName("sender_type")
    val senderType: String,
    @SerializedName("message")
    val message: String,
    @SerializedName("created_at")
    val createdAt: String
)
