package io.shenread.core.model.book

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TxtMetadataTest {
    @Test
    fun `splits book name and author from bracketed file name`() {
        val (name, author) = TxtMetadata.splitNameAuthor("《剑来》作者：烽火戏诸侯")
        assertThat(name).isEqualTo("剑来")
        assertThat(author).isEqualTo("烽火戏诸侯")
    }

    @Test
    fun `splits book name and author from plain file name`() {
        val (name, author) = TxtMetadata.splitNameAuthor("剑来 作者：烽火戏诸侯")
        assertThat(name).isEqualTo("剑来")
        assertThat(author).isEqualTo("烽火戏诸侯")
    }

    @Test
    fun `plain file name keeps name and empty author`() {
        val (name, author) = TxtMetadata.splitNameAuthor("剑来")
        assertThat(name).isEqualTo("剑来")
        assertThat(author).isEmpty()
    }
}
