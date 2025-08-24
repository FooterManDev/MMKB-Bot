package io.github.footermandev.mmkb

import kotlinx.serialization.Serializable
import nl.adaptivity.xmlutil.serialization.XmlElement
import nl.adaptivity.xmlutil.serialization.XmlSerialName

@XmlSerialName("toc-element")
@Serializable
data class ToCElement(
    @XmlSerialName("topic")
    @XmlElement(false)
    val topic: String?,

    @XmlSerialName("toc-title")
    @XmlElement(false)
    val tocTitle: String? = null,

    @XmlSerialName("toc-element")
    val children: List<ToCElement>? = null
)

@XmlSerialName("instance-profile")
@Serializable
data class InstanceProfile(
    @XmlSerialName("id")
    @XmlElement(false)
    val id: String? = null,

    @XmlSerialName("name")
    @XmlElement(false)
    val name: String? = null,

    @XmlSerialName("start-page")
    @XmlElement(false)
    val startPage: String? = null,

    @XmlSerialName("toc-element")
    val tocElements: List<ToCElement> = emptyList()
)

