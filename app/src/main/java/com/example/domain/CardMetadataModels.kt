package com.example.domain

import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

@JsonClass(generateAdapter = true)
data class CardFaceInfo(
    val name: String,
    val manaCost: String = "",
    val typeLine: String = "",
    val oracleText: String = "",
    val power: String? = null,
    val toughness: String? = null,
    val loyalty: String? = null,
    val imageUri: String? = null
)

@JsonClass(generateAdapter = true)
data class CardRulingInfo(
    val publishedAt: String,
    val source: String = "wotc",
    val comment: String
)

object CardJsonCodec {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val facesAdapter = moshi.adapter<List<CardFaceInfo>>(
        Types.newParameterizedType(List::class.java, CardFaceInfo::class.java)
    )

    private val rulingsAdapter = moshi.adapter<List<CardRulingInfo>>(
        Types.newParameterizedType(List::class.java, CardRulingInfo::class.java)
    )

    fun encodeFaces(faces: List<CardFaceInfo>): String {
        if (faces.isEmpty()) return ""
        return facesAdapter.toJson(faces)
    }

    fun decodeFaces(json: String): List<CardFaceInfo> {
        if (json.isBlank()) return emptyList()
        return runCatching { facesAdapter.fromJson(json).orEmpty() }.getOrDefault(emptyList())
    }

    /**
     * The catalog provides current rules and stats but may omit image URLs.
     * Merge only artwork metadata, never old rule text, into the new faces.
     */
    fun mergeCatalogFaces(existingJson: String, incomingJson: String): String {
        if (incomingJson.isBlank() || incomingJson == existingJson) return existingJson
        val incoming = decodeFaces(incomingJson)
        if (incoming.isEmpty()) return existingJson
        val existing = decodeFaces(existingJson)
        if (existing.isEmpty()) return incomingJson
        return encodeFaces(incoming.mapIndexed { index, face ->
            val previous = existing.firstOrNull { it.name.equals(face.name, ignoreCase = true) }
                ?: existing.getOrNull(index)?.takeIf { oldFace ->
                    // Same printing, same face count: a corrected name may still use the same artwork.
                    existing.size == incoming.size && incoming.none { it.name.equals(oldFace.name, ignoreCase = true) }
                }
            face.copy(imageUri = face.imageUri?.takeIf { it.isNotBlank() }
                ?: previous?.imageUri?.takeIf { it.isNotBlank() })
        })
    }

    fun encodeRulings(rulings: List<CardRulingInfo>): String {
        if (rulings.isEmpty()) return ""
        return rulingsAdapter.toJson(rulings)
    }

    fun decodeRulings(json: String): List<CardRulingInfo> {
        if (json.isBlank()) return emptyList()
        return runCatching { rulingsAdapter.fromJson(json).orEmpty() }.getOrDefault(emptyList())
    }
}
