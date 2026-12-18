package io.shenread.core.epub

import org.junit.Assert.*
import org.junit.Test

class EpubImageUrlsTest {
    @Test fun resourcesKeepOriginalNamesAcrossChunksAndNotes() {
        assertEquals(
            "OPS/images/a%20b.png",
            EpubImageUrls.resolve("https://readium_package/OPS/c0.xhtml?_shenread_part=12", "images/a%20b.png"),
        )
        assertEquals(
            "OPS/images/图.png",
            EpubImageUrls.resolve("https://shenread-note.invalid/OPS/text/note.xhtml", "../images/图.png"),
        )
        assertEquals("OPS/cover.jpg", EpubImageUrls.resolve("OPS/c0.xhtml", "cover.jpg#image"))
    }

    @Test fun externalAndLocalDeviceResourcesCannotBeExportedAsBookImages() {
        for (url in listOf(
            "file:///data/private.png",
            "content://provider/image",
            "https://example.com/a.png",
            "https://readium_package:443/a.png",
            "https://user@readium_package/a.png",
            "data:image/png;base64,AAAA",
            "a.png?token=x",
        )) {
            assertNull(url, EpubImageUrls.resolve("https://readium_package/OPS/c0.xhtml", url))
        }
    }
}
