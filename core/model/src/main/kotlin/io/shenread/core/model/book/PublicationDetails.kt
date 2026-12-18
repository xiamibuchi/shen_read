package io.shenread.core.model.book

/** Descriptive fields from the publication, separate from application reading/update timestamps. */
data class PublicationField(val key: String, val value: String)

data class PublicationDetails(
    val fileName: String,
    val sizeBytes: Long,
    val fields: List<PublicationField> = emptyList(),
)
